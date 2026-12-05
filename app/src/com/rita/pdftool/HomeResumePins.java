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
    private static final String KEY = "home_resume_pins";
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
        if (contains(pins, pin)) return true;
        if (pins.size() == LIMIT || (pin.video != null && !history.retain(pin.video.uri))) return false;
        pins.add(pin);
        write(prefs.edit(), pins).apply();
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

    boolean clearVideoProgress(SharedPreferences.Editor editor) {
        return update(editor, pin -> {
            if (pin.video == null) return pin;
            VideoHistory.Entry cleared = pin.video.withoutWatchProgress();
            return cleared == pin.video ? pin : new Pin(VIDEO, null, cleared);
        });
    }

    void moveBook(String oldPath, String path) {
        SharedPreferences.Editor editor = prefs.edit();
        update(editor, pin -> pin.video == null && pin.path.equals(oldPath) ? new Pin(pin.kind, path, null) : pin);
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
}
