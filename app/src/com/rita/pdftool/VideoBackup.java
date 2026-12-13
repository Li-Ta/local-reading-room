package com.rita.pdftool;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Imported locations are only hints. No URI in a backup is opened or granted access. */
final class VideoBackup {
    // One pending list is shared by manual links, directory batches and imports.
    private static final Object WRITE_LOCK = new Object();
    private final Context context;
    private final SharedPreferences prefs;

    VideoBackup(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("video_backup_pending", Context.MODE_PRIVATE);
    }

    static boolean isVideo(Context context, Uri uri, String title) {
        if (title == null || !VideoHistory.isDocument(uri)) return false;
        String mime = null;
        try { mime = context.getContentResolver().getType(uri); }
        catch (RuntimeException ignored) { }
        return VideoFormats.accepts(title, mime);
    }

    static Intent pickVideo() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
    }

    static final class Record {
        final String title, hint;
        final int position, duration;
        final long bytes;
        final boolean recent, favorite, finished;

        Record(String title, String hint, int position, int duration, boolean recent, boolean favorite, boolean finished) {
            this(title, hint, position, duration, recent, favorite, finished, -1);
        }

        Record(String title, String hint, int position, int duration, boolean recent, boolean favorite, boolean finished, long bytes) {
            this.title = title;
            this.hint = hint;
            this.bytes = bytes < 0 ? -1 : bytes;
            this.duration = Math.max(0, duration);
            this.position = Math.max(0, duration > 0 ? Math.min(position, duration) : position);
            this.recent = recent;
            this.favorite = favorite;
            this.finished = finished && this.position == 0;
        }

        String key() { return hint.length() + ":" + hint + title; }

        JSONObject json() throws JSONException {
            return new JSONObject().put("title", title).put("locationHint", hint).put("position", position)
                    .put("duration", duration).put("bytes", bytes).put("recent", recent).put("favorite", favorite).put("finished", finished);
        }

        Record merge(Record other) {
            // A completed record stores position zero. Never let that erase a rewatch.
            return new Record(title, hint, Math.max(position, other.position), Math.max(duration, other.duration),
                    recent || other.recent, favorite || other.favorite, finished || other.finished,
                    bytes >= 0 ? bytes : other.bytes);
        }

        Record withPending(Record pending) {
            if (!finished && position == 0) return merge(pending);
            // A live local position or completion supersedes a stale imported hint.
            return new Record(title, hint, position, duration > 0 ? duration : pending.duration,
                    recent || pending.recent, favorite || pending.favorite, finished,
                    bytes >= 0 ? bytes : pending.bytes);
        }
    }

    String pendingSummary() {
        // Older versions stored only JSON. Avoid parsing a full backup while building the settings page.
        int count = prefs.getInt("count", prefs.contains("records") ? -1 : 0);
        return count < 0 ? "查看待关联记录" : count + " 条待关联";
    }

    Map<String, Record> pending() {
        try { return records(new JSONArray(prefs.getString("records", "[]"))); }
        catch (JSONException ignored) { return new LinkedHashMap<>(); }
    }

    JSONObject exportData() throws JSONException {
        Map<String, Record> records = new LinkedHashMap<>();
        VideoHistory history = new VideoHistory(context);
        for (VideoHistory.Entry entry : history.entries()) add(records, fromEntry(entry, true, false));
        for (VideoHistory.Entry entry : history.favorites()) add(records, fromEntry(entry, false, true));
        for (Record hint : pending().values()) records.merge(hint.key(), hint, Record::withPending);
        return new JSONObject().put("records", encode(records))
                .put("blockedFolders", new JSONObject(new VideoFolderBlocks(context).entries()));
    }

    private Record fromEntry(VideoHistory.Entry e, boolean recent, boolean favorite) {
        String mapped = LocalDocuments.path(e.uri, false);
        String hint = mapped != null ? mapped : e.uri.toString();
        // For authorized providers without a local path, preserve identity as a hint only.
        return new Record(e.title, hint, e.position, e.duration, recent, favorite, e.finished, VideoFileInfo.size(context, e.uri));
    }

    int previewPending(JSONObject data) {
        Map<String, Record> combined = pending();
        if (data != null) for (Record record : records(data.optJSONArray("records")).values()) add(combined, record);
        return combined.size();
    }

    int importData(JSONObject data) throws JSONException {
        if (data == null) return pending().size();
        Map<String, Record> incoming = records(data.optJSONArray("records"));
        int count;
        synchronized (WRITE_LOCK) {
            Map<String, Record> combined = pending();
            for (Record record : incoming.values()) add(combined, record);
            save(combined);
            count = combined.size();
        }
        JSONObject blocked = data.optJSONObject("blockedFolders");
        if (blocked != null) {
            VideoFolderBlocks blocks = new VideoFolderBlocks(context);
            Map<String, String> existing = blocks.entries();
            java.util.Iterator<String> keys = blocked.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object raw = blocked.opt(key);
                if (raw instanceof String && ((String) raw).length() <= 512 && key.length() <= 4096
                        && !existing.containsKey(key) && validBlock(key)) blocks.add(key, (String) raw);
            }
        }
        return count;
    }

    private static boolean validBlock(String key) {
        if (key.startsWith("document:") || key.startsWith("uri:content://")) return true;
        if (!key.startsWith("path:/") || key.length() <= 6) return false;
        String path = key.substring(5);
        return !path.contains("/../") && !path.endsWith("/..") && !path.contains("/./") && !path.endsWith("/.")
                && path.indexOf('\0') < 0 && !path.endsWith("/");
    }

    static final class Link {
        final Uri video, parent;
        final String name;
        Link(Uri video, Uri parent, String name) {
            this.video = video; this.parent = parent; this.name = name;
        }
    }

    boolean link(String key, Uri video, Uri parent, String chosenName) throws JSONException {
        return linkAll(Collections.singletonMap(key, new Link(video, parent, chosenName))).contains(key);
    }

    Set<String> linkAll(Map<String, Link> selected) throws JSONException {
        synchronized (WRITE_LOCK) {
            Map<String, Record> records = pending();
            Set<String> done = new LinkedHashSet<>();
            VideoHistory history = new VideoHistory(context);
            VideoHistory.RestoreBatch batch = history.new RestoreBatch();
            for (Record record : records.values()) {
                String key = record.key();
                Link link = selected.get(key);
                if (link == null) continue;
                VideoHistory.Entry saved = new VideoHistory.Entry(null, link.name, record.position, record.duration,
                        record.finished, link.parent);
                try {
                    if (batch.add(saved, link.video, record.recent, record.favorite)) done.add(key);
                } catch (RuntimeException ignored) { /* Leave this provider's record pending. */ }
            }
            if (done.isEmpty() || !batch.apply()) return Collections.emptySet();
            records.keySet().removeAll(done);
            save(records);
            return done;
        }
    }

    void forget(String key) throws JSONException {
        synchronized (WRITE_LOCK) {
            Map<String, Record> records = pending();
            records.remove(key);
            save(records);
        }
    }

    private static Map<String, Record> records(JSONArray array) {
        Map<String, Record> records = new LinkedHashMap<>();
        if (array == null) return records;
        // The enclosing backup already enforces its byte limit. Never silently truncate a valid export.
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            Object title = obj.opt("title"), hint = obj.opt("locationHint");
            if (!(title instanceof String) || !(hint instanceof String)) continue;
            String name = ((String) title).trim(), location = (String) hint;
            if (name.isEmpty() || name.length() > 512 || location.length() > 4096 || VideoFormats.isPlaylist(name)) continue;
            boolean recent = obj.optBoolean("recent"), favorite = obj.optBoolean("favorite");
            if (!recent && !favorite) continue;
            add(records, new Record(name, location, obj.optInt("position"), obj.optInt("duration"),
                    recent, favorite, obj.optBoolean("finished"), obj.optLong("bytes", -1)));
        }
        return records;
    }

    static void add(Map<String, Record> into, Record record) {
        into.merge(record.key(), record, Record::merge);
    }

    private static JSONArray encode(Map<String, Record> records) throws JSONException {
        JSONArray array = new JSONArray();
        for (Record record : records.values()) array.put(record.json());
        return array;
    }

    private void save(Map<String, Record> records) throws JSONException {
        prefs.edit().putString("records", encode(records).toString()).putInt("count", records.size()).apply();
    }
}
