package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/**
 * 小说阅读页。
 *
 * <p>外壳结构照 {@link PdfActivity}：顶部一条（返回 / 标题 / 目录 / 菜单）、
 * 正文区域、底部一条（上一页 / 页码 / 下一页 + 工具行），
 * 上下栏用 {@link GlassPanel}（不透明实色 + 发丝描边）。
 *
 * <p>差别只在正文：{@code PdfActivity} 里是渲染位图的 {@link PdfView}，
 * 这里是自绘文字的 {@link NovelTextView}。
 *
 * <p>进度复用既有体系：{@link Prefs#setProgress} 存「第几屏 / 总屏数 / 屏内比例」，
 * 「已读」用 {@link Prefs#markRead}，阅读时长用 {@link Prefs#addReadSeconds}，
 * 打开时间用 {@link Prefs#setOpenTime}——一个键都没新造。
 */
public class NovelActivity extends BaseActivity implements NovelTextView.Listener {

    public static final String EXTRA_PATH = "path";

    private static final String STATE_PATH = "novel_path";
    private static final String STATE_CHAPTER = "novel_chapter";
    private static final String STATE_PAGE = "novel_page";
    private static final String STATE_RATIO = "novel_ratio";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private NovelTextView view;
    private LinearLayout topBar;
    private PageMotion.Progress overallProgress;
    private LinearLayout bottomBar;
    private TextView title;
    private TextView chapterLabel, cornerProgress;
    private int cornerPercent = -1;
    private TextView pageInfo;
    private SeekBar progress;
    /** 亮度遮罩（1.24.0），只压正文，不压工具栏 */
    private View dimView;
    /** 自动滚动按钮（文字在「自动」/「调速」之间切；暂停在弹窗里） */
    private TextView autoBtn;

    private String path;
    private NovelSource source;
    /**
     * 外部打开时的书名：拿得到原文件名就用它覆盖 {@link NovelSource#bookTitle()}。
     *
     * <p>为什么需要（1.24.0）：{@code content://} 只能拷成缓存副本，
     * 副本名是 {@code doc_<16 位哈希>.txt}——那是给缓存当键用的，
     * 直接当书名显示就是一串乱码似的十六进制。真机截图里标题栏就是这么写的。
     * 文件管理器 / 相册类应用都会报 {@code OpenableColumns.DISPLAY_NAME}，
     * 取到就用它；取不到才退回副本名（总比空白强）。
     */
    private String titleOverride = null;
    private boolean loaded = false;
    private boolean readToEnd;
    private AlertDialog volumeDialog;
    private Thread volumeLookup;
    private ReaderFavorite favorite;
    private ReaderChromeLock chromeLock;
    private boolean barVisible = true;
    private boolean suppressProgressCallback = false;
    private boolean draggingProgress;
    private int safeLeft, safeRight, safeBottom;

    // ---- 自动阅读（复用 AutoScroller 的时间轴，不另写定时器） ----
    private AutoScroller autoScroller;
    private float autoTravel;
    private boolean autoRunning = false;
    private int sleepMinutes;
    private final Runnable sleepStop = () -> {
        stopAuto();
        savePosition();
        toast("定时结束，已停止自动阅读");
    };
    /** 自动滚动档位（dp/s），乘屏幕 density 后交给时间轴。 */
    private static final float[] AUTO_DP_PER_SEC = {30f, 60f, 100f, 150f};
    private static final int[] AUTO_PAGE_INTERVAL_MS = {22000, 10000, 6000, 4000};
    private static final String[] AUTO_SPEED_LABELS = {"慢速", "标准", "快速", "很快"};

    /** 阅读时长统计：进入前台的时间点 */
    private long resumeAt = 0;
    private boolean readerResumed;

