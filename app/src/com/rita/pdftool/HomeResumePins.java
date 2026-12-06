package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/** Ordered home shortcuts. Video pins share the history store so their playback updates are atomic. */
final class HomeResumePins {
    static final int LIMIT = 3;
    static final int VIDEO = 3;
    private static final int HIDDEN_LIMIT = 200;
    private static final String KEY = "home_resume_pins";
    private static final String HIDDEN_KEY = "home_resume_hidden";
    private final SharedPreferences prefs;

    HomeResumePins(Context context) {
        prefs = context.getSharedPreferences(VideoHistory.STORE, Context.MODE_PRIVATE);
    }

    static final class Pin {
        final int kind;
        final String path;
        final VideoHistory.Entry video;

        Pin(int kind, String path, VideoHistory.Entry video) {
            this.kind = kind;
            this.path = path;
            this.video = video;
        }

        boolean same(Pin other) {
            return kind == other.kind && (video == null ? path.equals(other.path)
                    : VideoHistory.same(video.uri, other.video.uri));
        }
    }

    static final class Hidden {
        final int kind;
        final String path;
        final Uri uri;
        final long hiddenAt;

        Hidden(int kind, String path, Uri uri, long hiddenAt) {
            this.kind = kind;
            this.path = path;
            this.uri = uri;
            this.hiddenAt = hiddenAt;
        }

        boolean matches(int targetKind, String targetPath, Uri targetUri) {
            if (kind != targetKind) return false;
            if (kind == VIDEO) return uri != null && targetUri != null && VideoHistory.same(uri, targetUri);
            return path != null && path.equals(targetPath);
        }
    }

