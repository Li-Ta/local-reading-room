package com.rita.pdftool;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
/** 常用工具 */
public class Util {

    /**
     * 扫描范围：最多下钻几层目录、最多收多少个 PDF。
     *
     * <p>⚠️ 这两个值是**唯一事实源**（1.13.3 收敛）。以前它们散在两处：
     * {@code HomeView.startScan} 里写死 {@code scanPdf(6, 2000, cb)}，
     * 而「更多 → 扫描范围」那行的说明文字是硬编码字符串 {@code "最多 6 层 / 2000 个"}。
     * 谁想改范围都得记着改两处，忘一处界面就一直显示旧数字——
     * 跟 1.13.2 修的「版本号显示假号」是同一类病（注释说做了、实际没人做）。
     * 现在改这里一处即可，两处引用都跟着变。
     */
    // Keep a safety cap for pathological directory trees, not a six-folder browsing limit.
    public static final int SCAN_MAX_DEPTH = 64;
    // 1.15.2：2000 对「几千页素材」不够用，扫到一半就停。提到 2 万，
    // 代价是极端目录的扫描时间变长（后台线程 + 进度条，不阻塞界面）。
    public static final int SCAN_MAX_COUNT = 20000;

    /**
     * 日期格式化器。
     *
     * <p>⚠️ 用 {@link ThreadLocal} 而不是裸的 {@code public static final SimpleDateFormat}（1.13.3）。
     * {@code SimpleDateFormat} 内部持有一个可变的 {@code Calendar}，
     * {@code format()} 会改写它 —— 多线程同时调用会格式化成乱码，
     * 或抛 {@code ArrayIndexOutOfBoundsException} / {@code NumberFormatException}。
     * 之前它是裸的静态字段，只因为调用点全在主线程 UI 渲染上才没炸；
     * 但 {@link #time} 是个公共工具方法，谁在扫描线程里顺手调一次就中招，
     * 而且那种 bug 偶发、无堆栈线索，排查成本极高。
     *
     * <p>对比 {@code Debug.FMT}：它同样静态，但 {@code Debug.log} 整体 synchronized，
     * 反而没这个问题。这里每个线程各持一份实例，既安全又不用锁。
     */
    private static final ThreadLocal<SimpleDateFormat> DATE_FMT =
            new ThreadLocal<SimpleDateFormat>() {
                @Override protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
                }
            };

    /** 人类可读大小 */
    public static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double k = bytes / 1024.0;
        if (k < 1024) return String.format(Locale.US, "%.1f KB", k);
        double m = k / 1024.0;
        if (m < 1024) return String.format(Locale.US, "%.1f MB", m);
        return String.format(Locale.US, "%.2f GB", m / 1024.0);
    }

    public static String time(long ms) {
        if (ms <= 0) return "";
        return DATE_FMT.get().format(new Date(ms));
    }

    /** 「最多 6 层 / 2000 个」这类界面说明文字，直接由常量拼出来，避免两处各写一遍 */
    public static String scanScopeLabel() {
        return "最多 " + SCAN_MAX_DEPTH + " 层 / " + SCAN_MAX_COUNT + " 个";
    }

    /**
     * 是否拥有「所有文件访问」权限。
     *
     * <p>⚠️ Android 11 (R) 起改用 MANAGE_EXTERNAL_STORAGE；之前是普通的
     * 运行时 READ_EXTERNAL_STORAGE。原来这里对 {@code SDK < R} **直接 return true**，
     * 而全工程没有任何 {@code requestPermissions} 调用——于是在 API 24~29 的机器上
     * App 会认为自己有权限、扫描静默返回空，界面显示「没有找到 PDF 文件」，
     * 而那个「去授权」的引导页永远不可达。用户除了重装没有别的办法。
     *
     * <p>现在按版本分流，< R 时真的去查运行时权限。
     */
    public static boolean hasAllFiles(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        // API 24~29：读外部存储是危险权限，必须动态申请
        return c.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 请求「能扫描本机 PDF」的权限，按系统版本走两条完全不同的路。
     *
     * <p>🔴 这是 1.9.6 修的一个真 bug（1.9.5 之前的版本都有）：
     * 原来这里整个函数体被 {@code SDK >= R} 包住，**API 24~29 调用是空操作**。
     * 而「去授权」按钮绑的就是这个方法 —— 于是那些机器上按钮点了没反应，
     * 用户只能停在「需要所有文件访问权限」那一屏，除了卸载重装没有出路。
     * 讽刺的是 1.9.5 刚补了 32 位支持，正好把这类老机器纳入了分发范围
     * （该 32 位支持已于 1.11.0 移除，现在只发 arm64-v8a）。
     *
     * <p>现在分两条路：
     * <ul>
     *   <li>API 30+：跳系统「所有文件访问」设置页（MANAGE_EXTERNAL_STORAGE）</li>
     *   <li>API 24~29：弹标准的运行时权限对话框（READ_EXTERNAL_STORAGE）</li>
     * </ul>
     *
     * @return true 表示已经发起了某种授权流程；false 表示当前无法自动发起
     *         （调用方应提示用户去系统设置里手动开）
     */
    public static boolean requestScanPermission(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (jumpAllFilesSettings(c)) return true;
            // 部分定制系统没有这个 Intent，退到「应用详情页」让用户自己找
            return jumpAppDetails(c);
        }
        // API 24~29：走运行时权限弹窗，必须是 Activity（Context 带 startActivityForResult 能力）
        if (c instanceof Activity) {
            Activity a = (Activity) c;
            String perm = android.Manifest.permission.READ_EXTERNAL_STORAGE;
            try {
                // 🔴 「永久拒绝」是个隐藏陷阱（1.9.6 一并修）：
                //
                // 用户在权限框上勾了「不再询问」（或拒绝两次）之后，
                // requestPermissions() 会**立刻回调 DENIED、不弹任何框**。
                // 于是「去授权」按钮看起来又变成死按钮了 —— 跟上面那个 bug
                // 表现一模一样，用户只会觉得「这 App 坏了」。
                //
                // shouldShowRequestPermissionRationale 的语义正好能区分：
                //   true  = 之前拒过、但系统仍允许再次询问 → 直接弹框
                //   false = 已永久拒绝（或从未申请过）→ 必须去设置页手动开
                // 注意：从未申请过时它也是 false，那种情况弹框是对的，
                // 但冷启动时 MainActivity 已经主动申请过一次，走到这里基本
                // 都是「拒过了」，所以 false 一律按永久拒绝处理、跳设置页最稳。
                if (a.checkSelfPermission(perm)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    return true;   // 已经有权限了，不用再要
                }
                boolean canAsk = a.shouldShowRequestPermissionRationale(perm);
                if (canAsk) {
                    a.requestPermissions(new String[]{perm}, MainActivity.REQ_STORAGE_PERM);
                    return true;
                }
                // 永久拒绝 → 系统不会再弹框，只能跳设置页
                return jumpAppDetails(c);
            } catch (Throwable ignored) { }
        }
        return jumpAppDetails(c);
    }

    /** 跳「所有文件访问」设置页（API 30+） */
    private static boolean jumpAllFilesSettings(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            c.startActivity(i);
            return true;
        } catch (Exception ignored) { }
        try {
            c.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            return true;
        } catch (Exception ignored) { }
        return false;
    }

    /** 跳本应用的系统设置详情页（所有版本都有，作为兜底） */
    private static boolean jumpAppDetails(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            c.startActivity(i);
            return true;
        } catch (Exception ignored) { }
        return false;
    }

    /** 该版本是否需要走「特殊应用权限页」而不是系统运行时权限弹窗 */
    public static boolean needsAllFilesSettingsPage() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    /** 静默删一个文件（不存在/删不掉都不报错），给清理临时副本用 */
    public static void deleteQuietly(String path) {
        if (path == null) return;
        deleteQuietly(new File(path));
    }

    /** {@link #deleteQuietly(String)} 的 File 重载（1.10.1，避免到处 new File） */
    public static void deleteQuietly(File f) {
        if (f == null) return;
        try {
            if (f.isFile()) f.delete();
        } catch (Throwable ignored) { }
    }

    /**
     * 清理历史遗留的临时副本 {@code doc_*.pdf}。
     *
     * <p>1.9.1 之前 {@link #copyToCache} 拷出来的文件没有任何删除路径，
     * 用户每从文件管理器点开一次 PDF 就留下完整的一份副本。现在退出时
     * 会删当次的那一个，但**老用户机器上已经堆了一批**——启动时顺手扫一遍。
     *
     * <p>两代命名都要认：
     * <ul>
     *   <li>旧版 {@code doc_<13位毫秒>.pdf}（每打开一次一个新的，必须清）</li>
     *   <li>新版 {@code doc_<16位hex>.pdf}（按 Uri 稳定，正常退出会自己删，
     *       这里只兜底清「进程被杀没来得及删」的残留）</li>
     * </ul>
     * 判据一律用 **lastModified 超过 10 分钟**，避免误删另一个
     * PdfActivity 正在用的那份。只删我们自己命名的文件，不碰任何别的。
     *
     * <p>放后台线程调用，别在主线程做目录遍历。
     */
    public static void purgeStaleCacheCopies(Context c) {
        try {
            File dir = c.getCacheDir();
            if (dir == null) return;
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long now = System.currentTimeMillis();
            for (File f : fs) {
                String n = f.getName();
                // 1.24.0：小说副本也走同一套命名（doc_<hex>.txt / .epub），
                // 这里必须一起兜底，否则从文件管理器打开过的每本小说都会
                // 在缓存里留一份永久副本。判据完全复用 PDF 那套。
                if (!isCacheCopyName(n)) continue;
                // 很可能是另一个阅读页正在用，跳过
                if (now - f.lastModified() < 10 * 60 * 1000L) continue;
                try { f.delete(); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    private static boolean isAllDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    private static boolean isAllHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f')
                    || (ch >= 'A' && ch <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    /**
     * 这个文件名是不是「我们自己 copyToCache 生成的临时副本」。
     *
     * <p>命名规则见 {@link #copyToCache}：{@code doc_<16位hex>.pdf}，
     * 1.24.0 起小说页也会产出 {@code .txt} / {@code .epub} 的同名副本。
     * 用于三处：
     * <ul>
     *   <li>{@link #siblingPdf} 里跳过它们（否则会把副本误当「下一卷」）</li>
     *   <li>{@code PdfActivity.isOurCacheCopy} / {@code NovelActivity} 判定某个 path
     *       要不要在退出时删掉</li>
     *   <li>{@link #purgeStaleCacheCopies} 冷启动兜底清理</li>
     * </ul>
     */
    public static boolean isCacheCopyName(String name) {
        if (name == null) return false;
        if (!name.startsWith("doc_")) return false;
        // 1.24.0：后缀从「只有 .pdf」放开到三种——小说页也要从文件管理器
        // 打开 .txt / .epub，它们同样走 copyToCache，命名规则必须一致，
        // 否则这两类副本既没人删（退出时判不出来）、也不会被冷启动清掉。
        String ext;
        if (name.endsWith(".pdf")) ext = ".pdf";
        else if (name.endsWith(".txt")) ext = ".txt";
        else if (name.endsWith(".epub")) ext = ".epub";
        else if (name.endsWith(".cbz")) ext = ".cbz";
        else return false;
        String mid = name.substring(4, name.length() - ext.length());
        if (mid.length() != 16) return false;
        for (int i = 0; i < mid.length(); i++) {
            char ch = mid.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9')
                    || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    /** 跨设备导入时，原手机可能使用了另一个 Android 用户编号。 */
    static boolean isPrivateCopy(File file, File cacheDir) {
        File parent = file.getParentFile();
        if (parent == null || !isCacheCopyName(file.getName())) return false;
        if (parent.equals(cacheDir)) return true;
        String dir = parent.getPath().replace(File.separatorChar, '/');
        return dir.matches("/data/(data|user/[0-9]+)/com\\.rita\\.pdftool/cache");
    }

    /** 扫描进度回调：已扫到多少文件、多少个目录、当前在哪个目录 */
    public interface ScanProgress {
        void onProgress(int files, int dirs, String currentDir);
        /** 是否要中断（用户退出页面等） */
        boolean cancelled();
        default void onImageFolder(File folder, int images) { }
        default boolean skipDirectory(File folder) { return false; }
    }

    /**
     * 书库收录的文件类型（1.15.0）：PDF + 漫画容器。
     *
     * <p>扫描、读完接续、文件夹列表共用这一处 —— 原来三处各写一遍
     * {@code endsWith(".pdf")}，加一种格式要改三个地方，漏一个就会出现
     * 「扫描能看到、接续接不上」的怪状态。
     *
     * <p>⚠️ 这里**不引用 ComicSource**：{@code tools/} 下的 PC 侧测试只编
     * Util.java，多一个依赖就得多带一串类（1.15.0 实测把 glass_test 编红）。
     */
    public static boolean isSupportedName(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        return s.endsWith(".pdf") || isComicContainerName(s);
    }

    /** 只认 PDF。书架扫描用这一条，漫画不再混进 PDF 列表（1.16.0）。 */
    public static boolean isPdfName(String name) {
        return name != null && name.toLowerCase(Locale.US).endsWith(".pdf");
    }

    /** 漫画容器扩展名（zip 族 / 7z / rar）。 */
    public static boolean isComicContainerName(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        return s.endsWith(".cbz") || s.endsWith(".zip") || s.endsWith(".7z")
                || s.endsWith(".cb7") || s.endsWith(".rar") || s.endsWith(".cbr");
    }

    /**
     * 小说扩展名。
     *
     * <p>⚠️ 判定逻辑在 {@link NovelSource#isNovelName}，这里只是转发。
     * 为什么不写成两份：小说数据层要与 {@code ComicSource} 一样做到零 Android 依赖
     * （才能在 PC 上直接测），所以「什么算小说」这条规则必须由它持有，
     * {@code Util}（引了 {@code android.*}）反过来调它。两份各自维护必然漂移。
     */
    public static boolean isNovelName(String name) {
        return NovelSource.isNovelName(name);
    }

    /** 扫描常见目录下的 PDF（深度受限，避免卡顿）
     *  排序规则：先按文件夹路径（字母序），同文件夹内按文件名自然序（数字按数值比较） */
    public static List<File> scanPdf(int maxDepth, int maxCount) {
        return scanPdf(maxDepth, maxCount, null);
    }

    /**
     * 带进度回调的扫描。
     *
     * <p>213 个文件、6 层目录，之前界面只有一个「正在扫描…」，用户不知道是卡住了
     * 还是在干活。回调让界面能显示「已找到 N 个 · 正在看 xxx 目录」。
     *
     * <p>回调频率做了节流：每 40 个文件或每进一个新目录才报一次，
     * 避免在 IO 密集的循环里频繁跨线程 post。
     *
     * <p>⚠️ 返回的列表**可能是「扫到一半」的半截结果**——当 {@code cb.cancelled()}
     * 返回 true（视图被分离）时 {@code walk} 会立刻返回。调用方**必须**用
     * {@link #wasCancelled} 判断，被取消的结果既不能落盘也不能当完整列表用，
     * 否则用户会看到一份缺文件的列表（详见 {@code HomeView.startScan} 的注释）。
     */
    public static List<File> scanPdf(int maxDepth, int maxCount, ScanProgress cb) {
        return scanShelf(Prefs.SCOPE_PDF, maxDepth, maxCount, cb);
    }

    public static List<File> scanComic(int maxDepth, int maxCount, ScanProgress cb) {
        return scanShelf(Prefs.SCOPE_COMIC, maxDepth, maxCount, cb);
    }

    public static List<File> scanNovel(int maxDepth, int maxCount, ScanProgress cb) {
        return scanShelf(Prefs.SCOPE_NOVEL, maxDepth, maxCount, cb);
    }

    private static List<File> scanShelf(int scope, int maxDepth, int maxCount, ScanProgress cb) {
        String path = Prefs.scanRoot(scope);
        boolean custom = !path.isEmpty();
        List<File> roots = custom ? java.util.Collections.singletonList(new File(canonicalPath(path)))
                : sharedStorageRoots(Prefs.appContext());
        List<File> out = new ArrayList<>();
        int[] counters = new int[]{0, 0};
        for (File root : roots) {
            if (!Prefs.isExcluded(root.getAbsolutePath(), scope))
                walkMode(root, 0, maxDepth, maxCount, out, cb, counters, scope, custom, null);
        }
        if (!wasCancelled(cb)) Prefs.recoverLibraryPaths(out);
        sortByFolderAndName(out);
        return java.util.Collections.unmodifiableList(out);
    }

    // The default scope is shared storage only. StorageVolume.getDirectory is API 30+.
    // https://developer.android.com/reference/android/os/storage/StorageVolume#getDirectory()
    static List<File> sharedStorageRoots(Context context) {
        java.util.LinkedHashSet<File> roots = new java.util.LinkedHashSet<>();
        File primary = Environment.getExternalStorageDirectory();
        roots.add(new File(canonicalPath(primary.getAbsolutePath())));
        if (context != null && Build.VERSION.SDK_INT >= 30) { // api-guard: 30
            android.os.storage.StorageManager manager = context.getSystemService(android.os.storage.StorageManager.class);
            if (manager != null) for (android.os.storage.StorageVolume volume : manager.getStorageVolumes()) {
                String state = volume.getState();
                if (!Environment.MEDIA_MOUNTED.equals(state) && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state)) continue;
                File directory = volume.getDirectory();
                if (directory != null) roots.add(new File(canonicalPath(directory.getAbsolutePath())));
            }
        }
        return new ArrayList<>(roots);
    }

    /** 在后台处理用户已逐项确认的普通书籍文件；拒绝目录和其他格式。 */
    static java.util.Set<String> deleteSelectedBooks(List<String> paths, int scope) {
        java.util.Set<String> removed = new java.util.LinkedHashSet<>();
        for (String path : paths) {
            File file = new File(path);
            if (!(scope == Prefs.SCOPE_PDF ? isPdfName(file.getName())
                    : scope == Prefs.SCOPE_NOVEL && isNovelName(file.getName()))) continue;
            try {
                if (file.isFile() && file.delete()) removed.add(path);
            } catch (SecurityException ignored) { /* 只记录成功的删除 */ }
        }
        return removed;
    }

    /** Video uses the same filesystem walker as books, with its own extension filter. */
    static List<File> scanFiles(List<File> roots, java.util.function.Predicate<String> matches, ScanProgress cb) {
        List<File> result = new ArrayList<>();
        int[] counters = new int[]{0, 0};
        for (File root : roots) walkMode(root, 0, SCAN_MAX_DEPTH, SCAN_MAX_COUNT, result,
                cb, counters, SCAN_MODE_PDF, false, matches);
        return result;
    }

    static String scanEmptyHint(int scope, String defaultHint) {
        String path = Prefs.scanRoot(scope);
        if (path.isEmpty()) return defaultHint;
        File root = new File(path);
        String why = !root.isDirectory() || !root.canRead() ? "所选目录不可用" : "当前只扫描所选目录";
        return why + "：\n" + path + "\n可在「更多 → 书架」重新选择或恢复默认。";
    }

    /** walk 的三态模式：PDF / 漫画 / 小说 */
    static final int SCAN_MODE_PDF = 0;
    static final int SCAN_MODE_COMIC = 1;
    static final int SCAN_MODE_NOVEL = 2;

    /**
     * 判断一组扫描结果是不是「被中断的半截结果」。
     *
     * <p>判据：调用方传进来的中断条件现在为真，或结果数没到上限却提前停了——
     * 最简单可靠的判据是**再问一次 cancelled()**。之所以独立成方法，
     * 是为了让调用点一眼看出「这里在处理半截结果」，而不是散落各处的隐式约定。
     */
    public static boolean wasCancelled(ScanProgress cb) {
        return cb != null && cb.cancelled();
    }

    /** 按「文件夹 → 文件名自然序」排序 */
    public static void sortByFolderAndName(List<File> list) {
        list.sort((a, b) -> {
            String pa = dirOf(a), pb = dirOf(b);
            int c = pa.compareToIgnoreCase(pb);
            if (c != 0) return c;
            return naturalCompare(a.getName(), b.getName());
        });
    }

    /**
     * 按用户选的方式排序（作用于「全部」页里的文件列表）。
     * 用 {@link Prefs} 里的排序常量。
     */
    public static void sortFiles(List<File> list, int mode) {
        if (list == null || list.size() < 2) return;
        switch (mode) {
            case Prefs.SORT_TIME: {
                // 预计算 mtime，避免 O(N log N) 次 stat() 且保证 TimSort 传递性
                java.util.IdentityHashMap<File, Long> keys = new java.util.IdentityHashMap<>(list.size() * 2);
                for (File f : list) keys.put(f, f.lastModified());
                list.sort((a, b) -> {
                    int c = Long.compare(keys.get(b), keys.get(a));
                    return c != 0 ? c : naturalCompare(a.getName(), b.getName());
                });
                break;
            }
            case Prefs.SORT_SIZE: {
                java.util.IdentityHashMap<File, Long> keys = new java.util.IdentityHashMap<>(list.size() * 2);
                for (File f : list) keys.put(f, f.length());
                list.sort((a, b) -> {
                    int c = Long.compare(keys.get(b), keys.get(a));
                    return c != 0 ? c : naturalCompare(a.getName(), b.getName());
                });
                break;
            }
            case Prefs.SORT_READ: {
                java.util.IdentityHashMap<File, Long> keys = new java.util.IdentityHashMap<>(list.size() * 2);
                for (File f : list) keys.put(f, Prefs.lastOpen(f.getAbsolutePath()));
                list.sort((a, b) -> {
                    long ta = keys.get(a);
                    long tb = keys.get(b);
                    if (ta == tb) return naturalCompare(a.getName(), b.getName());
                    if (ta == 0) return 1;          // 没读过的排最后
                    if (tb == 0) return -1;
                    return Long.compare(tb, ta);    // 最近读的在前
                });
                break;
            }
            case Prefs.SORT_NAME:
            default:
                list.sort((a, b) -> naturalCompare(a.getName(), b.getName()));
                break;
        }
    }

    /**
     * 按漫画书库排序方式排列文件/图片文件夹（0 名称 / 1 大小 / 2 时间）。
     * 与 {@link ComicView} 和同目录接卷共用，避免同大小/同时间时顺序漂移。
     */
    static void sortComics(List<File> list, int mode) {
        if (list == null || list.size() < 2) return;
        if (mode == 1) {
            java.util.IdentityHashMap<File, Long> keys = new java.util.IdentityHashMap<>(list.size() * 2);
            for (File f : list) keys.put(f, f.isDirectory() ? ImageFolder.sortBytes(f) : f.length());
            list.sort((a, b) -> {
                int c = Long.compare(keys.get(b), keys.get(a));
                return c != 0 ? c : naturalCompare(a.getName(), b.getName());
            });
        } else if (mode == 2) {
            java.util.IdentityHashMap<File, Long> keys = new java.util.IdentityHashMap<>(list.size() * 2);
            for (File f : list) keys.put(f, f.lastModified());
            list.sort((a, b) -> {
                int c = Long.compare(keys.get(b), keys.get(a));
                return c != 0 ? c : naturalCompare(a.getName(), b.getName());
            });
        } else {
            list.sort((a, b) -> naturalCompare(a.getName(), b.getName()));
        }
    }

    static void sortNovels(List<File> list, int mode) {
        if (list == null || list.size() < 2) return;
        if (mode == Prefs.NOVEL_SORT_TIME) {
            java.util.IdentityHashMap<File, Long> keys = new java.util.IdentityHashMap<>(list.size() * 2);
            for (File f : list) keys.put(f, f.lastModified());
            list.sort((a, b) -> {
                int c = Long.compare(keys.get(b), keys.get(a));
                return c != 0 ? c : naturalCompare(a.getName(), b.getName());
            });
        } else if (mode == Prefs.NOVEL_SORT_FORMAT) {
            list.sort((a, b) -> {
                String na = a.getName();
                String nb = b.getName();
                int c = fileExtension(na).compareToIgnoreCase(fileExtension(nb));
                return c != 0 ? c : naturalCompare(na, nb);
            });
        } else {
            list.sort((a, b) -> naturalCompare(a.getName(), b.getName()));
        }
    }

    private static String fileExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    static void sortScopedBooks(List<File> books, int scope, int sortMode) {
        if (books == null || books.size() < 2) return;
        if (scope == Prefs.SCOPE_COMIC) {
            sortComics(books, sortMode);
        } else if (scope == Prefs.SCOPE_NOVEL) {
            sortNovels(books, sortMode);
        } else {
            sortFiles(books, sortMode);
        }
    }

    static int sortModeForScope(int scope) {
        if (scope == Prefs.SCOPE_COMIC) return Prefs.getComicSort();
        if (scope == Prefs.SCOPE_NOVEL) return Prefs.getNovelSort();
        return Prefs.getSortMode();
    }

    private static String dirOf(File f) {
        String p = f.getParent();
        return p == null ? "" : p;
    }

    /**
     * 找同目录下、自然序紧挨着的下一个 / 上一个 PDF（1.9.7「读完自动接下一卷」用）。
     *
     * <p>为什么按「同目录 + 自然序」而不是「同系列」：
     * 用户书架里既有 `弱点 1-5話 / 6-11話 / …` 这种分卷连载，也有
     * `第1章.pdf / 第2章.pdf` 这种普通分章，还有不成系列的散文件。
     * 自然序能同时覆盖这三种 —— 而「同系列」要靠文件名前缀猜，
     * 猜错会把无关文件串起来（`PdfGrouping` 默认关折叠就是这个原因）。
     * 用目录内全量自然序，行为可预测，也不会把别的东西串进来。
     *
     * <p>只在**当前目录**里找，不跨目录。跨目录会让「读完一本自动跳到
     * 另一个文件夹的第一本」变得莫名其妙——那到底是接续还是乱跳，说不清。
     *
     * @param path     当前文件路径
     * @param forward  true = 找下一本，false = 找上一本
     * @return 相邻的 PDF；没有（已是首/末本，或目录读不出来）返回 null
     */
    public static File siblingPdf(String path, boolean forward) {
        return siblingBook(path, forward, Prefs.SCOPE_PDF, Prefs.SORT_NAME, f -> true);
    }

    public static File siblingComic(String path, boolean forward) {
        return siblingBook(path, forward, Prefs.SCOPE_COMIC, 0, f -> true);
    }

    static File siblingBook(String path, boolean forward, int scope) {
        return siblingBook(path, forward, scope, sortModeForScope(scope),
                file -> !Prefs.isExcluded(file.getAbsolutePath(), scope));
    }

    static File siblingBook(String path, boolean forward, int scope, java.util.function.Predicate<File> visible) {
        return siblingBook(path, forward, scope, 0, visible);
    }

    static List<File> listSiblingBooks(String path, int scope, int sortMode,
                                       java.util.function.Predicate<File> visible) {
        List<File> books = new ArrayList<>();
        if (path == null) return books;
        try {
            File cur = new File(path);
            File dir = cur.getParentFile();
            if (dir == null) return books;

            // 临时副本目录中的其他文件和当前书没有关联。外部同名书籍仍可接卷。
            if (Prefs.isTransientPath(cur.getAbsolutePath())) return books;

            File[] kids = dir.listFiles();
            if (kids == null || kids.length == 0) return books;

            for (File f : kids) {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (Prefs.isTransientPath(f.getAbsolutePath())) continue;
                boolean valid = scope == Prefs.SCOPE_COMIC
                        ? (f.isFile() && isComicContainerName(n)) || ImageFolder.isComicFolder(f)
                        : f.isFile() && (scope == Prefs.SCOPE_NOVEL ? isNovelName(n) : isPdfName(n));
                if (valid && visible.test(f)) books.add(f);
            }
            sortScopedBooks(books, scope, sortMode);
            return books;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    static File siblingBook(String path, boolean forward, int scope, int sortMode,
                            java.util.function.Predicate<File> visible) {
        if (path == null) return null;
        try {
            File cur = new File(path);
            List<File> books = listSiblingBooks(path, scope, sortMode, visible);
            if (books.size() < 2) return null;

            // 定位当前文件。⚠️ 用绝对路径比对，不能只比文件名：
            // 同名文件在不同目录、或大小写不一致的存储上会认错。
            String curAbs = cur.getAbsolutePath();
            int idx = -1;
            for (int i = 0; i < books.size(); i++) {
                if (books.get(i).getAbsolutePath().equals(curAbs)) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) return null;          // 当前文件不在这个列表里（被删了/路径不规范）

            int target = idx + (forward ? 1 : -1);
            if (target < 0 || target >= books.size()) return null;
            return books.get(target);
        } catch (Throwable t) {
            return null;                        // 权限、IO 异常都不该让阅读器崩
        }
    }

    /** 按进入阅读时拍下的顺序快照找上一卷/下一卷（用于按最近阅读排序时避免打开新书改变顺序导致循环）。 */
    static File siblingFromSnapshot(List<String> snapshot, String path, boolean forward,
                                    java.util.function.Predicate<File> visible) {
        if (snapshot == null || snapshot.size() < 2 || path == null) return null;
        String curAbs = new File(path).getAbsolutePath();
        int idx = -1;
        for (int i = 0; i < snapshot.size(); i++) {
            if (curAbs.equals(snapshot.get(i))) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return null;
        int step = forward ? 1 : -1;
        for (int i = idx + step; i >= 0 && i < snapshot.size(); i += step) {
            File candidate = new File(snapshot.get(i));
            if (candidate.isFile() && visible.test(candidate)) return candidate;
        }
        return null;
    }

    /**
     * 自然序比较：把字符串切成「数字段」和「文字段」交替比较。
     * 效果： 第2话 &lt; 第10话   ，  6-11話 &lt; 78-82話
     *
     * <h3>⚠️ 必须满足传递性，否则 Collections.sort 会抛异常崩溃</h3>
     *
     * 踩过的坑：这里原来用 {@code Character.isDigit()} 判数字、最后按
     * <b>字符码值相减</b>比较，结果**全角数字**（`９` U+FF19）也被算成数字，
     * 但它的码值是 65305，跟 ASCII 的 `1`（49）相减得到 -65206 这种离谱值：
     *
     * <pre>
     *   cmp(12話.pdf, Cover.pdf) = -50
     *   cmp(Cover.pdf, ９話.pdf) = -65206
     *   cmp(９話.pdf, 12話.pdf)  = -1
     *   ⇒ 12話 &lt; Cover &lt; ９話 &lt; 12話     【三点循环，传递性被破坏】
     * </pre>
     *
     * 实测 200 元素 × 50 轮排序会抛 17 次
     * {@code IllegalArgumentException: Comparison method violates its general contract!}
     * —— 用户文件名里就有全角数字（`９話`），同目录一旦出现 `12話` + `９話`
     * 就可能**打开列表即崩**。
     *
     * <h3>修法（三条一起，缺一不可）</h3>
     * <ol>
     *   <li>数字判定改用 {@link #isAsciiDigit(char)}，**只认 0-9**。
     *       全角数字、阿拉伯-印度数字等一律当普通文字处理——
     *       它们本来就不是同一个数字系统，混着比没有意义。</li>
     *   <li>数字段比较用<b>数值</b>而不是码值差：先比位数、再逐位比
     *       （现在只可能是 ASCII 数字，逐位相减也就安全了）。</li>
     *   <li>兜底：任何分支都必须返回严格一致的结果，末尾用
     *       {@code Integer.compare} 避免减法溢出。</li>
     * </ol>
     */
    public static int naturalCompare(String s1, String s2) {
        if (s1 == null) s1 = "";
        if (s2 == null) s2 = "";
        int i = 0, j = 0;
        int n1 = s1.length(), n2 = s2.length();
        while (i < n1 && j < n2) {
            char c1 = s1.charAt(i), c2 = s2.charAt(j);
            if (isAsciiDigit(c1) && isAsciiDigit(c2)) {
                // 数字段：跳过前导 0
                int si = i, sj = j;
                while (i < n1 && s1.charAt(i) == '0') i++;
                while (j < n2 && s2.charAt(j) == '0') j++;
                int ei = i, ej = j;
                while (ei < n1 && isAsciiDigit(s1.charAt(ei))) ei++;
                while (ej < n2 && isAsciiDigit(s2.charAt(ej))) ej++;
                int len1 = ei - i, len2 = ej - j;
                // 位数少的更小（前面已跳前导零，位数多 = 数值大）
                if (len1 != len2) return len1 < len2 ? -1 : 1;
                // 位数相同：逐位比。只可能是 '0'..'9'，相减无误
                for (int k = 0; k < len1; k++) {
                    int d = s1.charAt(i + k) - s2.charAt(j + k);
                    if (d != 0) return d < 0 ? -1 : 1;
                }
                // 数值相等：前导 0 少的优先
                int z1 = i - si, z2 = j - sj;
                if (z1 != z2) return z1 < z2 ? -1 : 1;
                i = ei;
                j = ej;
                continue;
            }
            // 文字段：不区分大小写
            char l1 = Character.toLowerCase(c1), l2 = Character.toLowerCase(c2);
            if (l1 != l2) return l1 < l2 ? -1 : 1;
            i++;
            j++;
        }
        // 兜底：长度差也要归一化成 -1/0/1，避免不同长度差造成的不一致
        int left1 = n1 - i, left2 = n2 - j;
        return Integer.compare(left1, left2);
    }

    /**
     * 只认 ASCII 的 0-9。
     *
     * <p>为什么不用 {@link Character#isDigit}：那个方法对**全角数字**
     * （`０-９` U+FF10-FF19）、阿拉伯-印度数字（`٠-٩`）、天城文数字等都返回 true，
     * 但它们的码值与 ASCII 数字相差极大。混在同一个比较器里算，
     * 会破坏传递性 → `Collections.sort` 抛 IllegalArgumentException → 崩溃。
     * 详见 {@link #naturalCompare} 的注释。
     */
    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * 把视觉副标题改写成「能念出来的一句话」（1.24.18）。
     *
     * <p>为什么需要：三个书架的列表行副标题是为**眼睛**排的，用 `·` 分隔、
     * 用 `✓` 表示已读。TalkBack 会把 `·` 念成「点」、`✓` 念成「对勾」，
     * 拼出来像天书。这里做三件事：
     * <ul>
     *   <li>`✓` 直接去掉（已读这件事在句子里另外说出来更清楚）</li>
     *   <li>`·` / `｜` / `|` 换成中文逗号，让朗读有停顿</li>
     *   <li>抹掉逗号周边的空格与重复逗号 —— 否则读起来是
     *       「63.8 KB 空格 逗号 空格 2026-11-20」，停顿位置全乱</li>
     * </ul>
     *
     * <p>三个书架原本各写一份同样的替换逻辑（HomeView / ComicView / NovelView），
     * 收进这里的原因是：这三处口径必须一致，各写一份早晚会分叉。
     *
     * @param cs 屏幕上那段副标题（直接传 TextView 的文本，别再复制一套取数逻辑）
     * @return 可朗读的字符串；入参为 null 时返回空串（不是 null，调用方少判一次）
     */
    private static final java.util.regex.Pattern RE_COMMA_SPACE = java.util.regex.Pattern.compile("\\s*，\\s*");
    private static final java.util.regex.Pattern RE_MULTI_COMMA = java.util.regex.Pattern.compile("，+");
    private static final java.util.regex.Pattern RE_MULTI_SPACE = java.util.regex.Pattern.compile("\\s+");

    public static String speakable(CharSequence cs) {
        if (cs == null) return "";
        String s = cs.toString()
                .replace('✓', ' ')
                .replace('·', '，')
                .replace('｜', '，')
                .replace('|', '，');
        s = RE_COMMA_SPACE.matcher(s).replaceAll("，");   // 逗号两侧不留空格
        s = RE_MULTI_COMMA.matcher(s).replaceAll("，");   // 连着的逗号并成一个
        s = RE_MULTI_SPACE.matcher(s).replaceAll(" ");    // 其它空白并成一个空格
        s = s.trim();
        while (s.startsWith("，")) s = s.substring(1).trim();
        while (s.endsWith("，")) s = s.substring(0, s.length() - 1).trim();
        return s;
    }

    /**
     * 一行书架的整行无障碍描述（1.24.18）。
     *
     * <p>三个书架共用一个口径：书名 + 副标题 + 多选态。之所以放在这里而不是
     * 各 View 里，一是三处必须一致（各写一份早晚分叉），二是这段是**纯字符串**
     * 逻辑，放这里就能在 PC 上直接测 —— {@code HomeView} 本身挂着整套 Android UI，
     * 编不进 PC 测试。
     *
     * @param name     书名（调用方给，通常是 {@link #displayName(String)}）
     * @param sub      屏幕上渲染好的副标题文本
     * @param checked  当前是否被勾选（只在多选态有意义）
     * @param selecting 是否处于多选态
     */
    public static String rowDesc(String name, CharSequence sub, boolean checked,
                                 boolean selecting) {
        StringBuilder sb = new StringBuilder(name == null ? "" : name);
        String spoken = speakable(sub);
        if (spoken.length() > 0) sb.append('，').append(spoken);
        if (selecting) sb.append(checked ? "，已选中" : "，未选中");
        return sb.toString();
    }

    /** Shared scanner; a custom matcher bypasses the three reading-shelf exclusion lists. */
    private static void walkMode(File dir, int depth, int maxDepth, int maxCount, List<File> out,
                                 ScanProgress cb, int[] counters, int mode, boolean allowRootComic,
                                 java.util.function.Predicate<String> matches) {
        if (dir == null || depth > maxDepth || out.size() >= maxCount) return;
        if (cb != null && (cb.cancelled() || cb.skipDirectory(dir))) return;
        // 用户排除的目录整棵跳过（网盘缓存、下载临时目录等）
        // 1.21.8：PDF 与漫画各有一份名单；1.23.0 起小说也有自己的一份
        final int scope = (mode == SCAN_MODE_COMIC) ? Prefs.SCOPE_COMIC
                : (mode == SCAN_MODE_NOVEL) ? Prefs.SCOPE_NOVEL : Prefs.SCOPE_PDF;
        if (matches == null && depth > 0 && Prefs.isExcluded(dir.getAbsolutePath(), scope)) return;

        // 每进一个新目录报一次进度（节流：目录粒度已经够用）
        if (cb != null && counters != null) {
            counters[0]++;
            if (counters[0] == 1 || counters[0] % 3 == 0) {
                cb.onProgress(out.size(), counters[0], dir.getAbsolutePath());
            }
        }

        File[] kids = dir.listFiles();
        if (kids == null) return;
        int images = 0;
        long imageBytes = 0;
        for (File f : kids) {
            if (out.size() >= maxCount) return;
            if (cb != null && cb.cancelled()) return;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            boolean directory = f.isDirectory();
            boolean acceptedFile = !directory && (matches != null ? matches.test(name)
                    : mode == SCAN_MODE_COMIC ? isComicContainerName(name) || ImageFolder.isImageName(name)
                    : mode == SCAN_MODE_NOVEL ? isNovelName(name) : isPdfName(name));
            if (!directory && !acceptedFile) continue;
            // Do not follow aliases out of the chosen tree or into a directory cycle.
            try { if (!f.getCanonicalFile().equals(f.getAbsoluteFile())) continue; }
            catch (java.io.IOException | SecurityException ignored) { continue; }
            if (directory) {
                // Android/media is shared storage; Android/data and Android/obb are not library roots.
                if (name.equalsIgnoreCase("Android") && depth == 0 && !allowRootComic) {
                    File media = new File(f, "media");
                    try {
                        if (media.isDirectory() && media.getCanonicalFile().equals(media.getAbsoluteFile()))
                            walkMode(media, depth + 2, maxDepth, maxCount, out, cb, counters, mode, false, matches);
                    } catch (java.io.IOException | SecurityException ignored) { }
                    continue;
                }
                walkMode(f, depth + 1, maxDepth, maxCount, out, cb, counters, mode, allowRootComic, matches);
            } else if (matches != null) {
                out.add(f);
            } else if (mode == SCAN_MODE_COMIC) {
                if (ImageFolder.isImageName(name) && f.isFile()) {
                    images++;
                    imageBytes += f.length();
                }
                if (isComicContainerName(name)) {
                    out.add(f);
                    // 文件级别的进度也要报（大目录可能一层就上千个文件）
                    if (cb != null && counters != null
                            && out.size() - counters[1] >= 40) {
                        counters[1] = out.size();
                        cb.onProgress(out.size(), counters[0], dir.getAbsolutePath());
                    }
                }
            } else if (mode == SCAN_MODE_NOVEL) {
                if (isNovelName(name)) {
                    out.add(f);
                    if (cb != null && counters != null
                            && out.size() - counters[1] >= 40) {
                        counters[1] = out.size();
                        cb.onProgress(out.size(), counters[0], dir.getAbsolutePath());
                    }
                }
            } else if (isPdfName(name)) {
                out.add(f);
                if (cb != null && counters != null
                        && out.size() - counters[1] >= 40) {
                    counters[1] = out.size();
                    cb.onProgress(out.size(), counters[0], dir.getAbsolutePath());
                }
            }
        }
        // 1.21.0：直接含足够多图片的目录 = 一本漫画（父子各算一本）
        if (mode == SCAN_MODE_COMIC && (depth > 0 || allowRootComic) && (images >= ImageFolder.MIN_IMAGES
                || (images > 0 && Prefs.keepPartialComic(dir.getAbsolutePath())))
                && !ImageFolder.isSystemMediaDir(dir.getName())
                && !new File(dir, ".nomedia").exists()) {
            out.add(dir);
            ImageFolder.rememberBytes(dir, imageBytes);
            if (cb != null) cb.onImageFolder(dir, images);
        }
    }

    /** 从 content Uri 复制一份到私有目录，返回本地文件（用于 SAF 选中的文件） */
    /**
     * 把外面（SAF/分享进来）的 Uri 拷进缓存目录，返回本地路径。
     *
     * <p>⚠️ 必须用 try-with-resources：原来手写 `os.close(); in.close();`
     * 只在**成功路径**上执行，`os.write` 一抛异常（磁盘满 ENOSPC、
     * provider 中断）就 `catch { return null; }` —— 两个文件描述符
     * **永久泄漏**。半截的临时文件也会留在缓存目录里占空间。
     *
     * <p>现在：流交给 try-with-resources 保证关闭；失败时删掉半截文件。
     *
     * <p>⚠️⚠️ **文件名必须由 Uri 稳定推导**（1.9.1 修的真 bug）。
     *
     * <p>原来用 `doc_<System.currentTimeMillis()>.pdf` —— 每打开一次就是
     * 一个新路径。而阅读进度、最近记录**全都以路径为键**
     * （`Prefs.keyOf(path)` → SHA-256），路径每次都变意味着：
     * <ul>
     *   <li>同一本书从文件管理器打开两次，进度**永远对不上**；</li>
     *   <li>每次打开都往 SharedPreferences 里多写一条永不清理的
     *       `pg2_*` / `ot_*` / `rt_*` 键。</li>
     * </ul>
     * 改成「Uri 的哈希」之后，同一个 Uri 永远映射到同一个路径，
     * 进度能命中；不同文件仍然互不干扰。
     *
     * <p>🔴 写盘必须「先写 .tmp 再 rename」（1.10.1 修）。
     *
     * <p>1.10.0 把这个方法从主线程挪到了后台线程（修 ANR），带来的新问题是：
     * 用户连着两次用系统选择器打开同一个文件，会起两条线程写**同一个 dst**。
     * 原来主线程同步执行天然串行，现在：
     * <ul>
     *   <li>T2 进来时看到 dst 已存在但 T1 才写了一半 → 那句
     *       {@code dst.length() > 0} 判断通过 → 直接返回一个**截断的 PDF**；</li>
     *   <li>更糟的是 T2 的 FileOutputStream 会把 T1 正在写的文件 truncate 掉。</li>
     * </ul>
     *
     * <p>🔴 1.12.6 修正上面这段的说法（原文是猜的，不成立）：
     *
     * <p>{@link File#renameTo} 在同一分区内基本就是 {@code rename(2)} —— 即使
     * cacheDir 是 FUSE/SD CardFS，rename 也是原子的；**真正的漏洞不在 rename**，
     * 而在临时文件名的**唯一性**：
     * <ul>
     *   <li>老代码用 {@code Thread.currentThread().getId()} 起 tmp 名，
     *       而线程 id 会被 JVM 复用。上一次异常退出留下 {@code .tmp7} 残骸、
     *       新线程又拿到 id 7 时，{@code new FileOutputStream(tmp)} 会**覆盖**它
     *       ——这倒没事；但若中间改成 append 或者读取方先看到残骸名，
     *       就会拿到一份**前半截是旧内容**的 PDF；</li>
     *   <li>更实际的坑：同一个缓存目录里残留的 tmp 没人清理，越攒越多。</li>
     * </ul>
     *
     * <p>现在改成：唯一临时名（UUID）＋ {@code Files.move(ATOMIC_MOVE)}（API 26+
     * 语义最明确；失败再降级到 {@code REPLACE_EXISTING}、最后 {@code renameTo}）
     * ＋ 移动前用 {@code length > 0} 确认 tmp 写完。
     */
    public static String copyToCache(Context c, Uri uri) {
        return copyToCache(c, uri, ".pdf");
    }

    /**
     * 同 {@link #copyToCache(Context, Uri)}，但副本带指定扩展名。
     *
     * <p>为什么需要（1.24.0）：小说页从文件管理器打开 {@code .txt} / {@code .epub} 时
     * 也要先拷进缓存，而 {@link NovelSource#open} 判格式走「魔数 + 后缀」两条腿——
     * {@code .txt} **没有任何可靠魔数**（任何字节都可能是文本），只能靠后缀认。
     * 所以副本必须留住原后缀；若一律命名成 {@code .pdf}，拷过去就打不开了。
     *
     * <p>⚠️ 后缀只能是 {@code .pdf} / {@code .txt} / {@code .epub} 三者之一，
     * 因为 {@link #isCacheCopyName} 只认这三种。传别的会被夹成 {@code .pdf}
     * ——宁可打不开，也不要造出一个「命名判不出、永远清不掉」的缓存副本。
     */
    public static String copyToCache(Context c, Uri uri, String ext) {
        if (uri == null) return null;
        String suffix = ".pdf";
        if (".txt".equals(ext)) suffix = ".txt";
        else if (".epub".equals(ext)) suffix = ".epub";
        else if (".cbz".equals(ext)) suffix = ".cbz";
        String base = "doc_" + shortHash(uri.toString()) + suffix;
        File dst = new File(c.getCacheDir(), base);
        // 已经拷过同一份（同 Uri）就直接复用，省一次整本拷贝。
        // 有了 rename，能在这里看到 dst 就一定是完整的。
        try {
            if (dst.isFile() && dst.length() > 0) return dst.getAbsolutePath();
        } catch (Throwable ignored) { }
        // ⚠️ 临时名必须**独一无二**：老代码用 Thread.currentThread().getId()，
        // 而线程 id 会被 JVM 复用——前一条线程留下 .tmp7 没删干净时，
        // 新线程拿到同一个 id 就会接着往那个残骸里追加，写出一个前半截是旧文件的 PDF。
        File tmp = new File(c.getCacheDir(),
                base + ".tmp-" + java.util.UUID.randomUUID().toString().substring(0, 8));
        try (java.io.InputStream in = c.getContentResolver().openInputStream(uri);
             java.io.OutputStream os = in == null ? null : new java.io.FileOutputStream(tmp)) {
            if (in == null || os == null) return null;
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        } catch (Exception e) {
            deleteQuietly(tmp);
            return null;
        }
        // 流都关干净了再 rename（Windows 上开着句柄 rename 会失败）
        try {
            if (!tmp.isFile() || tmp.length() <= 0) {
                deleteQuietly(tmp);
                return null;
            }
            if (moveAtomically(tmp, dst)) {
                return dst.getAbsolutePath();
            }
            // 移动失败（并发场景下别人先完成、或文件系统不支持）：若 dst 已完整就用它
            if (dst.isFile() && dst.length() > 0) {
                deleteQuietly(tmp);
                return dst.getAbsolutePath();
            }
            deleteQuietly(tmp);
            return null;
        } catch (Throwable t) {
            deleteQuietly(tmp);
            return null;
        }
    }

    /**
     * 把 {@code tmp} 原子地移到 {@code dst}。
     *
     * <p>优先 {@code Files.move(ATOMIC_MOVE)}（API 26+，语义明确），
     * 失败再退回 {@link File#renameTo}。两者都失败返回 false，由调用方决定兜底。
     *
     * <p>{@code REPLACE_EXISTING} 只在**非** ATOMIC_MOVE 时才允许一起传
     * （规范里两者同传的行为是实现相关的），所以分两次尝试。
     */
    static boolean moveAtomically(File tmp, File dst) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {   // api-guard: 26
            try {
                java.nio.file.Files.move(
                        tmp.toPath(), dst.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                return true;
            } catch (Throwable ignored) { }
            try {
                java.nio.file.Files.move(
                        tmp.toPath(), dst.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return dst.isFile() && dst.length() > 0;
            } catch (Throwable ignored) { }
        }
        try {
            return tmp.renameTo(dst);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 稳定短哈希（SHA-256 前 8 字节十六进制），用于给缓存文件起稳定名字 */
    static String shortHash(String s) {
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** 显示名 */
    public static String displayName(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    /**
     * 把路径规范成「扫描出来的那个写法」（1.14.17）。
     *
     * <h3>为什么需要</h3>
     *
     * <p>同一本书可以有多个路径写法：`/sdcard/Download/x.pdf`、
     * `/storage/emulated/0/Download/x.pdf`、`/storage/self/primary/Download/x.pdf`
     * —— 都是同一个文件。而 {@code Prefs} 的按书键是**路径字符串的 SHA-256**
     * （{@link Prefs#keyOf}），写法不同就是两个键，于是：
     *
     * <ul>
     *   <li>书架「最近」里出现**两条同名记录**（各带各的进度）；</li>
     *   <li>从外部 App 打开时，读的进度记在别名键上，主列表看不见。</li>
     * </ul>
     *
     * <p>实测：用 `am start -e path "/sdcard/…"` 打开一本，书架立刻多出一条
     * 同名记录，一条「读至 1%」、一条「✓ 已读」（1.14.17 的起因）。
     *
     * <h3>代价</h3>
     *
     * <p>{@code getCanonicalPath()} 会走一次 readlink/stat，但只在**打开一本书**
     * 时调一次（不在翻页热路径上），可以忽略。异常时原样返回，宁可留着别名，
     * 也不能因为规范化失败把用户挡在书外。
     */
    public static String canonicalPath(String path) {
        if (path == null || path.isEmpty()) return path;
        try {
            return new java.io.File(path).getCanonicalPath();
        } catch (Exception e) {
            return path;
        }
    }

    /**
     * 排除 {@code dirPath} 之后**还剩几本**（1.14.18）。
     *
     * <p>直接数「不在这个目录下的文件」，而不是拿 {@code total - group.files.size()} 去推。
     * 后者依赖分组把「该目录下的全部文件」统计对——分组口径一变（比如把散文件
     * 并成一条、或某层只放直属文件），这个减法就会**静默失效**：不报错，
     * 只是守卫永远不弹。真机上就是这么漏的（1.14.18 第一版）。
     */
    public static int countOutside(java.util.List<java.io.File> files, String dirPath) {
        if (files == null || files.isEmpty()) return 0;
        if (dirPath == null || dirPath.isEmpty()) return files.size();
        // 统一成 '/' 再比：Android 上本来就是 '/'，而 PC 侧测试（和 PdfGrouping
        // 的 shortName 一样）要能处理 Windows 的 '\\'。否则前缀比较在测试机上
        // 永远不成立——这个函数的第一版就是这么在 PC 上「假绿/假红」的。
        final String dir = dirPath.replace('\\', '/');
        final String prefix = dir.endsWith("/") ? dir : dir + "/";
        int n = 0;
        for (java.io.File f : files) {
            // getPath() 而不是 getAbsolutePath()：扫描结果本来就是绝对路径，
            // 两者等价；而 getAbsolutePath 会掺上 Windows 的盘符前缀，
            // 让 PC 侧断言完全没法写。
            String p = f.getPath().replace('\\', '/');
            if (!(p.equals(dir) || p.startsWith(prefix))) n++;
        }
        return n;
    }

    /**
     * 排除这个目录会不会把书库排空（1.14.18，守卫的实际判据）。
     *
     * <p>直接数剩下的文件，**不依赖分组怎么算**——分组口径一变（比如把散文件
     * 并成一条、某层只放直属文件），按组推算的写法就会静默失效：不报错，
     * 只是守卫永远不弹。真机上就是这么漏的（1.14.18 第一版）。
     */
    public static boolean excludesAll(java.util.List<java.io.File> files, String dirPath) {
        if (files == null || files.isEmpty()) return false;
        return countOutside(files, dirPath) == 0;
    }
}
