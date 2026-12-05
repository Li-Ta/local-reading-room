package com.rita.pdftool;

import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 书架条目文件元数据短时缓存。
 *
 * <p>避免 ListView / GridView 的 {@code getView()} 在主线程对每一行反复执行
 * {@code File.exists() / isFile() / length() / lastModified()} 系统调用。
 * 扫描线程与磁盘快照线程在后台预热；删除、重扫或超时后自动失效。
 */
public final class FileStatCache {

    public static final class Stat {
        public final boolean exists;
        public final boolean isFile;
        public final boolean isDirectory;
        public final long length;
        public final long lastModified;
        final long lastStatusChange;
        final long checkedAt;

        Stat(boolean exists, boolean isFile, boolean isDirectory,
             long length, long lastModified, long lastStatusChange, long checkedAt) {
            this.exists = exists;
            this.isFile = isFile;
            this.isDirectory = isDirectory;
            this.length = length;
            this.lastModified = lastModified;
            this.lastStatusChange = lastStatusChange;
            this.checkedAt = checkedAt;
        }

        boolean changedAfter(long baseline) {
            return exists && (lastModified > baseline || lastStatusChange > baseline);
        }
    }

    private static final long TTL_MS = 45_000L;
    private static final int MAX_ENTRIES = 8192;
    private static final Stat MISSING = new Stat(false, false, false, 0L, 0L, 0L, 0L);
    private static final ConcurrentHashMap<String, Stat> MAP = new ConcurrentHashMap<>(512);

    private FileStatCache() { }

    public static Stat of(File file) {
        if (file == null) return MISSING;
        return of(file.getAbsolutePath(), file);
    }

    public static Stat of(String path) {
        if (path == null || path.isEmpty()) return MISSING;
        return of(path, null);
    }

    private static Stat of(String path, File existingFile) {
        long now = System.currentTimeMillis();
        Stat cached = MAP.get(path);
        if (cached != null && now - cached.checkedAt <= TTL_MS) {
            return cached;
        }
        return statAndPut(path, existingFile != null ? existingFile : new File(path), now);
    }

    /** A fresh background scan can replace the cached metadata immediately. */
    static Stat refresh(File file) {
        return statAndPut(file.getAbsolutePath(), file, System.currentTimeMillis());
    }

    /** 后台批量预热元数据（应在扫描/加载缓存的后台线程调用）。 */
    public static void warm(Collection<File> files) {
        if (files == null || files.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (File f : files) {
            if (f == null) continue;
            statAndPut(f.getAbsolutePath(), f, now);
        }
    }

    public static void invalidate(String path) {
        if (path != null) MAP.remove(path);
    }

    public static void invalidateAll(Collection<String> paths) {
        if (paths == null) return;
        for (String p : paths) if (p != null) MAP.remove(p);
    }

    public static void clear() {
        MAP.clear();
    }

    private static Stat statAndPut(String path, File f, long now) {
        if (MAP.size() >= MAX_ENTRIES) {
            MAP.clear();
        }
        Stat stat = read(f, now);
        MAP.put(path, stat);
        return stat;
    }

    private static Stat read(File f, long now) {
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                StructStat st = Os.stat(f.getAbsolutePath());
                boolean file = OsConstants.S_ISREG(st.st_mode);
                boolean directory = OsConstants.S_ISDIR(st.st_mode);
                long modified = st.st_mtime * 1000L;
                long statusChange = st.st_ctime * 1000L;
                if (Build.VERSION.SDK_INT >= 27) { // api-guard: 27
                    modified += st.st_mtim.tv_nsec / 1_000_000L;
                    statusChange += st.st_ctim.tv_nsec / 1_000_000L;
                }
                return new Stat(true, file, directory, file ? st.st_size : 0L, modified, statusChange, now);
            } catch (ErrnoException | SecurityException ignored) {
                return new Stat(false, false, false, 0L, 0L, 0L, now);
            }
        }
        // android.jar reports API 0 in the desktop test runner.
        boolean exists = f.exists();
        boolean isFile = exists && f.isFile();
        boolean isDir = exists && !isFile && f.isDirectory();
        long len = isFile ? f.length() : 0L;
        long mtime = exists ? f.lastModified() : 0L;
        return new Stat(exists, isFile, isDir, len, mtime, 0L, now);
    }
}