    List<Pin> entries() {
        List<Pin> pins = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < saved.length() && pins.size() < LIMIT; i++) {
                JSONObject value = saved.optJSONObject(i);
                if (value == null) continue;
                int kind = value.optInt("kind", -1);
                Pin pin;
                if (kind == VIDEO) {
                    VideoHistory.Entry video = VideoHistory.Entry.fromJson(value);
                    if (video == null) continue;
                    pin = new Pin(kind, null, video);
                } else {
                    String path = value.optString("path");
                    if (kind < Prefs.SCOPE_PDF || kind > Prefs.SCOPE_NOVEL || !path.startsWith("/")) continue;
                    pin = new Pin(kind, path, null);
                }
                if (!contains(pins, pin)) pins.add(pin);
            }
        } catch (JSONException ignored) { }
        return pins;
    }

    static boolean contains(List<Pin> pins, Pin target) {
        for (Pin pin : pins) if (pin.same(target)) return true;
        return false;
    }

    boolean add(Pin pin, VideoHistory history) {
        List<Pin> pins = entries();
        if (contains(pins, pin)) {
            unhide(pin);
            return true;
        }
        if (pins.size() == LIMIT || (pin.video != null && !history.retain(pin.video.uri))) return false;
        pins.add(pin);
        SharedPreferences.Editor editor = write(prefs.edit(), pins);
        removeHidden(editor, pin);
        editor.apply();
        return true;
    }

    void remove(Pin target, VideoHistory history) {
        List<Pin> pins = entries();
        for (int i = 0; i < pins.size(); i++) {
            Pin pin = pins.get(i);
            if (!pin.same(target)) continue;
            pins.remove(i);
            write(prefs.edit(), pins).apply();
            if (pin.video != null) history.releaseUnused(pin.video.uri);
            return;
        }
    }

    VideoHistory.Entry findVideo(Uri uri) {
        if (uri == null) return null;
        for (Pin pin : entries()) if (pin.video != null && VideoHistory.same(pin.video.uri, uri)) return pin.video;
        return null;
    }

    void updateVideo(SharedPreferences.Editor editor, Uri old, VideoHistory.Entry video) {
        update(editor, pin -> pin.video != null && (VideoHistory.same(pin.video.uri, old)
                || VideoHistory.same(pin.video.uri, video.uri)) ? new Pin(VIDEO, null, video) : pin);
    }

    List<Hidden> hiddenEntries() {
        List<Hidden> items = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(prefs.getString(HIDDEN_KEY, "[]"));
            for (int i = 0; i < saved.length() && items.size() < HIDDEN_LIMIT; i++) {
                JSONObject value = saved.optJSONObject(i);
                if (value == null) continue;
                int kind = value.optInt("kind", -1);
                long hiddenAt = value.optLong("hiddenAt", 0L);
                if (kind == VIDEO) {
                    String raw = value.optString("uri", "");
                    if (raw.isEmpty()) continue;
                    Uri uri = Uri.parse(raw);
                    if (!VideoHistory.isDocument(uri) && !VideoHistory.isLocalFile(uri)) continue;
                    items.add(new Hidden(kind, null, uri, hiddenAt));
                } else if (kind >= Prefs.SCOPE_PDF && kind <= Prefs.SCOPE_NOVEL) {
                    String path = value.optString("path", "");
                    if (!path.startsWith("/")) continue;
                    items.add(new Hidden(kind, path, null, hiddenAt));
                }
            }
        } catch (JSONException ignored) { }
        return items;
    }

    static boolean isHidden(List<Hidden> hidden, int kind, String path, Uri uri, long lastOpened) {
        if (hidden == null || hidden.isEmpty()) return false;
        for (Hidden entry : hidden) {
            if (entry.matches(kind, path, uri)) {
                return lastOpened <= entry.hiddenAt;
            }
        }
        return false;
    }

    void hide(Pin target, long lastOpened) {
        if (target == null) return;
        Uri targetUri = target.video == null ? null : target.video.uri;
        long stamp = Math.max(System.currentTimeMillis(), lastOpened);
        List<Hidden> list = hiddenEntries();
        list.removeIf(entry -> entry.matches(target.kind, target.path, targetUri));
        list.add(0, new Hidden(target.kind, target.path, targetUri, stamp));
        while (list.size() > HIDDEN_LIMIT) list.remove(list.size() - 1);
        writeHidden(prefs.edit(), list).apply();
    }

    void unhide(Pin target) {
        if (target == null) return;
        SharedPreferences.Editor editor = prefs.edit();
        if (removeHidden(editor, target)) editor.apply();
    }

    private boolean removeHidden(SharedPreferences.Editor editor, Pin target) {
        Uri targetUri = target.video == null ? null : target.video.uri;
        List<Hidden> list = hiddenEntries();
        boolean removed = list.removeIf(entry -> entry.matches(target.kind, target.path, targetUri));
        if (removed) writeHidden(editor, list);
        return removed;
    }

    boolean clearVideoProgress(SharedPreferences.Editor editor) {
        boolean pinsChanged = update(editor, pin -> {
            if (pin.video == null) return pin;
            VideoHistory.Entry cleared = pin.video.withoutWatchProgress();
            return cleared == pin.video ? pin : new Pin(VIDEO, null, cleared);
        });
        List<Hidden> hidden = hiddenEntries();
        boolean hiddenChanged = hidden.removeIf(entry -> entry.kind == VIDEO);
        if (hiddenChanged) writeHidden(editor, hidden);
        return pinsChanged || hiddenChanged;
    }

    void moveBook(String oldPath, String path) {
        SharedPreferences.Editor editor = prefs.edit();
        update(editor, pin -> pin.video == null && pin.path.equals(oldPath) ? new Pin(pin.kind, path, null) : pin);
        List<Hidden> hidden = hiddenEntries();
        boolean hiddenChanged = false;
        for (int i = 0; i < hidden.size(); i++) {
            Hidden entry = hidden.get(i);
            if (entry.kind != VIDEO && oldPath.equals(entry.path)) {
                hidden.set(i, new Hidden(entry.kind, path, null, entry.hiddenAt));
                hiddenChanged = true;
            }
        }
        if (hiddenChanged) writeHidden(editor, hidden);
        editor.apply();
    }

    private boolean update(SharedPreferences.Editor editor, UnaryOperator<Pin> replace) {
        List<Pin> updated = new ArrayList<>();
        boolean changed = false;
        for (Pin pin : entries()) {
            Pin next = replace.apply(pin);
            changed |= next != pin;
            if (!contains(updated, next)) updated.add(next);
        }
        if (changed) write(editor, updated);
        return changed;
    }

    private static SharedPreferences.Editor write(SharedPreferences.Editor editor, List<Pin> pins) {
        if (pins.isEmpty()) return editor.remove(KEY);
        JSONArray saved = new JSONArray();
        try {
            for (Pin pin : pins) {
                JSONObject value = pin.video == null ? new JSONObject().put("path", pin.path) : pin.video.toJson();
                saved.put(value.put("kind", pin.kind));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Unable to encode home pins", error);
        }
        return editor.putString(KEY, saved.toString());
    }

    private static SharedPreferences.Editor writeHidden(SharedPreferences.Editor editor, List<Hidden> items) {
        if (items.isEmpty()) return editor.remove(HIDDEN_KEY);
        JSONArray saved = new JSONArray();
        try {
            for (Hidden item : items) {
                JSONObject value = new JSONObject().put("kind", item.kind).put("hiddenAt", item.hiddenAt);
                if (item.kind == VIDEO) value.put("uri", item.uri.toString());
                else value.put("path", item.path);
                saved.put(value);
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Unable to encode home hidden items", error);
        }
        return editor.putString(HIDDEN_KEY, saved.toString());
    }
}
