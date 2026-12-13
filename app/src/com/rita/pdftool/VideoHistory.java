package com.rita.pdftool;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 最近只记录成功打开的视频；收藏与目录也保留各自的读取授权。 */
final class VideoHistory {
    static final String STORE = "video_history";
    private static final String KEY = "recent";
    private static final String FAVORITES = "favorites";
    private static final String TREE = "library_tree";
    private static final String OPENED_PREFIX = "opened_";
    private static final int LIMIT = 30;
    private final Context context;
    private final SharedPreferences prefs;
    private final HomeResumePins homePins;

    static final class Entry {
        final Uri uri;
        final String title;
        final int position;
        final int duration;
        final boolean finished;
        final Uri parent;

        Entry(Uri uri, String title, int position, int duration, boolean finished) {
            this(uri, title, position, duration, finished, null);
        }

        Entry(Uri uri, String title, int position, int duration, boolean finished, Uri parent) {
            this.uri = uri;
            this.parent = parent;
            this.title = title;
            this.position = Math.max(0, position);
            this.duration = Math.max(0, duration);
            // Completion stores a zero restart position. A nonzero saved position is an active rewatch.
            this.finished = finished && this.position == 0;
        }

        String label() {
            if (finished) return "已看完";
            int percent = VideoCompletion.percent(position, duration, false);
            return percent < 0 ? "继续观看" : "观看至 " + percent + "%";
        }

        Entry withoutWatchProgress() {
            return position == 0 && !finished ? this : new Entry(uri, title, 0, duration, false, parent);
        }

        static Entry fromJson(JSONObject value) {
            Uri uri = Uri.parse(value.optString("uri"));
            if (!isSource(uri)) return null;
            return new Entry(uri, value.optString("title", "视频"), value.optInt("position"),
                    value.optInt("duration"), value.optBoolean("finished", false),
                    value.has("parent") ? Uri.parse(value.optString("parent")) : null);
        }

        JSONObject toJson() throws org.json.JSONException {
            JSONObject value = new JSONObject().put("uri", uri.toString()).put("title", title)
                    .put("position", position).put("duration", duration).put("finished", finished);
            if (parent != null) value.put("parent", parent.toString());
            return value;
        }
    }

    VideoHistory(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        homePins = new HomeResumePins(context);
    }

    static boolean isDocument(Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && uri.getAuthority() != null;
    }

    static boolean isLocalFile(Uri uri) {
        return uri != null && "file".equals(uri.getScheme()) && uri.getPath() != null;
    }

    private static boolean isSource(Uri uri) { return isDocument(uri) || isLocalFile(uri); }

    private static String openedKey(Uri uri) { return OPENED_PREFIX + Prefs.keyOf(uri.toString()); }

    long openedAt(Uri uri) { return prefs.getLong(openedKey(uri), 0); }
    void markOpened(Uri uri) {
        long now = System.currentTimeMillis();
        SharedPreferences.Editor editor = prefs.edit().putLong(openedKey(uri), now);
        // A direct path and an existing SAF record can identify the same video.
        Entry saved = find(uri);
        if (saved != null) editor.putLong(openedKey(saved.uri), now);
        editor.apply();
    }

    private String cachedRecentRaw;
    private List<Entry> cachedRecent;
    private String cachedFavRaw;
    private List<Entry> cachedFav;

    List<Entry> entries() {
        String raw = prefs.getString(KEY, "[]");
        if (raw.equals(cachedRecentRaw) && cachedRecent != null) return new ArrayList<>(cachedRecent);
        List<Entry> parsed = parseList(raw, LIMIT);
        cachedRecentRaw = raw;
        cachedRecent = parsed;
        return new ArrayList<>(parsed);
    }

    List<Entry> favorites() {
        String raw = prefs.getString(FAVORITES, "[]");
        if (raw.equals(cachedFavRaw) && cachedFav != null) return new ArrayList<>(cachedFav);
        List<Entry> parsed = parseList(raw, Integer.MAX_VALUE);
        cachedFavRaw = raw;
        cachedFav = parsed;
        return new ArrayList<>(parsed);
    }

