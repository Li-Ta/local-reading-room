package com.rita.pdftool;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract.Document;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.*;
import java.util.*;

import com.rita.pdftool.LibraryCheck.Entry;
import com.rita.pdftool.LibraryCheck.Monitor;

/** A foreground-requested snapshot. Never acquire new permissions or mutate user records here. */
final class LibraryInventory {
    static final int VIDEO = 3;
    static final String[] TYPES = {"PDF", "漫画", "小说", "视频"};
    final List<Entry> files = new ArrayList<>();
    final Set<String> empty = new LinkedHashSet<>();
    final Map<String,List<File>> moved = new LinkedHashMap<>();
    final Map<String,Uri> parents = new HashMap<>();
    final int[] totals = new int[4];
    final long[] bytes = new long[4];
    long totalBytes;
    int unread, unknown, failed, directories;
    boolean limited, needsAccess;
    private final Set<String> identities = new HashSet<>();
    private final Context app;
    private final Monitor monitor;
    private final Map<String,String> blocked;
    private final VideoHistory history;
    private final Uri tree;
    private boolean searchOnly;
    private final Map<String,VideoHistory.Entry> watched = new HashMap<>();
    private final Set<String> favoriteVideos = new HashSet<>();
    private final List<Set<String>> favorites = new ArrayList<>();

    LibraryInventory(Context context, Monitor monitor) {
        this.app = context.getApplicationContext();
        this.monitor = monitor;
        blocked = new VideoFolderBlocks(app).entries();
        history = new VideoHistory(app);
        tree = history.tree();
    }

    void scan(boolean videosOnly) {
        searchOnly = videosOnly;
        boolean allFiles = Util.hasAllFiles(app);
        boolean videoTree = VideoHistory.isDocument(tree);
        needsAccess = !allFiles && (!videosOnly || !videoTree);
        Map<File,Integer> roots = new LinkedHashMap<>();
        if (allFiles) {
            List<File> shared = Util.sharedStorageRoots(app);
            if (!videosOnly) for (int k = 0; k < VIDEO; k++) {
                String path = Prefs.scanRoot(k);
                if (path.isEmpty()) for (File root : shared) roots.merge(root, 1 << k, (a,b) -> a | b);
                else roots.merge(new File(Util.canonicalPath(path)), 1 << k, (a,b) -> a | b);
            }
            if (!videoTree) for (File root : shared) roots.merge(root, 8, (a,b) -> a | b);
            for (Map.Entry<File,Integer> root : roots.entrySet()) {
                File dir = root.getKey();
                if (!dir.isDirectory()) { failed++; continue; }
                walk(dir, root.getValue(), 0, shared.contains(dir));
            }
        }
        if (videoTree) walkTree();
        if (!videosOnly) annotate();
    }

    private void annotate() {
        for (HomeResumePins.Pin pin : new HomeResumePins(app).entries())
            if (pin.video != null) watched.put(videoKey(pin.video.uri), pin.video);
        for (VideoHistory.Entry e : history.favorites()) {
            String key = videoKey(e.uri);
            favoriteVideos.add(key);
            watched.put(key, e);
        }
        for (VideoHistory.Entry e : history.entries()) watched.put(videoKey(e.uri), e);
        for (int k = 0; k < VIDEO; k++) favorites.add(new HashSet<>(Prefs.getFavList(k)));
        int count = 0;
        for (Entry file : files) {
            LibraryCheck.check(monitor);
            monitor.progress("整理阅读记录", ++count, files.size());
            if (file.kind == VIDEO) {
                Uri uri = videoUri(file);
                String key = videoKey(uri);
                VideoHistory.Entry state = watched.get(key);
                file.favorite = favoriteVideos.contains(key);
                file.unread = history.openedAt(uri) == 0 && (state == null || (!state.finished && state.position <= 0));
                file.progress = file.unread ? "未看" : state == null ? "已打开" : state.label();
            } else {
                file.favorite = favorites.get(file.kind).contains(file.path);
                String label;
                if (file.kind == Prefs.SCOPE_NOVEL) {
                    Prefs.NovelPosition pos = Prefs.getNovelPosition(file.path, false);
                    label = pos == null ? null : pos.label();
                } else {
                    Prefs.Progress pos = Prefs.getProgress(file.path, false);
                    label = pos == null ? null : pos.label();
                }
                file.unread = label == null && !Prefs.isRead(file.path) && Prefs.getOpenTime(file.path) == 0;
                file.progress = label != null && Prefs.isShowProgress() ? label : file.unread ? "未读" : "已打开";
            }
            if (file.unread) unread++;
        }
        if (Util.hasAllFiles(app)) {
            String[] recent = {Prefs.getRecentRaw(), Prefs.getComicRecentRaw(), Prefs.getNovelRecentRaw()};
            for (int k = 0; k < VIDEO; k++) {
                LibraryCheck.check(monitor);
                List<String> old = new ArrayList<>(favorites.get(k));
                old.addAll(Prefs.splitPathList(recent[k]));
                old.removeIf(Prefs::isTransientPath);
                List<File> current = new ArrayList<>();
                for (Entry file : files) if (file.kind == k) current.add(new File(file.path));
                moved.putAll(BookRelink.fromScan(old, current));
            }
        }
        files.sort((a,b) -> Long.compare(b.bytes, a.bytes));
    }

