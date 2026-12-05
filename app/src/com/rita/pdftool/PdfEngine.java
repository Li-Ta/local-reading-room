package com.rita.pdftool;

import android.graphics.Bitmap;

import java.io.File;

/**
 * PDF 渲染引擎抽象。
 *
 * <p>两个实现：
 * <ul>
 *   <li>{@link RustEngine} —— hayro（Rust），能力更全，可扩展加密/文本提取</li>
 *   <li>{@link SystemEngine} —— android.graphics.pdf.PdfRenderer（系统 pdfium）</li>
 * </ul>
 *
 * <h3>线程约定</h3>
 * 两个引擎都<b>不是线程安全</b>的：必须由同一个线程创建、使用、关闭。
 * PdfView 用单一渲染线程满足这个约束。
 */
public abstract class PdfEngine {

        /**
     * 打开文档。优先 Rust，失败则退回系统引擎。
     *
     * @return 引擎实例；两者都失败时返回 null
     */
    public static PdfEngine open(String path) {
        return open(path, rememberedPassword(path));
    }

    /**
     * 带密码打开（1.9.2）。
     *
     * <p>{@code password} 为空表示「先按不加密试」；加密 PDF 会返回 null，
     * 调用方用 {@link #lastErrorWasPassword()} 判断该不该弹密码框。
     *
     * <p>注意系统引擎 {@code PdfRenderer} **不支持密码**，所以加密文件
     * 走不到 fallback（那反而会把「需要密码」误报成「文件损坏」）。
     */
    public static PdfEngine open(String path, String password) {
        // ⚠️ 只清**本线程**的标志（ThreadLocal），不会踩到别的线程（1.9.8）
        LAST_NEED_PASSWORD.set(Boolean.FALSE);
        LAST_ENGINE_PANIC.set(Boolean.FALSE);   // 1.14.10 / H3
        LAST_MESSAGE.set(null);

        // ---- 图片文件夹（1.21.0）----
        if (path != null) {
            File cf = new File(path);
            if (cf.isDirectory() && (ImageFolder.isComicFolder(cf)
                    || Prefs.keepPartialComic(cf.getAbsolutePath()))) {
                try {
                    ComicEngine ce = ComicEngine.openComic(cf);
                    if (ce != null && ce.pageCount() > 0) return ce;
                    LAST_MESSAGE.set("文件夹里没有可读图片");
                } catch (Throwable t) {
                    LAST_MESSAGE.set(String.valueOf(t.getMessage()));
                }
                return null;
            }
        }
        // ---- 漫画容器优先（1.15.0）----
        if (path != null && ComicSource.isComicName(path)) {
            File cf = new File(path);
            if (cf.isFile()) {
                try {
                    ComicEngine ce = ComicEngine.openComic(cf);
                    if (ce != null && ce.pageCount() > 0) return ce;
                    LAST_MESSAGE.set("压缩包里没有可读图片");
                } catch (Throwable t) {
                    LAST_MESSAGE.set(String.valueOf(t.getMessage()));
                }
                return null;
            }
        }
        // 缓存副本统一叫 doc_<hash>.pdf（见 Util.copyToCache），后缀不可信；
        // 这里补一次 8 字节魔数嗅探，让「从文件管理器打开 CBZ」也能走漫画路径。
        if (path != null) {
            File cf = new File(path);
            if (cf.isFile() && ComicSource.looksLikeComic(cf)) {
                try {
                    ComicEngine ce = ComicEngine.openComic(cf);
                    if (ce != null && ce.pageCount() > 0) return ce;
                    LAST_MESSAGE.set("压缩包里没有可读图片");
                } catch (Throwable t) {
                    LAST_MESSAGE.set(String.valueOf(t.getMessage()));
                }
                return null;
            }
        }

        if (RustBridge.available()) {
            try {
                RustEngine e = RustEngine.openRust(path, password);
                if (e != null && e.pageCount() > 0) {
                    // 打开成功：记住密码，好让缩略图/总览那两条链路也能用
                    if (password != null && !password.isEmpty()) {
                        rememberPassword(path, password);
                    }
                    return e;
                }
                if (e != null) e.close();
                // Rust 明确说「需要密码」：别再让系统引擎去试，
                // 它必然失败，而且会把失败原因搅浑
                if (RustBridge.nativeLastError() == RustBridge.ERR_NEED_PASSWORD) {
                    LAST_NEED_PASSWORD.set(Boolean.TRUE);
                    return null;
                }
                // native panic（1.14.10 / H3）：这不是「文件坏了」，也不是「要密码」。
                // 记一个独立标志，让上层能给出准确说法而不是笼统的「无法打开」。
                if (RustBridge.nativeLastError() == RustBridge.ERR_PANIC) {
                    LAST_ENGINE_PANIC.set(Boolean.TRUE);
                    return null;
                }
            } catch (Throwable ignored) { }
        }
        try {
            return SystemEngine.openSystem(path);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 上一次 {@link #open(String, String)} 是不是因为「需要密码」失败的。
     *
     * <p>🔴 用 ThreadLocal 而不是普通静态字段（1.9.8 修的真 bug）。
     *
     * <p>{@code open()} 有三个调用线程：主线程（PdfView.open）、
     * ThumbLoader 的缩略图线程池、PageThumbStore 的总览 worker。
     * 原来这个标志是裸的 {@code private static boolean}（连 volatile 都没有），
     * 于是线程 A 判定「需要密码」置 true 之后，线程 B 只要再进一次 open
     * 就会在开头无条件清零 —— 主线程随后读到的就是 false，
     * 加密 PDF 被误报成「无法打开该 PDF」，用户重试也是同样结果。
     * 反向也成立：损坏的 PDF 可能被误报成「需要密码」，弹出一个永远填不对的密码框。
     *
     * <p>用 ThreadLocal 而不是加锁：这个标志的语义本来就是「我刚调的那次 open
     * 是什么结果」，是**调用线程私有的**，跨线程根本不该共享。
     * 加锁反而会让两个线程互相等待，而语义上仍是错的。
     *
     * <p>顺带说明：native 侧（rust/src/lib.rs）早就用 thread_local 规避了同一个问题，
     * 只有 Java 侧这份镜像字段漏了 —— 属于「修了一半」。
     */
    private static final ThreadLocal<Boolean> LAST_NEED_PASSWORD =
            new ThreadLocal<Boolean>() {
                @Override protected Boolean initialValue() { return Boolean.FALSE; }
            };

    /**
     * 上一次 {@code open} 是不是因为 native panic 失败（1.14.10 / H3）。
     *
     * <p>与 {@link #LAST_NEED_PASSWORD} 同理用 ThreadLocal：
     * 三个打开线程（主线程 / 缩略图池 / 总览 worker）各自私有，
     * 不会互相清零。
     */
    private static final ThreadLocal<Boolean> LAST_ENGINE_PANIC =
            new ThreadLocal<Boolean>() {
                @Override protected Boolean initialValue() { return Boolean.FALSE; }
            };

    /**
     * 上一次 open 失败的**可展示原因**（1.15.0，漫画容器用）。
     *
     * <p>PDF 两条路有错误码（要密码 / 文件损坏 / native panic），漫画这边是
     * 具体的容器错误（RAR5 不支持、加密包、包里没有图片），直接把文案带给界面，
     * 比再编一套错误码划算。
     */
    /** 按线程隔离的最近一次 open 失败原因（避免缩略图线程覆盖阅读页线程的报错）。 */
    private static final ThreadLocal<String> LAST_MESSAGE = new ThreadLocal<>();

    /** 上一次 open 的具体失败原因（当前线程）；null = 没有（或已成功） */
    public static String lastOpenMessage() {
        return LAST_MESSAGE.get();
    }

    private static final ThreadLocal<String> LAST_WARNING = new ThreadLocal<>();

    static void setWarning(String w) { LAST_WARNING.set(w); }

        /** 上一次 open 是否因 native 内部异常（panic）失败 */
    public static boolean lastErrorWasEnginePanic() {
        return Boolean.TRUE.equals(LAST_ENGINE_PANIC.get());
    }

    public static boolean lastErrorWasPassword() {
        return Boolean.TRUE.equals(LAST_NEED_PASSWORD.get());
    }

    // ============================================================
    //  密码记忆（1.9.2）
    // ============================================================

    /**
     * 本次进程内「已经成功打开过」的密码，按路径记。
     *
     * <p>为什么需要：一本加密 PDF 在阅读页打开过之后，首页缩略图
     * （{@link ThumbLoader}）、页面总览（{@link PageThumbStore}）
     * 还会各自再 open 一次——它们拿不到用户在对话框里输的密码，
     * 于是缩略图永远是占位图、总览打不开。
     *
     * <p>**只存在内存里，进程一退就没了**，不写 SharedPreferences。
     * 本地阅读器把密码明文落盘不值当——下次冷启动再让用户输一次。
     */
    private static final java.util.Map<String, String> PASSWORD_CACHE =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, String>());

    /**
     * 密码缓存条目上限（1.14.11 / L10）。
     *
     * <p>原来这张表**只进不出**：翻过的每一本加密 PDF 都留一条。
     * 虽然只在内存里、进程一退就没，但长时间使用的会话里会无界增长，
     * 而且每一条都是**明文**——多留一天就多一分被 dump 出来的机会。
     */
    private static final int PASSWORD_CACHE_MAX = 24;

    /** 记住某个文件可用的密码（只在本次进程内有效） */
    public static void rememberPassword(String path, String password) {
        if (path == null) return;
        if (password == null || password.isEmpty()) return;
        synchronized (PASSWORD_CACHE) {
            // ⚠️ 满了就清空整表而不是逐条淘汰：这里没有 LRU 语义需求
            // （重输一次密码成本很低），而「清空」能保证不会因为淘汰顺序
            // 把刚用过的密码踢掉、让缩略图又打不开。
            if (PASSWORD_CACHE.size() >= PASSWORD_CACHE_MAX
                    && !PASSWORD_CACHE.containsKey(path)) {
                PASSWORD_CACHE.clear();
            }
            PASSWORD_CACHE.put(path, password);
        }
        // 解锁加密文档后清掉该路径的缩略图失败记录，让书架重新生成封面
        ThumbLoader.clearFailed(path);
    }

    /**
     * 清空所有记住的密码（1.14.11 / L10）。
     *
     * <p>用途：宿主进入后台且内存紧张时主动交出；以及「清空阅读记录」时
     * 一并把明文抹掉（否则用户以为清干净了，密码其实还在内存里）。
     */
    public static void clearPasswordCache() {
        PASSWORD_CACHE.clear();
    }

    /** 取该文件已记住的密码；没有则返回空串 */
    public static String rememberedPassword(String path) {
        if (path == null) return "";
        String p = PASSWORD_CACHE.get(path);
        return p == null ? "" : p;
    }

        /** 页数 */
    public abstract int pageCount();

    /** 第 index 页的宽高比（h/w）。取不到时返回 1.414f（A4 兜底） */
    public abstract float pageRatio(int index);

    /** 第 index 页的原始宽高（PDF 用户空间单位）；无效返回 null */
    public abstract int[] pageSize(int index);

    /**
     * 源图像素宽（1.15.0）。
     *
     * <p>图片漫画是固定分辨率：视口放大变不出新细节，按源宽渲染能省一半内存。
     * 返回 -1 表示「不适用」（PDF 是矢量的，没有源宽概念）。
     */
    public int sourceWidth(int index) { return -1; }

    /**
     * 第 index 页上方的间距（px），-1 = 用 PdfView 的全局档位。
     *
     * <p>1.15.1：漫画长图切成虚拟页后，同一张图的相邻切片必须贴紧，
     * 否则每 2.5 屏就出现一条页缝，条漫会被切碎。
     */
    public int pageGapBefore(int index) { return -1; }

    /**
     * 渲染第 index 页到 {@code bmp}（必须 ARGB_8888）。
     * 缩放由实现按 bmp 的像素尺寸自动计算。
     *
     * @return true 成功
     */
    public abstract boolean render(int index, Bitmap bmp);

    /**
     * 渲染缩略图：等比缩放后取页面顶部填入 {@code bmp}。
     *
     * <p>长条漫画页（比例可达 1:13）整页压进小方块会看不清，
     * 所以缩略图必须裁顶部而不是整体压缩。
     *
     * @return true 成功
     */
    public abstract boolean renderThumb(int index, Bitmap bmp);

    /** 引擎名字，用于界面展示与排查 */
    public abstract String name();

    /** 关闭并释放资源 */
    public abstract void close();

    /**
     * 大纲（目录/书签）条目（1.14.10 / M6）。
     *
     * <p>只带「标题 / 目标页 / 层级」三样：这是做「点一下就跳过去」的最小集合。
     * 不做折叠树 —— 手机屏幕上目录本身就不长，缩进 + 滚动比折叠更好按。
     */
    public static final class OutlineEntry {
        public final String title;
        /** 目标页（0 基）；-1 = 该条没有可解析目标，点了不跳 */
        public final int page;
        /** 缩进层级，0 = 顶层 */
        public final int depth;

        public OutlineEntry(String title, int page, int depth) {
            this.title = title;
            this.page = page;
            this.depth = depth;
        }
    }

    String[] gifNames(int page) { return new String[0]; }
    byte[] gifBytes(int page, int index) { return null; }

    /**
     * 读取文档大纲（1.14.10 / M6）。
     *
     * <p>⚠️ 1.14.12（E3）：**返回 null 表示「本引擎不支持读大纲」**，
     * 返回空表表示「支持，但这本书确实没有目录」。
     *
     * <p>原来两者都返回 {@code emptyList()}，于是回退到系统引擎时
     * （{@code PdfRenderer} 不暴露 outline），UI 会对着有目录的书报
     * 「这本 PDF 没有目录」—— **把「我读不了」说成了「它没有」**，
     * 用户会以为文件坏了。
     *
     * @return 条目表（可能为空）；{@code null} = 当前引擎不支持读大纲
     */
    public java.util.List<OutlineEntry> outline() {
        return null;
    }

    /**
     * 上一次渲染失败是否因为 native panic（1.14.10 / H3）。
     *
     * <p>系统引擎不会 panic，恒返回 false。基类给出默认实现，
     * 免得所有子类都得写一遍。
     */
    public boolean lastRenderPanicked() { return false; }

    // ============================================================
    //  Rust 实现
    // ============================================================

    static final class RustEngine extends PdfEngine {
        private long handle;
        private final float[] ratios;
        /**
         * 上一次渲染是不是因为 native panic 失败（1.14.10 / H3）。
         *
         * <p>为什么单独记：渲染失败有很多原因（参数不对、页越界、解码不了），
         * 只有 panic 这一类值得在日志里单独点名——它说明 hayro 内部出问题了，
         * 而不是这份 PDF 本身不合法。
         */
        private volatile boolean lastRenderPanicked = false;

        /** 上一次渲染失败是否因为 native panic（覆写基类，可见性必须是 public） */
        @Override public boolean lastRenderPanicked() { return lastRenderPanicked; }

        private RustEngine(long h, float[] r) {
            handle = h;
            ratios = r;
        }

        static RustEngine openRust(String path, String password) {
            // ⚠️ 文件不存在时**直接放弃，并且不碰错误码**（1.9.8）。
            //
            // 这里早退意味着根本没调 native，而 nativeLastError() 读的是
            // thread_local 里**上一次**调用的残留 —— 若上一次恰好是「加密 PDF」，
            // 上层就会把这个「文件不存在」误报成「需要密码」，弹出一个
            // 永远填不对的密码框。
            // 清掉错误码（NOR 语义），让上层走「无法打开该 PDF」的普通错误路径。
            if (!new File(path).isFile()) {
                RustBridge.clearLastError();
                return null;
            }
            long h = RustBridge.nativeOpen(path, password == null ? "" : password);
            if (h == 0) return null;
            // 从这里开始，任何异常都必须自己释放句柄再抛出：
            // 外层 PdfEngine.open 是 catch(Throwable ignored)，泄漏了没人知道
            try {
                int n = RustBridge.nativePageCount(h);
                if (n <= 0) {
                    RustBridge.nativeClose(h);
                    return null;
                }
                // 批量取页**比例**（1.14.11 / L7）：不再经过 int 截断。
                // 原来取尺寸再相除，A4 的 595.276×841.89 → 595×841，
                // 比率从 1.414381 变成 1.413445；单页无感，3000 页纵向列表
                // 累积下来总高度会差出好几页，进度百分比也跟着偏。
                float[] ratios = new float[n];
                int got = RustBridge.nativeAllPageRatios(h, ratios);
                if (got <= 0) {
                    // 老 .so 没有这个符号（升级过渡期）：退回尺寸版
                    int[] flat = new int[n * 2];
                    int okSizes = RustBridge.nativeAllPageSizes(h, flat);
                    if (okSizes <= 0) {
                        RustBridge.nativeClose(h);
                        return null;
                    }
                    for (int i = 0; i < n; i++) {
                        int w = flat[i * 2], ht = flat[i * 2 + 1];
                        ratios[i] = (w > 0 && ht > 0) ? (ht / (float) w) : 1.414f;
                    }
                }
                return new RustEngine(h, ratios);
            } catch (Throwable t) {
                RustBridge.nativeClose(h);
                throw t;
            }
        }

        @Override public int pageCount() { return ratios.length; }

        @Override public float pageRatio(int i) {
            return (i >= 0 && i < ratios.length && ratios[i] > 0.01f) ? ratios[i] : 1.414f;
        }

        @Override public int[] pageSize(int i) {
            if (handle == 0 || i < 0 || i >= ratios.length) return null;
            long packed = RustBridge.nativePageSize(handle, i);
            if (packed == 0) return null;
            return new int[]{RustBridge.widthOf(packed), RustBridge.heightOf(packed)};
        }

        @Override public boolean render(int i, Bitmap bmp) {
            if (handle == 0) return false;
            int rc = RustBridge.nativeRenderToBitmap(handle, i, bmp);
            lastRenderPanicked = (rc == RustBridge.RENDER_ERR_PANIC);
            return rc == 0;
        }

        @Override public boolean renderThumb(int i, Bitmap bmp) {
            if (handle == 0) return false;
            int rc = RustBridge.nativeRenderThumb(handle, i, bmp);
            lastRenderPanicked = (rc == RustBridge.RENDER_ERR_PANIC);
            return rc == 0;
        }

        @Override String[] gifNames(int page) { return RustBridge.nativeGifNames(handle, page); }
        @Override byte[] gifBytes(int page, int index) { return RustBridge.nativeGifBytes(handle, page, index); }

        @Override public java.util.List<OutlineEntry> outline() {
            // 只在渲染线程调用（nativeOutline 要走同一个 Doc 句柄）
            // handle == 0 = 文档已关（不是「不支持大纲」）：给空表，
            // 让调用方按「没有目录」处理，别误报成引擎不支持。
            if (handle == 0) return java.util.Collections.emptyList();
            final int cap = RustBridge.MAX_OUTLINE_ENTRIES;
            String[] titles = new String[cap];
            int[] pages = new int[cap];
            int[] depths = new int[cap];
            int n;
            try {
                n = RustBridge.nativeOutline(handle, titles, pages, depths);
            } catch (Throwable t) {
                // native 不可用 / 老版本 .so 没有这个符号：当作「没有大纲」
                return java.util.Collections.emptyList();
            }
            if (n <= 0) return java.util.Collections.emptyList();
            java.util.List<OutlineEntry> out = new java.util.ArrayList<>(n);
            for (int i = 0; i < n && i < cap; i++) {
                String t = titles[i];
                if (t == null) t = "(无标题)";
                out.add(new OutlineEntry(t, pages[i], depths[i]));
            }
            return out;
        }

        @Override public String name() { return "Rust/hayro"; }

        @Override public void close() {
            if (handle != 0) {
                RustBridge.nativeClose(handle);
                handle = 0;
            }
        }
    }

    // ============================================================
    //  系统实现
    // ============================================================

    static final class SystemEngine extends PdfEngine {
        private static final int INITIAL_RATIO_PROBE = 4;
        private android.graphics.pdf.PdfRenderer renderer;
        private android.os.ParcelFileDescriptor pfd;
        private final float[] ratios;
        private final float defaultRatio;

        private SystemEngine(android.graphics.pdf.PdfRenderer r,
                             android.os.ParcelFileDescriptor p,
                             float[] rt,
                             float defaultRatio) {
            renderer = r;
            pfd = p;
            ratios = rt;
            this.defaultRatio = defaultRatio > 0.05f ? defaultRatio : 1.414f;
        }

        static SystemEngine openSystem(String path) throws Exception {
            android.os.ParcelFileDescriptor p = android.os.ParcelFileDescriptor.open(
                    new File(path), android.os.ParcelFileDescriptor.MODE_READ_ONLY);
            android.graphics.pdf.PdfRenderer r = null;
            boolean ok = false;
            try {
                r = new android.graphics.pdf.PdfRenderer(p);
                int n = r.getPageCount();
                float[] rt = new float[n];
                // 只预先探测前几页拿到文档主比例，其余页按需懒加载，避免千页 PDF 回退系统引擎时卡死
                int probe = Math.min(n, INITIAL_RATIO_PROBE);
                float seedRatio = 1.414f;
                boolean gotSeed = false;
                for (int i = 0; i < probe; i++) {
                    android.graphics.pdf.PdfRenderer.Page pg = null;
                    try {
                        pg = r.openPage(i);
                        int pw = pg.getWidth(), ph = pg.getHeight();
                        if (pw > 0 && ph > 0) {
                            rt[i] = ph / (float) pw;
                            if (!gotSeed) { seedRatio = rt[i]; gotSeed = true; }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (pg != null) { try { pg.close(); } catch (Throwable ignored) { } }
                    }
                }
                ok = true;
                return new SystemEngine(r, p, rt, seedRatio);
            } finally {
                if (!ok) {
                    if (r != null) { try { r.close(); } catch (Throwable ignored) { } }
                    try { p.close(); } catch (Throwable ignored) { }
                }
            }
        }

        @Override public int pageCount() { return ratios.length; }

        @Override public float pageRatio(int i) {
            return (i >= 0 && i < ratios.length && ratios[i] > 0.01f) ? ratios[i] : defaultRatio;
        }

        /** 取页面尺寸。同样用 finally 关 Page——它和 {@link #render} 是同一条约束 */
        @Override public int[] pageSize(int i) {
            if (renderer == null || i < 0 || i >= ratios.length) return null;
            android.graphics.pdf.PdfRenderer.Page pg = null;
            try {
                pg = renderer.openPage(i);
                int pw = pg.getWidth(), ph = pg.getHeight();
                if (pw > 0 && ph > 0) ratios[i] = ph / (float) pw;
                return new int[]{pw, ph};
            } catch (Throwable t) {
                return null;
            } finally {
                if (pg != null) {
                    try { pg.close(); } catch (Throwable ignored) { }
                }
            }
        }

        @Override public boolean render(int i, Bitmap bmp) {
            if (renderer == null) return false;
            android.graphics.pdf.PdfRenderer.Page pg = null;
            try {
                pg = renderer.openPage(i);
                int pw = pg.getWidth(), ph = pg.getHeight();
                if (pw > 0 && ph > 0 && i >= 0 && i < ratios.length) ratios[i] = ph / (float) pw;
                pg.render(bmp, null, null,
                        android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                if (pg != null) {
                    try { pg.close(); } catch (Throwable ignored) { }
                }
            }
        }

        @Override public boolean renderThumb(int i, Bitmap bmp) {
            if (renderer == null) return false;
            android.graphics.pdf.PdfRenderer.Page pg = null;
            try {
                pg = renderer.openPage(i);
                int pw = pg.getWidth(), ph = pg.getHeight();
                if (pw <= 0 || ph <= 0) return false;
                if (i >= 0 && i < ratios.length) ratios[i] = ph / (float) pw;
                float s = bmp.getWidth() / (float) pw;
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(s, s);
                pg.render(bmp, null, m,
                        android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                if (pg != null) {
                    try { pg.close(); } catch (Throwable ignored) { }
                }
            }
        }

        @Override public String name() { return "系统 PdfRenderer"; }

        @Override public void close() {
            try { if (renderer != null) renderer.close(); } catch (Throwable ignored) { }
            try { if (pfd != null) pfd.close(); } catch (Throwable ignored) { }
            renderer = null;
            pfd = null;
        }
    }
}
