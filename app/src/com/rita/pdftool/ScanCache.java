package com.rita.pdftool;

import android.content.Context;
import android.os.Handler;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Consumer;

/**
 * 扫描结果落盘缓存。
 *
 * 之前扫描结果只活在 HomeView 的静态 List 里，进程一被回收就没了，
 * 每次重新进 App 都得从头扫一遍（最多 6 层 / 2000 个文件），
 * 界面就一直卡在「正在扫描本地 PDF…」。
 *
 * 现在把结果写进应用私有目录：冷启动先把上次的结果直接摆出来，
 * 再在后台静默核对有没有变化——正常情况用户感知不到扫描过程。
 *
 * 文件格式（UTF-8 文本，制表符分隔）：
 *   v1
 *   <扫描时间戳>
 *   <路径>\t<大小>\t<修改时间>
 *   ...
 */
public class ScanCache {

    /**
     * 格式版本：字段变了就 +1，老缓存自动作废重扫。
     *
     * <p>⚠️ **v1 → v2 是因为加了转义**：写端用 {@code escape()}、
     * 读端用 {@code unescape()}，但 VERSION 当时忘了跟着 +1 ——
     * 版本闸门失效，**旧格式的缓存会被新读端当成新格式解**：
     * 旧数据里路径含反斜杠的（比如名字里真有反斜杠 + 字母 t 的），
     * {@code unescape()} 会把 {@code \t} 还原成真正的 TAB，
     * 路径对不上 → {@code pdf.isFile()} 为假 → **静默丢文件**。
     * 版本一改，老缓存直接判废、走一次重扫，问题自愈。
     */
    // v5: the scan scope now includes deeper folders and mounted shared volumes.
    private static final int VERSION = 5;
    private static final String FILE_NAME = "scan_cache.txt";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 缓存新鲜期：这段时间内不再做后台核对（防止快速重进时反复扫） */
    public static final long FRESH_MS = 60 * 1000L;

    /** 一次读取的结果 */
    public static class Snapshot {
        /**
         * 文件列表。
         *
         * <p>⚠️ **对外一律只读**（1.12.6）：这份列表会被直接赋给
         * {@code HomeView.cache}（静态字段），然后同时被 UI 线程遍历、
         * 被「更多」页读取。以前它是可变的 ArrayList，谁手滑 add 一下
         * 都会在别的线程里变成 ConcurrentModificationException。
         */
        public final List<File> files;
        public final long scanTime;
        /**
         * 缓存里有没有**已知变动**（文件被改过/删了/元数据对不上）。
         *
         * <p>注意它**无法**发现「新增文件」——新增的文件压根不在缓存里，
         * 没有记录可供比对。所以调用方不能只靠这个标志决定要不要重扫，
         * 真正的失效判据仍是 {@link #FRESH_MS} + 需要时主动重扫。
         */
        public boolean stale = false;

        Snapshot(List<File> files, long scanTime) {
            // 拷贝 + 只读包装：既然对外宣称不可变，就别把调用方那份 ArrayList 直接挂上去
            this.files = java.util.Collections.unmodifiableList(new ArrayList<>(files));
            this.scanTime = scanTime;
        }
    }

    /** 各书架独立落盘；v3 的 PDF 缓存可能被旧版小说页覆盖，升级后统一重扫。 */
    private static String fileName(String kind) {
        if ("comic".equals(kind)) return "scan_cache_comic.txt";
        if ("novel".equals(kind)) return "scan_cache_novel.txt";
        return FILE_NAME;
    }

    private static File fileOf(Context c) { return fileOf(c, null); }

    private static File fileOf(Context c, String kind) {
        return new File(c.getFilesDir(), fileName(kind));
    }

    private static File tmpOf(Context c) { return tmpOf(c, null); }

    private static File tmpOf(Context c, String kind) {
        return new File(c.getFilesDir(), fileName(kind) + ".tmp");
    }

    /**
     * 读缓存。没有缓存 / 格式不对 / 解析失败都返回 null（调用方当首次运行处理）。
     * 顺手把磁盘上已经消失的文件剔掉——删掉的 PDF 不该还留在列表里。
     */
    public static Snapshot load(Context c) { return load(c, null); }

    /** @param kind null/"pdf" = 书架缓存；"comic" = 漫画页缓存；"novel" = 小说页缓存 */
    public static Snapshot load(Context c, String kind) {
        return load(c, kind, true);
    }