    private static List<Entry> parseList(String raw, int limit) {
        List<Entry> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length() && result.size() < limit; i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                Entry entry = Entry.fromJson(item);
                if (entry != null) result.add(entry);
            }
        } catch (org.json.JSONException ignored) { }
        return result;
    }

    static boolean same(Uri a, Uri b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        if (isLocalFile(a) && isLocalFile(b)) {
            return sameLocalPath(a.getPath(), b.getPath());
        }
        if (isLocalFile(a) || isLocalFile(b)) {
            String left = isLocalFile(a) ? Util.canonicalPath(a.getPath()) : LocalDocuments.path(a, false);
            String right = isLocalFile(b) ? Util.canonicalPath(b.getPath()) : LocalDocuments.path(b, false);
            return left != null && left.equals(right);
        }
        if (!java.util.Objects.equals(a.getAuthority(), b.getAuthority())) return false;
        try { return DocumentsContract.getDocumentId(a).equals(DocumentsContract.getDocumentId(b)); }
        catch (IllegalArgumentException e) { return false; }
    }

    static boolean sameLocalPath(String left, String right) {
        if (left == null || right == null) return false;
        if (left.equals(right)) return true;
        if (!sameLeafOrRelative(left, right)) return false;
        return Util.canonicalPath(left).equals(Util.canonicalPath(right));
    }

    private static boolean sameLeafOrRelative(String left, String right) {
        if (left.endsWith("/") || right.endsWith("/")
                || left.contains("/./") || right.contains("/./")
                || left.contains("/../") || right.contains("/../")
                || left.endsWith("/.") || right.endsWith("/.")
                || left.endsWith("/..") || right.endsWith("/..")) return true;
        int leftSlash = left.lastIndexOf('/');
        int rightSlash = right.lastIndexOf('/');
        String leftName = leftSlash >= 0 ? left.substring(leftSlash + 1) : left;
        String rightName = rightSlash >= 0 ? right.substring(rightSlash + 1) : right;
        return leftName.equals(rightName);
    }

    /** Fast in-memory identity key for O(N) deduplication and lookup without disk I/O. */
    static String fastKey(Uri uri) {
        if (uri == null) return "";
        if (isLocalFile(uri)) return "f:" + uri.getPath();
        if (isDocument(uri)) {
            try { return "d:" + uri.getAuthority() + ":" + DocumentsContract.getDocumentId(uri); }
            catch (IllegalArgumentException ignored) { }
        }
        return "u:" + uri.toString();
    }

    static Entry lookup(List<Entry> entries, Uri uri) {
        for (Entry entry : entries) if (same(entry.uri, uri)) return entry;
        return null;
    }

    Entry find(Uri uri) {
        Entry recent = lookup(entries(), uri);
        if (recent != null) return recent;
        Entry favorite = lookup(favorites(), uri);
        return favorite != null ? favorite : homePins.findVideo(uri);
    }

    boolean isFavorite(Uri uri) { return lookup(favorites(), uri) != null; }

    boolean toggleFavorite(Entry entry) {
        if (isFavorite(entry.uri)) { removeFavorite(entry.uri); return true; }
        if (!retain(entry.uri)) return false;
        List<Entry> saved = favorites();
        saved.add(0, entry);
        write(FAVORITES, saved);
        return true;
    }

    Uri tree() { return Uri.parse(prefs.getString(TREE, "")); }

    boolean setTree(Uri tree) {
        if (!isDocument(tree) || !DocumentsContract.isTreeUri(tree) || !retain(tree)) return false;
        Uri old = tree();
        prefs.edit().putString(TREE, tree.toString()).apply();
        releaseUnused(old);
        return true;
    }

    void clearTree() {
        Uri old = tree();
        prefs.edit().remove(TREE).apply();
        releaseUnused(old);
    }

    private static Uri grantFor(Uri uri) {
        return DocumentsContract.isTreeUri(uri) ? DocumentsContract.buildTreeDocumentUri(
                uri.getAuthority(), DocumentsContract.getTreeDocumentId(uri)) : uri;
    }

    boolean retain(Uri uri) {
        if (isLocalFile(uri)) return Util.hasAllFiles(context);
        if (!isDocument(uri)) return false;
        // https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions
        Uri grant = grantFor(uri);
        for (android.content.UriPermission permission : context.getContentResolver().getPersistedUriPermissions()) {
            if (permission.isReadPermission() && grant.equals(permission.getUri())) return true;
        }
        try {
            context.getContentResolver().takePersistableUriPermission(grant, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return true;
        } catch (SecurityException | IllegalArgumentException e) { return false; }
    }

    void save(Entry entry) {
        List<Entry> entries = entries();
        Entry replaced = lookup(entries, entry.uri);
        Entry pinned = homePins.findVideo(entry.uri);
        entries.removeIf(old -> same(old.uri, entry.uri));
        // A previously granted document can still open when broad access is later revoked.
        Entry previous = replaced != null && isDocument(replaced.uri) ? replaced : pinned != null ? pinned : replaced;
        Uri location = previous != null && isDocument(previous.uri) && isLocalFile(entry.uri) ? previous.uri : entry.uri;
        Entry savedEntry = new Entry(location, entry.title, entry.position, entry.duration, entry.finished,
                entry.parent != null ? entry.parent : previous == null ? null : previous.parent);
        entries.add(0, savedEntry);
        Entry evicted = entries.size() > LIMIT ? entries.remove(entries.size() - 1) : null;
        SharedPreferences.Editor editor = prefs.edit().putString(KEY, encode(entries));
        List<Entry> saved = favorites();
        Entry favorite = lookup(saved, entry.uri);
        if (favorite != null) {
            saved.set(saved.indexOf(favorite), new Entry(favorite.uri, entry.title, entry.position, entry.duration, entry.finished, entry.parent != null ? entry.parent : favorite.parent));
            editor.putString(FAVORITES, encode(saved));
        }
        if (pinned != null) homePins.updateVideo(editor, pinned.uri, savedEntry);
        editor.apply();
        if (replaced != null) releaseUnused(replaced.uri);
        // Eviction only bounds the Recent list. Keep the opened marker until history is cleared.
        if (evicted != null) releaseGrantIfUnused(evicted.uri);
        if (pinned != null && !pinned.uri.equals(location)) releaseUnused(pinned.uri);
    }

    boolean clearCompletion(Uri uri) {
        List<Entry> recent = entries(), saved = favorites();
        boolean changed = clearCompletion(recent, uri) | clearCompletion(saved, uri);
        Entry pinned = homePins.findVideo(uri);
        SharedPreferences.Editor editor = prefs.edit();
        if (pinned != null && pinned.finished) {
            homePins.updateVideo(editor, uri, new Entry(pinned.uri, pinned.title, pinned.position, pinned.duration, false, pinned.parent));
            changed = true;
        }
        if (changed) editor.putString(KEY, encode(recent)).putString(FAVORITES, encode(saved)).apply();
        return changed;
    }

    private static boolean clearCompletion(List<Entry> list, Uri uri) {
        Entry entry = lookup(list, uri);
        if (entry == null || !entry.finished) return false;
        list.set(list.indexOf(entry), new Entry(entry.uri, entry.title, entry.position, entry.duration, false, entry.parent));
        return true;
    }

    boolean clearWatchHistory() {
        List<Entry> recent = entries();
        List<Entry> saved = favorites();
        SharedPreferences.Editor editor = prefs.edit().remove(KEY);
        boolean changed = !recent.isEmpty();
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith(OPENED_PREFIX)) continue;
            editor.remove(key);
            changed = true;
        }
        boolean favoritesChanged = false;
        for (int i = 0; i < saved.size(); i++) {
            Entry entry = saved.get(i);
            Entry cleared = entry.withoutWatchProgress();
            if (cleared == entry) continue;
            saved.set(i, cleared);
            favoritesChanged = true;
        }
        if (favoritesChanged) editor.putString(FAVORITES, encode(saved));
        boolean pinsChanged = homePins.clearVideoProgress(editor);
        // 最近、收藏进度和首页固定项共用一次更新。
        // https://developer.android.com/reference/android/content/SharedPreferences.Editor#apply()
        editor.apply();
        if (!recent.isEmpty()) {
            java.util.Set<Uri> keep = new java.util.HashSet<>();
            Uri treeUri = tree();
            if (isDocument(treeUri)) keep.add(grantFor(treeUri));
            for (Entry entry : saved) if (isDocument(entry.uri)) keep.add(grantFor(entry.uri));
            for (HomeResumePins.Pin pin : homePins.entries()) {
                if (pin.video != null && isDocument(pin.video.uri)) keep.add(grantFor(pin.video.uri));
            }
            java.util.Set<Uri> released = new java.util.HashSet<>();
            for (Entry entry : recent) {
                if (!isDocument(entry.uri)) continue;
                Uri grant = grantFor(entry.uri);
                if (!keep.contains(grant) && released.add(grant)) release(grant);
            }
        }
        return changed || favoritesChanged || pinsChanged;
    }

    // 授权或存储卷变化也可能导致暂时读不到，只用来提示用户核对。
    // https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions
    static boolean isUnavailable(Context context, Uri uri, boolean localAccess) {
        if (isLocalFile(uri)) return localAccess && !new File(uri.getPath()).isFile();
        try (AssetFileDescriptor fd = context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            return fd == null;
        } catch (FileNotFoundException | SecurityException error) {
            return true;
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }

    int removeRecentEntries(List<Entry> selected) {
        List<Entry> recent = entries();
        List<Entry> removed = new ArrayList<>();
        for (Entry entry : recent) {
            for (Entry candidate : selected) {
                // 保留检查之后重新播放或重新关联的记录。
                if (!entry.uri.equals(candidate.uri) || entry.position != candidate.position
                        || entry.finished != candidate.finished) continue;
                removed.add(entry);
                break;
            }
        }
        if (removed.isEmpty()) return 0;
        recent.removeAll(removed);
        write(KEY, recent);
        for (Entry entry : removed) releaseUnused(entry.uri);
        return removed.size();
    }

    private boolean relinkAuthorized(Entry old, Uri uri, boolean recent, boolean favorite) {
        RestoreBatch batch = new RestoreBatch();
        return batch.addAuthorized(old, uri, recent, favorite) && batch.apply();
    }

    /** One worker owns a batch. Keep local rows in place and append imports in backup order. */
    final class RestoreBatch {
        private final String recentBefore = prefs.getString(KEY, "[]");
        private final String savedBefore = prefs.getString(FAVORITES, "[]");
        private final List<Entry> recent = parseList(recentBefore, LIMIT);
        private final List<Entry> saved = parseList(savedBefore, Integer.MAX_VALUE);
        private final java.util.Map<Uri, Boolean> grants = new java.util.HashMap<>();
        private final List<Entry> pins = new ArrayList<>();

        boolean add(Entry old, Uri uri, boolean wasRecent, boolean wasFavorite) {
            // A SAF tree grants access to all of its children. Check it once per batch.
            Uri grant = isDocument(uri) ? grantFor(uri) : uri;
            if (!grants.computeIfAbsent(grant, VideoHistory.this::retain)) return false;
            return addAuthorized(old, uri, wasRecent, wasFavorite);
        }

        private boolean addAuthorized(Entry old, Uri uri, boolean wasRecent, boolean wasFavorite) {
            Entry localRecent = lookup(recent, uri), localSaved = lookup(saved, uri);
            // Never evict a newer local row to report an older import as successful.
            if (wasRecent && localRecent == null && recent.size() >= LIMIT) return false;
            Entry pinned = homePins.findVideo(uri);
            Entry local = localRecent != null ? localRecent : localSaved != null ? localSaved : pinned;
            boolean keepLocal = local != null && (local.position > 0 || local.finished);
            Entry replacement = new Entry(uri, old.title, keepLocal ? local.position : old.position,
                    Math.max(old.duration, local == null ? 0 : local.duration),
                    keepLocal ? local.finished : old.finished, old.parent);
            if (wasRecent || localRecent != null) putRestored(recent, localRecent, replacement);
            if (wasFavorite || localSaved != null) putRestored(saved, localSaved, replacement);
            if (pinned != null) pins.add(replacement);
            return true;
        }

        boolean apply() {
            String recentAfter = encode(recent), savedAfter = encode(saved);
            // If playback changed the library during a slow provider query, retry later.
            if (!recentBefore.equals(prefs.getString(KEY, "[]"))
                    || !savedBefore.equals(prefs.getString(FAVORITES, "[]"))) return false;
            prefs.edit().putString(KEY, recentAfter).putString(FAVORITES, savedAfter).apply();
            for (Entry pin : pins) {
                SharedPreferences.Editor editor = prefs.edit();
                homePins.updateVideo(editor, pin.uri, pin);
                editor.apply();
            }
            return true;
        }
    }

    static void putRestored(List<Entry> rows, Entry local, Entry replacement) {
        if (local == null) rows.add(replacement);
        else rows.set(rows.indexOf(local), replacement);
    }

    /** Update both saved lists without treating a relocation as a new playback. */
    boolean move(Uri old, Uri target, String title, Uri parent) {
        if (find(old) == null || isLocalFile(target) && !new java.io.File(target.getPath()).isFile()) return false;
        if (!retain(target)) return false;
        return moveAuthorized(old, target, title, parent);
    }

    private boolean moveAuthorized(Uri old, Uri target, String title, Uri parent) {
        List<Entry> recent = entries(), favorite = favorites();
        Entry oldRecent = lookup(recent, old), oldFavorite = lookup(favorite, old);
        Entry oldPin = homePins.findVideo(old);
        Entry original = oldRecent != null ? oldRecent : oldFavorite != null ? oldFavorite : oldPin;
        if (original == null) return false;
        Entry current = lookup(recent, target);
        if (current == null) current = lookup(favorite, target);
        if (current == null) current = homePins.findVideo(target);
        boolean finished = original.finished || current != null && current.finished;
        int duration = Math.max(original.duration, current == null ? 0 : current.duration);
        int position = Math.max(original.position, current == null ? 0 : current.position);
        Entry replacement = new Entry(target, title, position, duration, finished, parent);
        replaceLocation(recent, old, target, replacement);
        replaceLocation(favorite, old, target, replacement);
        long opened = Math.max(openedAt(old), openedAt(target));
        if (oldRecent != null) opened = Math.max(opened, openedAt(oldRecent.uri));
        if (oldFavorite != null) opened = Math.max(opened, openedAt(oldFavorite.uri));
        if (current != null) opened = Math.max(opened, openedAt(current.uri));
        // Write records and their sort time together; a move is not a fresh playback.
        // https://developer.android.com/reference/android/content/SharedPreferences.Editor#apply()
        SharedPreferences.Editor editor = prefs.edit().putString(KEY, encode(recent)).putString(FAVORITES, encode(favorite));
        if (opened > 0) editor.putLong(openedKey(target), opened);
        homePins.updateVideo(editor, old, replacement);
        editor.apply();
        if (!old.equals(target)) releaseUnused(old);
        return true;
    }

    private static void replaceLocation(List<Entry> list, Uri old, Uri target, Entry replacement) {
        boolean inserted = false;
        for (java.util.ListIterator<Entry> it = list.listIterator(); it.hasNext();) {
            Entry entry = it.next();
            if (!same(entry.uri, old) && !same(entry.uri, target)) continue;
            if (!inserted) { it.set(replacement); inserted = true; }
            else it.remove();
        }
    }

    void remove(Uri uri) { removeFrom(KEY, entries(), uri); }

    void removeFavorite(Uri uri) { removeFrom(FAVORITES, favorites(), uri); }

    private void removeFrom(String key, List<Entry> entries, Uri uri) {
        Entry removed = lookup(entries, uri);
        if (removed == null) return;
        entries.remove(removed);
        write(key, entries);
        releaseUnused(removed.uri);
    }

    void releaseUnused(Uri uri) {
        if (find(uri) == null) prefs.edit().remove(openedKey(uri)).apply();
        releaseGrantIfUnused(uri);
    }

    private void releaseGrantIfUnused(Uri uri) {
        if (!isDocument(uri)) return;
        Uri grant = grantFor(uri);
        if (grant.equals(tree())) return;
        for (Entry entry : entries()) if (isDocument(entry.uri) && grant.equals(grantFor(entry.uri))) return;
        for (Entry entry : favorites()) if (isDocument(entry.uri) && grant.equals(grantFor(entry.uri))) return;
        for (HomeResumePins.Pin pin : homePins.entries())
            if (pin.video != null && isDocument(pin.video.uri) && grant.equals(grantFor(pin.video.uri))) return;
        release(grant);
    }

    private void release(Uri uri) {
        try {
            context.getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException | IllegalArgumentException ignored) { }
    }

    private void write(String key, List<Entry> entries) {
        prefs.edit().putString(key, encode(entries)).apply();
    }

    private static String encode(List<Entry> entries) {
        JSONArray array = new JSONArray();
        for (Entry entry : entries) {
            try {
                array.put(entry.toJson());
            } catch (org.json.JSONException ignored) { }
        }
        return array.toString();
    }

    static String time(int milliseconds) {
        int seconds = Math.max(0, milliseconds) / 1000;
        if (seconds >= 3600) return String.format(Locale.ROOT, "%d:%02d:%02d",
                seconds / 3600, seconds / 60 % 60, seconds % 60);
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
}