    private void add(Entry file) {
        if (totals[file.kind] >= Util.SCAN_MAX_COUNT) { limited = true; return; }
        if (!identities.add(file.identity)) return;
        files.add(file);
        totals[file.kind]++;
        if (file.bytes < 0) unknown++;
        else { totalBytes += file.bytes; bytes[file.kind] += file.bytes; }
    }

    /** Update this foreground snapshot only. Preserve all history and favorite records. */
    void forget(Set<Entry> removed) {
        if (removed.isEmpty()) return;
        Set<File> paths = new HashSet<>();
        Set<File> directories = new LinkedHashSet<>();
        files.removeIf(file -> {
            if (!removed.contains(file)) return false;
            identities.remove(file.identity);
            parents.remove(file.identity);
            totals[file.kind]--;
            if (file.bytes < 0) unknown--;
            else {
                totalBytes -= file.bytes;
                bytes[file.kind] -= file.bytes;
            }
            if (file.unread) unread--;
            File path = new File(file.path);
            paths.add(path);
            directories.add(path.getParentFile());
            FileStatCache.invalidate(file.path);
            return true;
        });
        moved.values().removeIf(candidates -> {
            candidates.removeIf(paths::contains);
            return candidates.isEmpty();
        });
        try {
            directories.removeAll(Util.sharedStorageRoots(app));
            for (int k = 0; k < VIDEO; k++) directories.remove(new File(Prefs.scanRoot(k)));
            for (File parent : directories) {
                if (empty.size() >= Util.SCAN_MAX_COUNT) break;
                if (parent == null) continue;
                String[] names = parent.list();
                if (names != null && names.length == 0) empty.add(parent.getAbsolutePath());
            }
        } catch (RuntimeException unavailable) { failed++; }
    }

    private int allowed(File dir, int mask) {
        String path = dir.getAbsolutePath();
        for (int k = 0; k < VIDEO; k++)
            if ((mask & 1 << k) != 0 && Prefs.isExcluded(path, k)) mask &= ~(1 << k);
        if ((mask & 8) != 0 && VideoFolderBlocks.blocksPath(path, blocked)) mask &= ~8;
        return mask;
    }

    // Traverse shared roots once across all active categories. lstat skips aliases and identifies hard links.
    private void walk(File dir, int mask, int depth, boolean shared) {
        LibraryCheck.check(monitor);
        if (depth > Util.SCAN_MAX_DEPTH) { limited = true; return; }
        mask = allowed(dir, mask);
        if (mask == 0) return;
        monitor.progress("扫描目录", ++directories, 0);
        String[] names = dir.list();
        if (names == null) { failed++; return; }
        if (!searchOnly && names.length == 0 && depth > 0 && empty.size() < Util.SCAN_MAX_COUNT)
            empty.add(dir.getAbsolutePath());
        int images = 0;
        long imageBytes = 0;
        for (String name : names) {
            LibraryCheck.check(monitor);
            if (name.startsWith(".")) continue;
            File f = new File(dir, name);
            String path = f.getAbsolutePath();
            StructStat stat;
            try { stat = Os.lstat(path); }
            catch (ErrnoException | SecurityException e) { failed++; continue; }
            if (OsConstants.S_ISDIR(stat.st_mode)) {
                if (shared && depth == 0 && "Android".equalsIgnoreCase(name)) {
                    File media = new File(f, "media");
                    if (media.isDirectory() && media.getAbsolutePath().equals(Util.canonicalPath(media.getPath())))
                        walk(media, mask, depth + 2, true);
                } else walk(f, mask, depth + 1, shared);
                continue;
            }
            if (!OsConstants.S_ISREG(stat.st_mode)) continue;
            if ((mask & 2) != 0 && ImageFolder.isImageName(name)) {
                images++; imageBytes += stat.st_size; continue;
            }
            int kind = (mask & 1) != 0 && Util.isPdfName(name) ? 0
                    : (mask & 2) != 0 && Util.isComicContainerName(name) ? 1
                    : (mask & 4) != 0 && Util.isNovelName(name) ? 2
                    : (mask & 8) != 0 && VideoFormats.accepts(name, null) ? VIDEO : -1;
            if (kind < 0 || Prefs.isTransientPath(path)) continue;
            String identity = stat.st_ino > 0 ? stat.st_dev + ":" + stat.st_ino : path;
            add(new Entry(identity, name, path, kind, stat.st_size, searchOnly ? null : new LocalSource(f, stat)));
        }
        if ((mask & 2) != 0 && (depth > 0 || !shared)
                && (images >= ImageFolder.MIN_IMAGES || images > 0 && Prefs.keepPartialComic(dir.getPath()))
                && !ImageFolder.isSystemMediaDir(dir.getName()) && !new File(dir, ".nomedia").exists())
            add(new Entry(dir.getPath(), dir.getName(), dir.getPath(), 1, imageBytes, null));
    }