    /**
     * 我们自己拷进缓存的副本路径（外部 Uri 打开时才有），退出时删。
     *
     * <p>⚠️ 与 {@code PdfActivity.tempCopy} 同一套语义：只删「本页自己造的那一份」，
     * 绝不碰用户真实文件。为空表示这次不是从 Uri 打开的，什么都不用删。
     *
     * <p>删掉不会丢进度：进度键是路径的 SHA-256（{@link Prefs#keyOf}），
     * 而副本名按 Uri 哈希稳定，下次打开同一个文件命中的还是同一个键。
     */
    private String tempCopy = null;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_novel);
        AppDialogs.styleReaderLoading(findViewById(R.id.loading_panel));

        view = findViewById(R.id.novel_view);
        topBar = findViewById(R.id.top_bar);
        bottomBar = findViewById(R.id.bottom_bar);
        title = findViewById(R.id.title);
        chapterLabel = findViewById(R.id.chapter_label);
        cornerProgress = findViewById(R.id.novel_corner_progress);
        cornerProgress.setTextColor(0xfff2efdf);
        cornerProgress.setBackground(Ui.rect(0xb922291f, dp(14)));
        pageInfo = findViewById(R.id.page_info);
        progress = findViewById(R.id.progress_bar);
        dimView = findViewById(R.id.dim_view);
        autoBtn = findViewById(R.id.btn_auto);

        view.setListener(this);
        setupBars();
        applyReaderChrome();
        overallProgress = ReaderTopBar.addProgress(findViewById(R.id.novel_root), statusBarHeight());
        chromeLock = new ReaderChromeLock(findViewById(R.id.novel_root), b, cornerTextHeight(),
                () -> setBarsVisible(!chromeLock.isLocked()));
        if (chromeLock.isLocked()) setBarsVisible(false);
        setupIntro();

        String saved = (b != null) ? b.getString(STATE_PATH) : null;
        // 旧版状态也可能带已被清理的缓存副本。重新解析 URI，复用或重建缓存并恢复原书名。
        if (saved != null && getIntent().getData() != null && Prefs.isTransientPath(saved)) {
            openFromUri(getIntent().getData());
            return;
        }
        path = saved != null ? saved : Util.canonicalPath(getIntent().getStringExtra(EXTRA_PATH));

        // 🔴 外部打开（1.24.0 修）：manifest 给本页声明了 VIEW + text/plain +
        // application/epub+zip，但原来只读 EXTRA_PATH —— 从文件管理器点开一本
        // txt/epub，Intent 里带的是 **Uri**，EXTRA_PATH 为 null，于是直接
        // 「没有指定文件」→ finish()。表现为「点了闪一下就退回桌面」。
        // 现在按 PdfActivity 的顺序来：先认 bundle（进程回收重建），再认
        // EXTRA_PATH（App 内打开），最后认 Uri（外部打开）。
        //
        // ⚠️ 这里**必须再用一次 getIntent().getData()**，而不是只在 b == null 时取：
        // 「b 存在但 STATE_PATH 也空」是可能发生的——Activity 被系统回收时若
        // 还没进到 bindBook，onSaveInstanceState 存下的 path 就是 null。
        if (path == null || path.isEmpty()) {
            Uri u = getIntent().getData();
            // 键盘/字体变化不会重建，但旋转重建时 b != null 且 Uri 还在：
            // 这时仍走 Uri 是对的，因为 STATE_PATH 为空说明上次压根没打开成功。
            if (u != null) {
                openFromUri(u);
                return;
            }
        }

        if (path == null || path.isEmpty()) {
            toast("没有指定文件");
            finish();
            return;
        }
        if (saved != null && b.containsKey(STATE_CHAPTER)) {
            // 进程被回收后重建：直接回到上次的章与屏
            openBook(path, b.getInt(STATE_CHAPTER, 0), b.getInt(STATE_PAGE, 0),
                    b.getFloat(STATE_RATIO, 0f));
        } else {
            openBook(path, -1, -1, 0f);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        chromeLock.save(out);
        // ⚠️ 必须有：PdfActivity 当年漏了这一步，进程被回收后回来会跳回第一本
        // （CHANGELOG「已知未修」第一条）。小说页从一开始就补上。
        // 临时副本由原 URI 恢复。未绑定或未排版时保留文件身份，从持久进度续读，
        // 避免把控件初始的第 0 章第 0 屏覆盖到真实进度上。
        if (tempCopy != null && getIntent().getData() != null) return;
        out.putString(STATE_PATH, path);
        if (loaded && view != null && view.pageCount() > 0 && stylePanel == null) {
            out.putInt(STATE_CHAPTER, view.chapter());
            out.putInt(STATE_PAGE, view.page());
            out.putFloat(STATE_RATIO, view.currentRatio());
        }
    }

    // ============================================================
    //  装配
    // ============================================================

    private void setupBars() {
        topBar.setVisibility(View.VISIBLE);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        favorite = new ReaderFavorite(this);
        ReaderBottomBar.click(findViewById(R.id.btn_menu), v -> runReadingAction(this::showMenu));
        ReaderBottomBar.click(findViewById(R.id.btn_prev), v -> prevPage());
        ReaderBottomBar.click(findViewById(R.id.btn_next), v -> nextPage());
        ReaderBottomBar.click(findViewById(R.id.btn_first), v -> { stopAuto(); view.gotoPage(0); });
        ReaderBottomBar.click(findViewById(R.id.btn_last), v -> { stopAuto(); view.goToChapterEnd(); });

        ReaderBottomBar.bind(bottomBar, () -> runReadingAction(this::showLocation), () -> runReadingAction(this::pickReadingMode),
                () -> pickStyle(R.id.btn_dim), () -> pickStyle(R.id.btn_presentation), () -> runReadingAction(this::showAutoControls),
                () -> chromeLock.lock(), true);
        Anim.bindPress(findViewById(R.id.btn_back));
        Anim.bindPress(findViewById(R.id.btn_menu));

        progress.setMax(1000);
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int value, boolean fromUser) {
                if (!fromUser || suppressProgressCallback) return;
                int total = view.pageCount();
                if (total <= 0) return;
                int p = Math.round(value / 1000f * (total - 1));
                view.gotoPage(p);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                draggingProgress = true;
                ui.removeCallbacks(hideBars);
                stopAuto();
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                draggingProgress = false;
                savePosition();
                scheduleBarHide();
            }
        });
    }

    /** 首屏介绍 + 接着读的提示 */
    private void setupIntro() {
        // 读取统一的阅读工具栏自动收起设置，点中间召回。
        scheduleBarHide();
    }

    /** Keep reading controls and the document viewport clear of the system bars. */
    private void applyReaderChrome() {
        if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        updateStatusBarInk();

        ReaderTopBar.applyHeight(topBar, title, chapterLabel, statusBarHeight());
        applyCornerInsets();
        updateReadingInsets();
        bottomBar.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (b - t != oldB - oldT) updateReadingInsets();
        });

        ReaderBottomBar.applyInsets(bottomBar);
        ReaderTopBar.applySurface(topBar);
        ReaderTopBar.applySurface(bottomBar);
    }

    private int cornerTextHeight() {
        android.graphics.Paint.FontMetricsInt fm = cornerProgress.getPaint().getFontMetricsInt();
        return fm.bottom - fm.top + cornerProgress.getPaddingTop() + cornerProgress.getPaddingBottom();
    }

    private void applyCornerInsets() {
        View root = findViewById(R.id.novel_root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            safeLeft = insets.getSystemWindowInsetLeft();
            safeRight = insets.getSystemWindowInsetRight();
            safeBottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
                android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.navigationBars()
                        | android.view.WindowInsets.Type.displayCutout());
                safeLeft = safe.left;
                safeRight = safe.right;
                safeBottom = safe.bottom;
            }
            updateReadingInsets();
            return insets;
        });
        root.requestApplyInsets();
    }

    private void updateReadingInsets() {
        int dock = barVisible ? Math.max(safeBottom, bottomBar.getHeight()) : safeBottom;
        int bodyTop = dp(14) + (barVisible ? topBar.getLayoutParams().height : 0);
        int bodyBottom = dock + Math.max(dp(26), cornerTextHeight() + dp(12));
        if (view.getHeight() > 0) bodyBottom = Math.min(bodyBottom, Math.max(0, view.getHeight() - bodyTop - dp(48)));
        int left = safeLeft + dp(26), right = safeRight + dp(26);
        FrameLayout.LayoutParams chip = (FrameLayout.LayoutParams) cornerProgress.getLayoutParams();
        int end = dp(16) + (view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? safeLeft : safeRight);
        int chipBottom = dock + dp(barVisible ? 12 : 5);
        if (chip.bottomMargin != chipBottom || chip.getMarginEnd() != end) {
            chip.bottomMargin = chipBottom;
            chip.setMarginEnd(end);
            cornerProgress.setLayoutParams(chip);
        }
        if (view.getPaddingLeft() != left || view.getPaddingTop() != bodyTop
                || view.getPaddingRight() != right || view.getPaddingBottom() != bodyBottom) {
            NovelTextView.PreviewPosition anchor = view.previewPosition();
            view.setPadding(left, bodyTop, right, bodyBottom);
            view.previewStyle(anchor);
        }
    }

    /** 状态栏高度；取不到主题属性时按 24dp 兜底（与阅读器一致） */
    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            int h = getResources().getDimensionPixelSize(id);
            if (h > 0) return h;
        }
        return dp(24);
    }

    // ============================================================
    //  打开
    // ============================================================

    private int openGeneration;

    private void openBook(String p, int startChapter, int startPage, float ratio) {
        openBook(p, startChapter, startPage, ratio, Prefs.txtEncoding(p), false);
    }

    private void openBook(String p, int startChapter, int startPage, float ratio,
                          TxtNovelSource.Encoding encoding, boolean changed) {
        int generation = ++openGeneration;
        volumeLookup = null;
        boolean switching = loaded && source != null && !p.equals(path);
        boolean keep = loaded && source != null && (changed || switching);
        if (keep) {
            savePosition();
            saveReadTime();
        }
        loaded = false;
        favorite.bind(null, Prefs.FAV_SCOPE_NOVEL);
        showLoading(true, "正在打开…");
        final String target = p;
        new Thread(() -> {
            NovelSource s = null;
            String err = null;
            try {
                s = NovelSource.open(new File(target), getCacheDir(), encoding);
            } catch (Throwable t) {
                err = String.valueOf(t.getMessage());
            }
            final NovelSource fs = s;
            final String fe = err;
            ui.post(() -> {
                if (generation != openGeneration || isFinishing() || isDestroyed()) {
                    if (fs != null) fs.close();
                    return;
                }
                showLoading(false, null);
                if (fs == null) {
                    String message = fe == null || "null".equals(fe) ? "无法打开这个文件" : fe;
                    if (keep) {
                        loaded = true;
                        if (readerResumed) resumeAt = System.currentTimeMillis();
                        favorite.bind(path, Prefs.FAV_SCOPE_NOVEL);
                        if (switching) {
                            toast("无法打开 " + new File(target).getName());
                            return;
                        }
                        AppDialogs.builder(this).setTitle("未更改编码").setMessage(message)
                                .setPositiveButton("重选", (d, w) -> chooseEncoding())
                                .setNegativeButton("关闭", null).show();
                    } else showError(message);
                    return;
                }
                if (switching) {
                    path = target;
                    titleOverride = null;
                }
                if (changed) Prefs.setTxtEncoding(target, encoding);
                bindBook(fs, target, startChapter, startPage, ratio);
            });
        }, "novel-load").start();
    }

    /**
     * 从外部 Uri 打开（文件管理器 / 其他应用点开的 txt、epub）。
     *
     * <p>可读的本地原件直接打开，书架和接卷共用原件路径。需要复制时在后台执行。
     * 原来是主线程直接读整个文件——
     * 一本几 MB 的 txt 在 onCreate 里同步读完，主线程被钉住，系统会弹 ANR。
     * 拷完再回主线程真正打开（{@link PdfActivity#openFromUri} 同一套做法）。
     *
     * <p>副本命名保住原后缀（见 {@link Util#copyToCache(Context, Uri, String)}）：
     * {@code .txt} 没有魔数，{@link NovelSource#open} 只能靠后缀认格式，
     * 一律叫 {@code .pdf} 就打不开了。
     *
     * <p>后缀从哪来：优先 MIME，其次 Uri 自身路径的后缀。两个都拿不到时
     * 兜底 {@code .txt}——小说页能走到这里，本来就只有 txt / epub 两类 Intent。
     */
    private void openFromUri(final Uri uri) {
        toast("正在打开…");
        showLoading(true, "正在打开…");
        final int generation = ++openGeneration;
        final String inbound = getIntent().getType();
        path = null;
        loaded = false;
        new Thread(() -> {
            String externalPath = LocalDocuments.path(uri, false);
            File original = externalPath == null ? null : new File(externalPath);
            boolean useOriginal = original != null && original.isFile() && original.canRead()
                    && ("file".equals(uri.getScheme()) || Util.isNovelName(original.getName()));
            String local = useOriginal ? externalPath : Util.copyToCache(this, uri, guessNovelExt(uri, inbound));
            String originalName = useOriginal ? null : queryDisplayName(uri);
            runOnUiThread(() -> {
                if (generation != openGeneration || isFinishing() || isDestroyed()) {
                    // When a newer request is active it may share the same cached URI. Cold-start cleanup handles orphans.
                    if (!useOriginal && local != null && generation == openGeneration && isFinishing())
                        Util.deleteQuietly(local);
                    return;
                }
                showLoading(false, null);
                if (local == null) {
                    toast("读取文件失败");
                    finish();
                    return;
                }
                titleOverride = originalName;
                if (!useOriginal) tempCopy = local;
                // ⚠️ 这一份由本页负责删（onDestroy），与 PdfActivity 一致：
                // 「谁造的垃圾谁清」。代价是同一个文件再打开一次要重新拷一遍，
                // 但小说本体是几 MB 的文本，拷一次是毫秒级，换「缓存不无限长」值得。
                // 「进程被杀没来得及删」的残留由冷启动 Util.purgeStaleCacheCopies 兜。
                // 删掉不会丢进度：进度键是路径的 SHA-256，而副本名按 Uri 哈希稳定，
                // 下次打开同一个文件命中的还是同一个键。
                // 统一成扫描用的写法：进度键是路径的 SHA-256，
                // 同一本书换个路径写法就会写出第二套记录。
                String canonical = Util.canonicalPath(local);
                path = canonical;
                openBook(canonical, -1, -1, 0f);
            });
        }, "novel-copy").start();
    }

    /**
     * 标题栏 / 文件信息里该显示的书名。
     *
     * <p>规则只有一条：**容器自己报的标题能用就用它**，只有当它是缓存副本名时
     * 才换成外部查到的原名（1.24.0）。
     *
     * <p>为什么不能无条件优先 {@code titleOverride}：{@code content://} 打开的 epub
     * 里，{@link EpubNovelSource#bookTitle()} 读的是 OPF 的 {@code <title>}——
     * 那才是作者写的真书名（常常是中文全名），而 DISPLAY_NAME 只是磁盘上的文件名
     * （可能是 `book_v2_final.epub`）。无条件覆盖等于把更好的信息丢掉。
     * 反过来，txt 走拷贝路时 {@code bookTitle()} 就是「副本名去后缀」= `doc_<hash>`，
     * 那种情况才必须换成原名。
     */
    private String displayTitle() {
        if (source == null) return titleOverride != null ? titleOverride : "";
        String own = source.bookTitle();
        if (own != null && !own.isEmpty() && !Util.isCacheCopyName(own + "." + source.kind())) {
            return own;
        }
        return titleOverride != null ? titleOverride : own;
    }

    /**（{@link android.provider.OpenableColumns#DISPLAY_NAME}）。
     *
     * <p>为什么需要（1.24.0）：这条路上文件被拷成 {@code doc_<16 位哈希>.txt}，
     * 而 {@link TxtNovelSource#bookTitle()} 取的是「文件名去掉扩展名」——
     * 于是标题栏显示一串哈希、文件信息里也写着哈希，主人一眼看不出这是哪本书
     * （真机截图实证）。书名只有一个可靠来源，就是原应用报的 DISPLAY_NAME。
     *
     * <p>拿不到就返回 null，退回副本名。绝不为了好看去猜。
     */
    private String queryDisplayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return stripNovelSuffix(n.trim());
            }
        } catch (Throwable ignored) { }
        // 查不到就退回 Uri 最后一段，总比哈希可读
        try {
            String p = uri.getPath();
            if (p != null) {
                int i = p.lastIndexOf('/');
                String n = i >= 0 ? p.substring(i + 1) : p;
                if (!n.isEmpty()) return stripNovelSuffix(n);
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 去掉书名里的 {@code .txt} / {@code .epub} 后缀。
     *
     * <p>标题栏要的是书名，不是文件名——{@link TxtNovelSource#bookTitle()}
     * 也是这么处理的（文件名去后缀），两边口径必须一致，
     * 否则同一个文件从书架进和从文件管理器进，标题栏会差一个后缀。
     */
    private static String stripNovelSuffix(String name) {
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".txt")) return name.substring(0, name.length() - 4);
        if (lower.endsWith(".epub")) return name.substring(0, name.length() - 5);
        return name;
    }

    /**
     * 猜这份外部内容的扩展名（只可能返回 {@code .txt} / {@code .epub}）。
     *
     * <p>先看 MIME：{@code application/epub+zip} 是最可靠的信号。
     * 再看 Uri 路径后缀——部分文件管理器给 txt 报 {@code application/octet-stream}
     * 或干脆不报 MIME，但路径里的 {@code .txt} / {@code .epub} 通常还在。
     */
    private String guessNovelExt(Uri uri, String inbound) {
        if ("application/epub+zip".equals(inbound)) return ".epub";
        String name = LocalDocuments.displayName(this, uri);
        if (name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".epub")) return ".epub";
        try {
            String mime = getContentResolver().getType(uri);
            if (mime != null) {
                String m = mime.toLowerCase(java.util.Locale.US);
                if (m.contains("epub")) return ".epub";
                if (m.startsWith("text/")) return ".txt";
            }
        } catch (Throwable ignored) { }
        String p = uri.getPath();
        if (p != null) {
            String lower = p.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".epub")) return ".epub";
            if (lower.endsWith(".txt")) return ".txt";
        }
        return ".txt";
    }

    private void bindBook(NovelSource s, String target, int startChapter, int startPage,
                          float ratio) {
        if (source != null && source != s) {
            try { source.close(); } catch (Throwable ignored) { }
        }
        loaded = false;
        if (s instanceof TxtNovelSource) {
            ((TxtNovelSource) s).setCleaner(NovelTextCleaner.compile(Prefs.getNovelTxtCleaner()));
        }
        source = s;
        applyBrightness();
        appliedResumeStyle = Prefs.effectiveNovelStyle(target);
        view.applyTextStyle(appliedResumeStyle);
        updateStatusBarInk();
        view.setHorizontal(Prefs.isNovelHorizontal());
        // 书名优先级见 displayTitle()：只在书名是缓存哈希时才用外部查到的原名
        title.setText(displayTitle());

        // 章号三个来源，优先级从高到低：Bundle（进程被回收后重建）→ Prefs（普通重开）
        // → 0（第一次读）。⚠️ 少了中间那一层就会出现「epub 读到第二章，
        // 杀进程重开却永远回到第一章」——Bundle 只在那一种场景下存在。
        int ch = startChapter >= 0 ? startChapter : Prefs.getNovelChapterFor(target);
        ch = Math.max(0, Math.min(ch, Math.max(0, s.chapterCount() - 1)));
        view.setChapter(s, ch);
        // setChapter 会触发 relayout（此时宽高可能已经有值）
        Prefs.NovelPosition saved = Prefs.getNovelPosition(target);
        readToEnd = saved != null && saved.finished && saved.chapters == s.chapterCount()
                && saved.chapter == ch;
        restoreProgress(target, startPage, ratio);
        // ⚠️ loaded 必须在「恢复到上次进度之后」才置 true。
        // 否则 setChapter → relayout → onPageChanged(0, total) 会先跑一遍
        // savePosition()，把「第 1 屏」盖掉 Prefs 里的旧进度，
        // 紧接着 restoreProgress 读到的是刚被自己写坏的值 —— 表现为
        // 「上次读到第 3 屏，重开却永远回到第 1 屏」。
        // savePosition / updateChrome 都以 loaded 为闸，这里顺序就是那道闸。
        loaded = true;
        if (readerResumed) resumeAt = System.currentTimeMillis();
        favorite.bind(target, Prefs.FAV_SCOPE_NOVEL);
        savePosition();
        Prefs.markRead(target);
        // 列表、系统选书和外部打开都只在成功加载后写入「最近」。
        NovelView.pushRecent(target);
        Prefs.setOpenTime(target, System.currentTimeMillis());
        updateChrome();
    }

    /**
     * 恢复进度。
     *
     * <h3>进度语义：章内屏号，不是整本屏号</h3>
     * 存的 {@code page} 是<b>当前章内的屏号</b>，{@code total} 是当前章的总屏数，
     * {@code ratio} 是屏内比例。新版另外保存字符锚点与全书完成状态。
     *
     * <h3>⚠️ 已知取舍：换字号后跨章定位不精确</h3>
     * 章节号本身是可靠的（由调用方传进来，或从 Bundle 恢复）；章内屏号在重排后
     * 会偏——因为屏的划分变了。要精确对齐得把<b>全书</b>一次性排版出各章屏数，
     * 几 MB 的中文小说要几十秒，不可接受。
     * 所以现状是：<b>章对、章内近似</b>；同一章内靠 {@code ratio} 换算字符偏移，
     * 停在同一段落的概率很高（{@link NovelTextView#restore}）。
     * 这条写在这里而不是藏着，是因为它确实是限制，不是「应该没问题」。
     */
    private void restoreProgress(String target, int savedPage, float ratio) {
        Prefs.Progress pr = Prefs.getProgress(target);
        int page;
        float r;
        Prefs.NovelPosition pos = Prefs.getNovelPosition(target);
        if (pos != null && pos.chapter == view.chapter() && pos.character >= 0) {
            if (readToEnd) view.goToChapterEnd();
            else view.seekToPosition(pos.character, pos.illustration);
            return;
        }
        if (savedPage >= 0) {
            page = savedPage;
            r = ratio;
        } else {
            if (pr == null || (pos != null && pos.chapter != view.chapter())) return;
            page = pr.page;
            r = pr.ratio;
        }
        view.restore(page, r);
        updateChrome();
    }

    private void showError(String msg) {
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(this)
                .setTitle("打不开").setMessage(msg).setPositiveButton("返回", (d, w) -> finish())
                // 只在取消时退出；“更换编码”关闭此弹窗后还要继续重试。
                // https://developer.android.com/reference/android/content/DialogInterface.OnCancelListener
                .setOnCancelListener(d -> finish());
        if (NovelSource.isTxt(path)) dialog.setNeutralButton("更换编码", (d, w) -> chooseEncoding());
        dialog.show();
    }

    // ============================================================
    //  进度与时长
    // ============================================================

    /** 存进度：章内屏号进 pg2_，章号单独进 nch_ */
    private void savePosition() {
        if (!loaded || source == null || path == null || stylePanel != null) return;
        int total = view.pageCount();
        if (total <= 0) return;
        boolean atEnd = view.isAtEnd();
        if (!atEnd) readToEnd = false;
        boolean finished = readToEnd && atEnd;
        int count = view.chapterCount();
        int saveChapter = finished && count > 0 ? count - 1 : view.chapter();
        boolean sameChapter = saveChapter == view.chapter();
        Prefs.setNovelPosition(path, new Prefs.Progress(view.page(), total, view.currentRatio()),
                new Prefs.NovelPosition(saveChapter, count,
                        sameChapter ? view.currentChar() : 0,
                        finished ? 1f : view.chapterFraction(),
                        finished,
                        sameChapter ? view.currentIllustration() : -1));
    }

    private void saveReadTime() {
        long start = resumeAt;
        resumeAt = 0;
        if (!loaded || path == null || start <= 0) return;
        long sec = Math.min(12 * 3600L, (System.currentTimeMillis() - start) / 1000);
        if (sec < 1) return;
        Prefs.addReadSeconds(path, sec);
        Prefs.addReadingSpan(start, sec);
    }

    private void updateChrome() {
        if (!loaded) return;
        String chapter = view.chapterTitle();
        ReaderTopBar.setLocation(chapterLabel, chapter == null || chapter.trim().isEmpty()
                ? "第 " + (view.chapter() + 1) + " / " + view.chapterCount() + " 章"
                : chapter.trim().replaceAll("\\s+", " "));
        updateCornerProgress();
        int total = view.pageCount();
        pageInfo.setText((view.page() + 1) + " / " + Math.max(1, total));
        suppressProgressCallback = true;
        progress.setProgress(total <= 1 ? 1000
                : Math.round(view.page() / (float) (total - 1) * 1000));
        suppressProgressCallback = false;
    }

    private void updateCornerProgress() {
        boolean ready = loaded && view.pageCount() > 0;
        boolean finished = ready && readToEnd && view.isAtEnd();
        int count = view.chapterCount();
        int displayChapter = finished && count > 0 ? count - 1 : view.chapter();
        int percent = ready ? Prefs.NovelPosition.percentAt(
                view.chapter(), count, view.chapterFraction(), finished) : -1;
        ReaderBottomBar.updateProgressLabels(bottomBar, "第 " + (displayChapter + 1) + " / " + count + " 章", percent);
        if (percent == cornerPercent) return;
        cornerPercent = percent;
        if (overallProgress != null) overallProgress.easeTo(Math.max(0, percent) / 100f);
        if (percent >= 0) {
            cornerProgress.setText("已读 " + percent + "% · 剩余 " + (100 - percent) + "%");
        }
        cornerProgress.setVisibility(percent >= 0 ? View.VISIBLE : View.INVISIBLE);
    }

    @Override public void onChapterScrolled() { updateCornerProgress(); }

    @Override public void onScrollReachedBookEnd() { confirmBookFinished(); }

    private void confirmBookFinished() {
        if (!loaded || readToEnd || !view.isAtEnd()) return;
        readToEnd = true;
        savePosition();
        updateCornerProgress();
    }

    // ============================================================
    //  Listener
    // ============================================================

    @Override
    public void onPageChanged(int page, int total) {
        updateChrome();
        // 每屏都存一次位置：比 PDF 那边的「翻页才存」更勤，
        // 但小说翻屏极轻（纯文字重绘），写入开销可以接受。
        savePosition();
    }

    @Override
    public void onLayoutDone(int total) {
        updateChrome();
    }

    @Override public void onIllustrationTap(String path) {
        if (source == null || !loaded) return;
        stopAuto();
        view.stopMotion();
        savePosition();
        NovelSource book = source;
        String base = book.bookTitle() != null && !book.bookTitle().isEmpty()
                ? book.bookTitle() + "_" + new File(path).getName() : new File(path).getName();
        ReaderImageViewer.show(this, base, () -> book.readIllustration(path));
    }

    @Override public void onParagraphLongPress(String paragraph) {
        if (paragraph == null || paragraph.isEmpty() || isFinishing() || isDestroyed()) return;
        stopAuto();
        int pad = dp(18);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setPadding(pad, dp(12), pad, dp(4));
        TextView tv = Ui.text(this, paragraph, 14.5f, Palette.textMain(this));
        tv.setLineSpacing(0f, 1.4f);
        tv.setTextIsSelectable(true);
        scroll.addView(tv, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        AppDialogs.builder(this)
                .setTitle("复制段落")
                .setView(scroll)
                .setPositiveButton("复制整段", (d, w) -> {
                    try {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("小说段落", paragraph));
                            toast("已复制到剪贴板");
                        }
                    } catch (Throwable ignored) {
                        toast("复制失败");
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    @Override
    public void onCenterTap() {
        if (stylePanel != null) {
            stylePanel.dismiss();
            return;
        }
        // 自动阅读中，点一下屏幕先停：与 PDF 阅读器「手指一落下就停」同一口径。
        // 不先停的话，这一下只会把工具栏召回来，正文还在自己滚。
        // 停完顺手落一次盘：连续滚动可能停在两屏之间，不等下一次 onPause。
        if (autoRunning) {
            stopAuto();
            savePosition();
        }
        toggleBars();
    }

    /** 换章后的坐标已在 View 内归一化，这里只更新章节和进度。 */
    @Override
    public void onChapterAutoSwitched(int chapter) {
        if (!loaded || path == null) return;
        // 章变了必须存一次位置，否则「读到第二章中段被系统回收」回来会按
        // 上一章的屏号去定位新章 —— 位置会歪到别处。
        savePosition();
        updateChrome();
    }

    /**
     * 边缘点击 / 横滑请求翻页。
     *
     * <p>⚠️ 走这里而不是让视图自己翻：跨章要换 source 的章号、存进度、刷上下栏，
     * 全是 Activity 的职责。视图只负责「本章还有没有下一屏」。
     */
    @Override
    public void onNextPage() {
        // nextPage() 自己会 stopAuto()：边缘点击 / 甩动翻页时自动阅读就停了
        nextPage();
    }

    @Override
    public void onPrevPage() {
        prevPage();
    }

    // ============================================================
    //  翻页与翻章
    // ============================================================

    @Override public void onManualScroll() { stopAuto(); }

    private boolean turnForward() {
        if (view.nextPage()) return true;
        if (!view.isHorizontal() || view.chapter() >= view.chapterCount() - 1) return false;
        view.setChapter(source, view.chapter() + 1);
        return true;
    }

    private void nextPage() {
        if (!loaded || stylePanel != null) return;
        stopAuto();
        if (view.isAtEnd()) {
            continueAtBookEnd();
            return;
        }
        if (turnForward() && view.isHorizontal() && view.isAtEnd()) confirmBookFinished();
    }

    private void prevPage() {
        if (!loaded || stylePanel != null) return;
        stopAuto();
        if (view.prevPage()) return;
        if (view.isHorizontal() && view.chapter() > 0) {
            view.setChapter(source, view.chapter() - 1);
            view.goToChapterEnd();
        } else if (Prefs.isAutoNext()) {
            confirmVolume(false);
        } else toast("已到书首，可从定位选择上一卷");
    }

    private void continueAtBookEnd() {
        if (!readerResumed) return;
        confirmBookFinished();
        findVolume(true, true);
    }

    private void confirmVolume(boolean forward) {
        findVolume(forward, false);
    }

    private boolean canSwitchVolume(String opened) {
        return readerResumed && loaded && !isFinishing() && !isDestroyed() && opened.equals(path);
    }

    private void findVolume(boolean forward, boolean atBookEnd) {
        if (!readerResumed || !loaded || volumeLookup != null
                || (volumeDialog != null && volumeDialog.isShowing())) return;
        if (tempCopy != null) {
            toast("请从书库打开原文件后再切换同目录文件");
            return;
        }
        String opened = path;
        volumeLookup = new Thread(() -> {
            Thread request = Thread.currentThread();
            File candidate = Util.siblingBook(opened, forward, Prefs.SCOPE_NOVEL);
            ui.post(() -> {
                // 等待扫描时可能已离开、换书或回翻。过期结果不能接管当前阅读页。
                if (request != volumeLookup) return;
                volumeLookup = null;
                if (!canSwitchVolume(opened) || stylePanel != null || (atBookEnd && !view.isAtEnd())) return;
                if (candidate == null) {
                    toast(forward ? "没有下一卷" : "没有上一卷");
                } else if (!atBookEnd) {
                    showVolumeConfirmation(opened, forward, candidate);
                } else if (Prefs.isAutoNext()) {
                    switchVolume(candidate);
                } else {
                    volumeDialog = ReaderDialogs.offerAutoNextVolume(this, candidate, () -> {
                        if (!canSwitchVolume(opened) || !view.isAtEnd()) return;
                        Prefs.setAutoNext(true);
                        switchVolume(candidate);
                    });
                }
            });
        }, "novel-sibling");
        volumeLookup.start();
    }

    private void showVolumeConfirmation(String opened, boolean forward, File candidate) {
        String direction = forward ? "下一卷" : "上一卷";
        volumeDialog = AppDialogs.builder(this).setTitle(direction).setMessage(candidate.getName())
                .setPositiveButton("打开", (d, w) -> {
                    if (!canSwitchVolume(opened)) return;
                    switchVolume(candidate);
                }).setNegativeButton("取消", null).show();
    }

    private void switchVolume(File candidate) {
        stopAuto();
        view.stopMotion();
        openBook(candidate.getAbsolutePath(), -1, -1, 0f);
    }

    // ============================================================
    //  上下栏
    // ============================================================

    private void toggleBars() {
        if (!chromeLock.isLocked()) setBarsVisible(!barVisible);
    }

    private final Runnable hideBars = () -> setBarsVisible(false);

    /**
     * 显示/隐藏上下栏，带滑入滑出动画。
     *
     * <p>照 {@link PdfActivity#setBarsVisible} 的做法：直接 GONE 会「啪」地消失，
     * 滑出去柔和得多。两种页面的工具栏手感必须一致，否则切页时很割裂。
     */
    void setBarsVisible(boolean visible) {
        visible &= !chromeLock.isLocked();
        barVisible = visible;
        if (!visible && stylePanel != null) stylePanel.dismiss();
        animateBar(topBar, visible, -1);
        animateBar(bottomBar, visible, 1);
        ReaderTopBar.positionProgress(overallProgress, visible ? statusBarHeight() : 0);
        updateReadingInsets();
        setSystemBarVisible(visible);
        if (visible) scheduleBarHide();
        else ui.removeCallbacks(hideBars);
    }

    /** 状态栏显隐；隐藏时允许上滑临时唤出 */
    private void setSystemBarVisible(boolean visible) {
        if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (visible) {
                c.show(android.view.WindowInsets.Type.statusBars());
                c.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_DEFAULT);
            } else {
                c.hide(android.view.WindowInsets.Type.statusBars());
                // api-guard: 30
                c.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            if (visible) getWindow().clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            else getWindow().addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
        updateStatusBarInk();
    }

    private void updateStatusBarInk() {
        ReaderTopBar.statusInk(this, barVisible ? !Palette.dark(this) : !view.isDarkPaper());
    }

    /**
     * 单条栏的滑入/滑出。
     *
     * @param dir -1 = 顶栏（往屏幕上方出画），+1 = 底栏（往下方出画）
     */
    private void animateBar(final View bar, final boolean visible, final int dir) {
        if (bar == null) return;
        bar.animate().cancel();
        final int h = Math.max(bar.getHeight(), dp(56));
        if (visible) {
            if (bar.getVisibility() == View.VISIBLE && bar.getTranslationY() == 0f) return;
            bar.setVisibility(View.VISIBLE);
            if (bar.getTranslationY() == 0f) bar.setTranslationY(dir * h);   // 首次：先摆到屏外
            bar.animate().translationY(0f).setDuration(220).start();
        } else {
            if (bar.getVisibility() != View.VISIBLE) return;
            bar.animate().translationY(dir * h).setDuration(180)
                    .withEndAction(() -> {
                        // 动画期间可能又被叫回来：核对目标状态再落 GONE
                        if (!barVisible) bar.setVisibility(View.GONE);
                    })
                    .start();
        }
    }

    private void scheduleBarHide() {
        ui.removeCallbacks(hideBars);
        long delay = Math.max(0, Prefs.getAutoHideSec()) * 1000L;
        if (barVisible && stylePanel == null && !draggingProgress && delay > 0 && !chromeLock.isLocked())
            ui.postDelayed(hideBars, delay);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) ui.removeCallbacks(hideBars);
        else if (chromeLock != null) {
            if (chromeLock.isLocked()) setSystemBarVisible(false);
            else scheduleBarHide();
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && barVisible
                && (ReaderBottomBar.containsY(topBar, event.getY())
                        || ReaderBottomBar.containsY(bottomBar, event.getY()))) scheduleBarHide();
        return super.dispatchTouchEvent(event);
    }

    // ============================================================
    //  菜单 / 目录
    // ============================================================

    private void showToc() {
        if (!loaded || source == null) return;
        stopAuto();
        NovelSource book = source;
        ReaderSearch.chapters(this, book, view.chapter(), chapter -> jumpToText(book, chapter, 0));
    }

    private void searchBook() {
        if (!loaded || source == null) return;
        stopAuto();
        NovelSource book = source;
        ReaderSearch.ask(this, "搜索小说正文", query -> ReaderSearch.run(this, query,
                () -> ReaderSearch.novel(book, query),
                hit -> jumpToText(book, hit.chapter, hit.offset)));
    }

    private void jumpToText(NovelSource book, int chapter, int offset) {
        if (source != book || !loaded) return;
        stopAuto();
        view.setChapter(book, chapter);
        if (offset > 0) view.seekToChar(offset);
        savePosition();
        updateChrome();
    }

    private void chooseEncoding() {
        if (!NovelSource.isTxt(path)) return;
        stopAuto();
        final String target = path;
        new TxtEncodingDialog(this, new File(target), Prefs.txtEncoding(target), encoding -> {
            if (!target.equals(path)) return;
            if (loaded && encoding == Prefs.txtEncoding(target)) return;
            openBook(target, -1, -1, 0f, encoding, true);
        }, () -> { if (!loaded) showError("无法打开这个 TXT，可继续尝试其他编码。"); }).show();
    }

    private void showLocation() {
        AppDialogs.builder(this).setTitle("小说定位")
                .setItems(new String[]{"目录", "搜索小说正文", "上一卷", "下一卷"}, (d, which) -> {
                    if (which == 0) showToc();
                    else if (which == 1) searchBook();
                    else confirmVolume(which == 3);
                }).setNegativeButton("取消", null).show();
    }

    private void showMenu() {
        java.util.List<String> items = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        java.util.List<NovelSource.Illustration> pics = (loaded && source != null)
                ? source.illustrations(view.chapter()) : java.util.Collections.emptyList();
        if (!pics.isEmpty()) {
            items.add("本章插图（" + pics.size() + " 张）");
            actions.add(() -> showChapterIllustrations(pics));
        }
        items.add("文件信息");
        actions.add(this::showFileInfo);
        if (NovelSource.isTxt(path)) {
            items.add("TXT 编码");
            actions.add(this::chooseEncoding);
            items.add("TXT 净化规则");
            actions.add(this::openCleanerDialog);
        }
        items.add(Prefs.isAutoNext() ? "关闭读完自动接下一卷" : "开启读完自动接下一卷");
        actions.add(() -> {
            boolean next = !Prefs.isAutoNext();
            Prefs.setAutoNext(next);
            toast(next ? "读完自动接下一卷：开" : "读完自动接下一卷：关");
        });
        AppDialogs.builder(this).setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("关闭", null).show();
    }

    private void openCleanerDialog() {
        if (!(source instanceof TxtNovelSource) || !loaded) return;
        stopAuto();
        TxtNovelSource txt = (TxtNovelSource) source;
        int curChapter = view.chapter();
        String rawSample = txt.rawText(curChapter);
        new NovelCleanerDialog(this, rawSample, () -> {
            if (source != txt || isFinishing() || isDestroyed()) return;
            txt.setCleaner(NovelTextCleaner.compile(Prefs.getNovelTxtCleaner()));
            int ch = view.chapter();
            int pg = view.page();
            float r = view.currentRatio();
            view.setChapter(txt, ch);
            view.restore(pg, r);
            savePosition();
            updateChrome();
        }).show();
    }

    private void showChapterIllustrations(java.util.List<NovelSource.Illustration> pics) {
        if (pics.size() == 1) {
            onIllustrationTap(pics.get(0).path);
            return;
        }
        String[] labels = new String[pics.size()];
        for (int i = 0; i < pics.size(); i++) {
            labels[i] = "插图 " + (i + 1) + " · " + new File(pics.get(i).path).getName();
        }
        AppDialogs.builder(this).setTitle("本章插图（点击可查看并保存到手机）")
                .setItems(labels, (d, which) -> onIllustrationTap(pics.get(which).path))
                .setNegativeButton("关闭", null).show();
    }

    private void pickReadingMode() {
        AppDialogs.builder(this).setTitle("阅读方式")
                .setSingleChoiceItems(new String[]{"上下连续滚动", "左右翻页"}, view.isHorizontal() ? 1 : 0,
                        (dialog, option) -> {
                            stopAuto();
                            boolean horizontal = option == 1;
                            Prefs.setNovelHorizontal(horizontal);
                            view.setHorizontal(horizontal);
                            savePosition();
                            updateChrome();
                            dialog.dismiss();
                        })
                .setNegativeButton("取消", null).show();
    }

    private static final int PICK_FONT = 1101;
    private NovelStylePanel stylePanel;

    private void runReadingAction(Runnable action) {
        if (stylePanel != null) stylePanel.dismiss();
        action.run();
    }

    private void pickStyle(int activeAction) {
        if (stylePanel != null) {
            stylePanel.dismiss();
            return;
        }
        if (!loaded) return;
        stopAuto();
        view.stopMotion();
        savePosition();
        ui.removeCallbacks(hideBars);
        View pageControls = findViewById(R.id.reader_page_controls);
        View style = findViewById(activeAction);
        pageControls.setVisibility(View.GONE);
        progress.setEnabled(false);
        style.setSelected(true);
        stylePanel = new NovelStylePanel(this, view, path, () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            try { startActivityForResult(intent, PICK_FONT); }
            catch (android.content.ActivityNotFoundException e) { toast("系统文件选择器不可用"); }
        }, () -> {
            stylePanel = null;
            pageControls.setVisibility(View.VISIBLE);
            progress.setEnabled(true);
            style.setSelected(false);
            applyBrightness();
            updateStatusBarInk();
            updateChrome();
            savePosition();
            if (barVisible) scheduleBarHide();
        });
        stylePanel.showInline(findViewById(R.id.reader_style_slot), currentBrightness(), this::previewBrightness);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_FONT && stylePanel != null && result == RESULT_OK && data != null && data.getData() != null)
            stylePanel.importFont(data.getData());
    }

    private void showFileInfo() {
        if (source == null) return;
        File f = new File(path);
        String info = "书名：" + displayTitle()
                + "\n格式：" + source.kind().toUpperCase(java.util.Locale.US)
                + "\n大小：" + Util.size(f.length())
                + "\n章数：" + source.chapterCount()
                + "\n路径：" + path;
        AppDialogs.builder(this)
                .setTitle("文件信息")
                .setMessage(info)
                .setPositiveButton("好", null)
                .show();
    }

    // ============================================================
    //  工具行（1.24.0）：跳转 / 亮度 / 自动滚动
    // ============================================================

    private void applyBrightness() {
        previewBrightness(currentBrightness());
    }

    private void previewBrightness(float value) {
        if (dimView == null) return;
        float alpha = 1f - Math.max(0.2f, Math.min(1f, value));
        dimView.setAlpha(alpha);
        dimView.setVisibility(alpha <= 0.001f ? View.GONE : View.VISIBLE);
    }

    /** 当前生效的亮度（按书优先，回退全局）——与 PDF 同一口径 */
    private float currentBrightness() {
        Float perDoc = Prefs.getBrightnessFor(path);
        return perDoc != null ? perDoc : Prefs.getBrightness();
    }

    // ============================================================
    //  自动阅读
    // ============================================================

    private void showAutoControls() {
        if (!loaded || source == null) return;
        ui.removeCallbacks(hideBars);
        String speedTitle = view.isHorizontal() ? "自动翻页速度" : "自动滚动速度";
        AlertDialog.Builder controls = AppDialogs.builder(this)
                .setTitle(speedTitle + (sleepMinutes > 0 ? " · " + sleepMinutes + " 分钟定时" : ""))
                .setSingleChoiceItems(AUTO_SPEED_LABELS, Prefs.getNovelAutoSpeed(), (d, which) -> {
                    Prefs.setNovelAutoSpeed(which);
                    if (autoRunning) {
                        view.removeCallbacks(autoTick);
                        scheduleAutoTick();
                    }
                })
                .setNegativeButton("关闭", null)
                .setNeutralButton("定时停止", (d, w) -> pickSleepTimer());
        if (autoRunning) controls.setPositiveButton("暂停自动阅读", (d, w) -> stopAuto());
        else controls.setPositiveButton("开始自动阅读", (d, w) -> startAuto());
        controls.show().setOnDismissListener(d -> {
            if (barVisible) scheduleBarHide();
        });
    }

    /**
     * 「自动 / 暂停」开关。
     *
     * <p>⚠️ 时间轴复用 {@link AutoScroller}，**不另写定时器**：那套规则
     * （绝对时间轴 + 单帧封顶 + 外部改动重立锚点）是 1.14.0~1.14.2 三次
     * 真机反馈才调稳的，重写一遍必然把同样的坑再踩一次。
     */
    private void pickSleepTimer() {
        int[] minutes = {0, 1, 5, 10, 20, 30, 60};
        String[] labels = {"不定时", "1 分钟", "5 分钟", "10 分钟", "20 分钟", "30 分钟", "60 分钟"};
        int selected = 0;
        for (int i = 0; i < minutes.length; i++) if (minutes[i] == sleepMinutes) selected = i;
        AppDialogs.builder(this).setTitle("定时停止自动阅读")
                .setSingleChoiceItems(labels, selected, (d, index) -> {
                    sleepMinutes = minutes[index];
                    armSleepTimer();
                    d.dismiss();
                    showAutoControls();
                }).setNegativeButton("取消", null).show();
    }

    private void armSleepTimer() {
        ui.removeCallbacks(sleepStop);
        if (autoRunning && sleepMinutes > 0) ui.postDelayed(sleepStop, sleepMinutes * 60_000L);
    }

    private void startAuto() {
        if (autoRunning || !loaded || source == null) return;
        view.stopMotion();
        if (!view.isHorizontal()) autoScroller = new AutoScroller();
        autoRunning = true;
        armSleepTimer();
        if (autoBtn != null) autoBtn.setText("调速");
        // 自动滚动期间把栏收起来：读的人不需要两条工具条挡着正文
        setBarsVisible(false);
        scheduleAutoTick();
    }

    private void scheduleAutoTick() {
        autoTravel = 0f;
        if (view.isHorizontal()) view.postDelayed(autoTick, AUTO_PAGE_INTERVAL_MS[Prefs.getNovelAutoSpeed()]);
        else {
            autoScroller.start(0f);
            view.postOnAnimation(autoTick);
        }
    }

    private void stopAuto() {
        ui.removeCallbacks(sleepStop);
        if (!autoRunning) return;
        autoRunning = false;
        view.removeCallbacks(autoTick);
        if (autoScroller != null) { autoScroller.reset(); autoScroller = null; }
        if (autoBtn != null) autoBtn.setText("自动");
    }

    /**
     * 自动滚动的每一帧。
     *
     * <p>⚠️ 用 {@code postOnAnimation} 而不是 {@code postDelayed}：后者跟着
     * 主线程消息队列的节奏，抖动会被时间轴当成「卡顿」去追，观感一抽一抽的。
     * 与 {@code PdfActivity} 的自动阅读同一做法。
     */
    private final Runnable autoTick = new Runnable() {
        @Override public void run() {
            if (!autoRunning || !loaded) return;
            if (view.isHorizontal()) {
                if (turnForward()) {
                    if (view.isAtEnd()) confirmBookFinished();
                    view.postDelayed(this, AUTO_PAGE_INTERVAL_MS[Prefs.getNovelAutoSpeed()]);
                    return;
                }
            } else if (autoScroller != null && view.canScrollForward()) {
                int chapter = view.chapter();
                AutoScroller.Step step = autoScroller.advance(System.nanoTime(), autoTravel,
                        AUTO_DP_PER_SEC[Prefs.getNovelAutoSpeed()] * getResources().getDisplayMetrics().density,
                        Float.MAX_VALUE);
                view.scrollFromAuto(step.scrollY - autoTravel);
                autoTravel = step.scrollY;
                if (view.canScrollForward()) {
                    if (chapter != view.chapter()) {
                        autoTravel = 0f;
                        autoScroller.start(0f);
                    }
                    view.postOnAnimation(this);
                    return;
                }
            }
            stopAuto();
            if (view.isAtEnd()) continueAtBookEnd();
        }
    };

    // ============================================================
    //  生命周期
    // ============================================================

    private void showLoading(boolean on, String text) {
        View panel = findViewById(R.id.loading_panel);
        if (panel == null) return;
        panel.setVisibility(on ? View.VISIBLE : View.GONE);
        TextView t = findViewById(R.id.loading_text);
        if (t != null && text != null) t.setText(text);
    }

    private Prefs.NovelStyle appliedResumeStyle;

    @Override
    protected void onResume() {
        super.onResume();
        readerResumed = true;
        if (favorite != null) favorite.refresh();
        if (chromeLock.isLocked()) setSystemBarVisible(false);
        // https://developer.android.com/develop/background-work/background-tasks/awake/screen-on
        int keepScreenOn = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if (Prefs.isKeepOn()) getWindow().addFlags(keepScreenOn); else getWindow().clearFlags(keepScreenOn);
        resumeAt = loaded ? System.currentTimeMillis() : 0;
        if (loaded && view != null && stylePanel == null) {
            Prefs.NovelStyle latest = Prefs.effectiveNovelStyle(path);
            if (!latest.same(appliedResumeStyle)) {
                appliedResumeStyle = latest;
                view.applyTextStyle(latest);
                view.relayout();
                view.invalidate();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        readerResumed = false;
        volumeLookup = null;
        stopAuto();
        savePosition();
        saveReadTime();
        ui.removeCallbacks(hideBars);
    }

    @Override
    protected void onDestroy() {
        if (stylePanel != null) stylePanel.dismiss();
        if (volumeDialog != null) volumeDialog.dismiss();
        super.onDestroy();
        ui.removeCallbacks(hideBars);
        if (source != null) {
            try { source.close(); } catch (Throwable ignored) { }
            source = null;
        }
        // ⚠️ 清掉自己拷出来的临时副本（1.24.0）：外部打开时我们制造的垃圾，
        // 不删会一直堆在 cacheDir 里。只删「我们自己拷的那一个」，
        // 绝不碰用户原文件——判据是 tempCopy 这个字段本身。
        // 冷启动还有 Util.purgeStaleCacheCopies 兜「进程被杀没来得及删」的。
        if (tempCopy != null && isFinishing()) {
            Util.deleteQuietly(tempCopy);
            tempCopy = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (stylePanel != null) {
            stylePanel.dismiss();
            return;
        }
        savePosition();
        finish();
    }

    /** 外部（文件管理器 / 其他应用）打开小说时走这条 */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        if (stylePanel != null) stylePanel.dismiss();
        if (volumeDialog != null) volumeDialog.dismiss();
        volumeLookup = null;
        savePosition();
        saveReadTime();
        setIntent(intent);
        stopAuto();
        // 换书前先清掉上一本留下的缓存副本（1.24.0）。
        // 不清的话 tempCopy 会被新副本覆盖，旧那份就再没人认领，
        // 只能等冷启动 purgeStaleCacheCopies 兜——一条几 MB 的垃圾躺在缓存里。
        if (tempCopy != null) {
            Util.deleteQuietly(tempCopy);
            tempCopy = null;
        }
        // 新书不一定还有原名可查，别把上一本的书名带过来
        titleOverride = null;
        // 1.24.0：与 onCreate 同一套三条路。同一页再被塞一个 Uri（另一个应用
        // 「用…打开」）时，原来只看 EXTRA_PATH，Uri 会被静默丢掉。
        String p = intent.getStringExtra(EXTRA_PATH);
        if (p != null && !p.isEmpty()) {
            path = Util.canonicalPath(p);
            openBook(path, -1, -1, 0f);
            return;
        }
        Uri u = intent.getData();
        if (u != null) openFromUri(u);
    }
}