    /** Overview and search only need existing paths. Shelves still validate metadata and sort. */
    static Snapshot load(Context c, String kind, boolean validateMetadata) {
        File f = fileOf(c, kind);
        if (!f.exists() || f.length() == 0) return null;

        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), UTF8));

            String head = r.readLine();
            if (head == null || !head.startsWith("v")) return null;
            if (Integer.parseInt(head.substring(1).trim()) != VERSION) return null;

            String timeLine = r.readLine();
            if (timeLine == null) return null;
            long scanTime = Long.parseLong(timeLine.trim());

            List<File> out = new ArrayList<>();
            boolean changed = false;
            String line;
            while ((line = r.readLine()) != null) {
                if (!validateMetadata && Thread.currentThread().isInterrupted()) return null;
                if (line.isEmpty()) continue;
                // 大小与修改时间在最后两个字段，路径里的分隔符已被转义
                String[] parts = line.split("\t");
                if (parts.length < 3) continue;
                String path = unescape(parts[0]);
                if (path.isEmpty()) continue;
                File entry = new File(path);
                if (!matchesKind(entry, kind)) {
                    // 文件没了 → 这份缓存已经和真实目录对不上
                    changed = true;
                    continue;
                }
                if (!validateMetadata) {
                    out.add(entry);
                    continue;
                }
                // ⚠️ 比对 size / mtime（1.9.1 修）。
                //
                // 缓存里明明存了这两个字段，原来却**从不使用**，
                // 判据只有「文件还在不在」。于是文件被重新下载/替换后，
                // 列表上的体积与时间仍是旧的，而且没人知道缓存已经不可信。
                // 这里只做「标记」，不在这里重扫——重扫是调用方的事（要后台线程）。
                try {
                    long cachedSize = Long.parseLong(parts[1].trim());
                    long cachedMtime = Long.parseLong(parts[2].trim());
                    if (cachedSize != entry.length() || cachedMtime != entry.lastModified()) {
                        changed = true;
                    }
                } catch (NumberFormatException ignored) {
                    changed = true;
                }
                out.add(entry);
            }
            if (validateMetadata) Util.sortByFolderAndName(out);
            Snapshot snap = new Snapshot(out, scanTime);
            snap.stale = changed;
            return snap;
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) {
                try { r.close(); } catch (Throwable ignored) { }
            }
        }
    }

    /**
     * 路径转义。
     *
     * <p>文件名里允许出现制表符和换行符（Linux/Android 上只有 `/` 和 NUL 是禁止的），
     * 而缓存用制表符分隔字段、用换行分隔记录。不转义的话，名字带制表符的文件
     * 会被从制表符处截断成一个不存在的路径 → **读缓存时该文件静默消失**
     * （实测：重扫显示 6 个文件，冷启动后只剩 4 个）。名字带换行符的则会
     * 把一条记录劈成两行，两半都作废。
     *
     * <p>转义规则：先转义反斜杠本身，避免二次解码歧义。
     */
    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '\t': sb.append("\\t"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                default:   sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 >= s.length()) {
                sb.append(ch);
                continue;
            }
            char next = s.charAt(++i);
            switch (next) {
                case '\\': sb.append('\\'); break;
                case 't':  sb.append('\t'); break;
                case 'n':  sb.append('\n'); break;
                case 'r':  sb.append('\r'); break;
                default:   sb.append('\\').append(next);
            }
        }
        return sb.toString();
    }

    static boolean matchesKind(File entry, String kind) {
        // 漫画还允许扫描确认过的图片文件夹，不能按 isFile() 一刀切。
        if ("comic".equals(kind)) {
            return entry.isDirectory() || (entry.isFile() && Util.isComicContainerName(entry.getName()));
        }
        return entry.isFile() && ("novel".equals(kind)
                ? Util.isNovelName(entry.getName()) : Util.isPdfName(entry.getName()));
    }

    private static final java.util.concurrent.atomic.AtomicInteger REVISION = new java.util.concurrent.atomic.AtomicInteger();

    static int revision() { return REVISION.get(); }

    private static final AtomicIntegerArray ROOT_EPOCH = new AtomicIntegerArray(3);
    private static final AtomicIntegerArray FILE_CHECK = new AtomicIntegerArray(3);
    private static final Executor FILE_CHECKS = Executors.newSingleThreadExecutor();

    static List<File> retainExisting(List<File> files, String kind) {
        List<File> remaining = new ArrayList<>(files);
        if (!remaining.removeIf(file -> !matchesKind(file, kind))) return files;
        return Collections.unmodifiableList(remaining);
    }

    /** Recheck indexed entries on resume, independently of the full-scan freshness interval. */
    static void checkExistingFiles(int scope, List<File> snapshot, Handler ui, Consumer<List<File>> onChanged) {
        if (snapshot == null || snapshot.isEmpty()) return;
        int epoch = rootEpoch(scope);
        int check = FILE_CHECK.incrementAndGet(scope);
        String kind = kindForScope(scope);
        FILE_CHECKS.execute(() -> {
            if (check != FILE_CHECK.get(scope) || epoch != rootEpoch(scope)) return;
            List<File> remaining;
            try {
                remaining = retainExisting(snapshot, kind);
            } catch (SecurityException ignored) {
                return;
            }
            if (remaining != snapshot) ui.post(() -> {
                if (check == FILE_CHECK.get(scope) && epoch == rootEpoch(scope)) onChanged.accept(remaining);
            });
        });
    }

    static int rootEpoch(int scope) { return ROOT_EPOCH.get(scope); }

    static synchronized void invalidateRoot(Context c, int scope) {
        ROOT_EPOCH.incrementAndGet(scope);
        clear(c, kindForScope(scope));
    }

    private static String kindForScope(int scope) {
        return scope == Prefs.SCOPE_COMIC ? "comic" : scope == Prefs.SCOPE_NOVEL ? "novel" : null;
    }

    static synchronized void savePdfScan(Context c, int epoch, List<File> files) {
        if (epoch == rootEpoch(0)) save(c, files);
    }

    private static final java.util.concurrent.ExecutorService SAVE_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "scan-cache-io");
                t.setDaemon(true);
                return t;
            });

    /** 后台异步落盘，避免在 UI 线程同步 stat + 写缓存文件。 */
    public static void saveAsync(Context c, String kind, List<File> files) {
        if (c == null || files == null) return;
        final Context app = c.getApplicationContext();
        final List<File> snapshot = new ArrayList<>(files);
        SAVE_IO.execute(() -> save(app, kind, snapshot));
    }

    /** 写缓存：加锁 + 原子替换，避免并发写同一 tmp 或崩溃丢失旧缓存 */
    public static void save(Context c, List<File> files) { save(c, null, files); }

    public static synchronized void save(Context c, String kind, List<File> files) {
        if (files == null) return;
        File dst = fileOf(c, kind);
        File tmp = tmpOf(c, kind);
        try {
            writeTo(tmp, files);
            if (!Util.moveAtomically(tmp, dst)) {
                writeTo(dst, files);
                tmp.delete();
            }
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Throwable ignored) { }
        } finally {
            REVISION.incrementAndGet();
        }
    }

    /** 删缓存（「重新扫描」用），内存与磁盘一起清 */
    public static void clear(Context c) {
        if (c == null) return;
        try { fileOf(c).delete(); } catch (Throwable ignored) { }
        try { tmpOf(c).delete(); } catch (Throwable ignored) { }
        try { fileOf(c, "comic").delete(); } catch (Throwable ignored) { }
        try { tmpOf(c, "comic").delete(); } catch (Throwable ignored) { }
        try { fileOf(c, "novel").delete(); } catch (Throwable ignored) { }
        try { tmpOf(c, "novel").delete(); } catch (Throwable ignored) { }
        REVISION.incrementAndGet();
    }

    static void clear(Context c, String kind) {
        fileOf(c, kind).delete();
        tmpOf(c, kind).delete();
        REVISION.incrementAndGet();
    }

    private static void writeTo(File target, List<File> files) throws Exception {
        Writer w = new OutputStreamWriter(new FileOutputStream(target), UTF8);
        try {
            w.write("v" + VERSION + "\n");
            w.write(Long.toString(System.currentTimeMillis()));
            w.write("\n");
            for (File f : files) {
                w.write(escape(f.getAbsolutePath()));
                w.write('\t');
                w.write(Long.toString(f.length()));
                w.write('\t');
                w.write(Long.toString(f.lastModified()));
                w.write('\n');
            }
        } finally {
            w.close();
        }
    }
}