    private static final class LocalSource implements LibraryCheck.LocalFile {
        final File file;
        final long device, inode, modified, length;
        LocalSource(File file, StructStat st) {
            this.file = file;
            device = st.st_dev;
            inode = st.st_ino;
            modified = file.lastModified();
            length = st.st_size;
        }
        public InputStream open() throws IOException { return new FileInputStream(file); }
        public void deleteFile() throws IOException {
            if (!file.getAbsolutePath().equals(file.getCanonicalPath()) || !unchanged())
                throw new IOException("File changed");
            if (!file.delete()) throw new IOException("Delete failed");
        }
        public boolean unchanged() throws IOException {
            try {
                StructStat st = Os.lstat(file.getPath());
                return OsConstants.S_ISREG(st.st_mode) && st.st_dev == device && st.st_ino == inode
                        && st.st_size == length && file.lastModified() == modified;
            } catch (ErrnoException e) { throw new IOException(e); }
        }
    }

    private void walkTree() {
        ArrayDeque<Uri> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        queue.add(VideoDirectory.root(tree));
        while (!queue.isEmpty()) {
            LibraryCheck.check(monitor);
            if (seen.size() >= Util.SCAN_MAX_COUNT || totals[VIDEO] >= Util.SCAN_MAX_COUNT) {
                limited = true; break;
            }
            Uri parent = queue.removeFirst();
            if (!seen.add(VideoHistory.fastKey(parent))) continue;
            monitor.progress("扫描授权视频目录", ++directories, 0);
            try {
                for (VideoDirectory.Child child : VideoDirectory.children(app, parent, blocked, monitor::cancelled)) {
                    LibraryCheck.check(monitor);
                    if (child.folder) {
                        if (queue.size() < Util.SCAN_MAX_COUNT) queue.addLast(child.uri);
                        else limited = true;
                    } else {
                        if (totals[VIDEO] >= Util.SCAN_MAX_COUNT) { limited = true; break; }
                        String id = VideoHistory.fastKey(child.uri);
                        add(new Entry(id, child.name, child.uri.toString(), VIDEO, child.bytes,
                                searchOnly ? null : new DocumentSource(app.getContentResolver(), child)));
                        parents.put(id, parent);
                    }
                }
            } catch (IOException | SecurityException | IllegalArgumentException e) { failed++; }
        }
    }

    static String videoKey(Uri uri) {
        if (VideoHistory.isDocument(uri)) {
            String local = LocalDocuments.path(uri, false);
            if (local != null) return "f:" + local;
        }
        return VideoHistory.fastKey(uri);
    }

    static Uri videoUri(Entry file) {
        return file.path.startsWith("/") ? Uri.fromFile(new File(file.path)) : Uri.parse(file.path);
    }

    private static final class DocumentSource implements LibraryCheck.Source {
        final ContentResolver resolver;
        final VideoDirectory.Child file;
        DocumentSource(ContentResolver resolver, VideoDirectory.Child file) {
            this.resolver = resolver; this.file = file;
        }
        public InputStream open() throws IOException {
            InputStream in = resolver.openInputStream(file.uri);
            if (in == null) throw new IOException();
            return in;
        }
        public boolean unchanged() {
            try (Cursor c = resolver.query(file.uri, new String[]{Document.COLUMN_SIZE,
                    Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
                return c != null && c.moveToFirst() && !c.isNull(0)
                        && c.getLong(0) == file.bytes && c.getLong(1) == file.modified;
            } catch (RuntimeException ignored) { return false; }
        }
    }
}
