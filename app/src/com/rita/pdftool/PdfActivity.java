package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** PDF 阅读器 */
public class PdfActivity extends BaseActivity
        implements android.content.ComponentCallbacks2 {

    public static final String EXTRA_PATH = "path";

    /**
     * 重建时记下「当前真正在看的这本」（1.12.7）。
     *
     * <p>和 {@link #EXTRA_PATH} 的区别：EXTRA_PATH 是**进来时**那本书，
     * 自动接卷之后就不再跟着变了；这个键每次转后台都会刷新成最新那本。
     */
    private static final String STATE_PATH = "state_path";

    /**
     * 「打开即跳到指定页」的入口（1.12.7 原为书签页服务；1.17.2 书签移除后保留备用）。
     *
     * <p>🔴 1.13.2 修的坑在这儿，看仔细：<b>onCreate 里读完必须 removeExtra</b>。
     * 这条注释原来写的是反的——「不要在 onCreate 之后又 removeExtra，删了跳页信息就没了」，
     * 我当时是拿它当结论用的，可它描述的机制根本不成立：字段 {@code pendingJumpPage}
     * 读出来之后就是独立状态，Intent 里删不删都影响不到它。
     *
     * <p>而「不删」的代价是实打实的：{@code recreate()} 会重读同一个 Intent，
     * 新实例又把页号读一遍。实测症状——从第 15 页进来、继续读到第 400 页，
     * 系统昼夜切换触发一次重建，人就被拽回第 15 页，离开时进度被写成 15。
     *
     * <p>所以现在的做法：onCreate 读一次，立刻删掉这个 extra。
     * 重建时读不到 extra → 走阅读进度恢复，正是用户期望的行为。
     */
    public static final String EXTRA_PAGE = "page";

    /** 首次打开时要跳到的页码（0 基）；-1 = 不跳，按阅读进度恢复 */
    private int pendingJumpPage = -1;

    // ⚠️ 1.14.20：以下若干字段/方法从 private 放宽到**包内可见**。
    //
    // 原因：13 个对话框的实体搬去了 ReaderDialogs（同包的静态工具类），
    // 它们要读 path / pdfView、要调 savePosition / openResolved / applyBrightness。
    // 与其为搬家造一层回调接口（十几行样板 + 每次新增对话框都要改两处），
    // 不如在同包内放宽可见性——这些成员本来就只在这个包里被使用。
    PdfView pdfView;
    private LinearLayout topBar;
    private PageMotion.Progress overallProgress;
    private LinearLayout bottomBar;
    private TextView pageInfo;
    private TextView titleView, chapterLabel;
    private ReaderChapters readerChapters = new ReaderChapters();
    private int chapterRequest;
    private ReaderFavorite favorite;
    private ReaderChromeLock chromeLock;
    private View dimView;
    /**
     * 「正在解析…」加载层（1.14.10 / H2）。
     *
     * <p>打开的重活挪到渲染线程之后，主线程立刻返回；没有这层的话
     * 用户看到的就是黑屏「点了没反应」。它在 onCreate 时是可见的，
     * 收到 onLoaded / onError / onNeedPassword 任一个就收起。
     */
    private View loadingPanel;
    boolean barVisible = true;
    String path;
    /** 底部进度条（拖动定位）；拖动时抑制回写，避免和用户抢 */
    private android.widget.SeekBar progressBar;
    private boolean draggingProgress = false;
    /** 缩略图总览用的独立引擎（懒建；退出时释放） */
    PageThumbStore thumbs;
    boolean thumbsLoading = false;
    /**
     * 从外部 Uri 打开时自己拷出来的临时副本路径（0 表示没有）。
     *
     * <p>⚠️ 这个文件是**我们制造的垃圾**，必须自己收拾。原来
     * {@code Util.copyToCache} 拷出来的 {@code doc_<时间戳>.pdf} 全工程
     * 没有任何删除路径，用户每从文件管理器点开一次漫画就留一份完整副本，
     * 反复用外部打开能堆到 GB 级（只等系统低存储时才被回收）。
     */
    private String tempCopy = null;
    private static final String STATE_READ_ORDER_KEY = "read_order_key";
    private String readOrderDir, readOrderKey;
    private java.util.ArrayList<String> readOrderSnapshot;
    private int openRequest, volumeRequest;
    private boolean comicDocument, locatingVolume;
    private android.app.AlertDialog locatingDialog;

    /** 上下栏自动收起的延时（毫秒）；0 表示不自动收 */
    private long barAutoHideMs() {
        return Math.max(0, Prefs.getAutoHideSec()) * 1000L;
    }
    /** 自动收起任务（每次重新计时都要先撤掉旧的） */
    private final Runnable hideBarsTask = () -> setBarsVisible(false);
    /** 自动阅读档位名（与小说阅读器同一个口径） */
    private static final String[] AUTO_SPEED_LABELS = {"慢速", "标准", "快速", "很快"};
    /** 自动阅读的定时停止（分钟）；0 = 不定时。只在本次阅读页有效 */
    private int autoSleepMinutes;
    /** 定时停止自动阅读的任务；停下 / 离开页面都要撤 */
    private final Runnable autoSleepStop = () -> {
        if (isFinishing() || isDestroyed()) return;
        if (pdfView == null || !pdfView.isAutoReading()) return;
        pdfView.setAutoReading(false);
        toast("定时结束，已停止自动阅读");
    };
    /** 主线程 Handler（工具栏延时收起用） */
    final Handler ui = new Handler(Looper.getMainLooper());

    /** 本次进入阅读页的开始时刻（0 = 不计时），用于累计阅读时长 */
    private long readStartMs = 0;

    /** 底栏「自动」按钮（1.14.0）。文字随自动阅读状态切换，见 refreshAutoBtn() */
    private TextView autoBtn;

    /**
     * 屏幕下方的浮动提示条（1.14.5）。
     *
     * <p>一个 View 服务两件事：
     * <ul>
     *   <li><b>续读提示</b>：进书时告诉用户「已回到上次读到第 N 页」，
     *       并且可以点一下回第 1 页。老版本只有一个 600ms 就消失的 toast，
     *       既看不清也没法反悔——想从头看还得自己翻。</li>
     *   <li><b>拖进度条时的页码</b>：手指压在进度条上时，页码被手指挡着看不见，
     *       这里把它放大显示在栏上方。</li>
     * </ul>
     *
     * <p>为什么动态建而不是写进 XML：它只在两处极短的时刻出现，
     * 写进 XML 会让 activity_pdf.xml 多一个常驻节点，也让「顶栏/底栏/遮罩」
     * 三个层级的关系更难读。懒建 + 复用，只多一个字段。
     */
    private TextView floatPill;
    private Runnable floatPillHideTask;

    @Override
    protected void onResume() {
        super.onResume();
        if (favorite != null) favorite.refresh();
        // 阅读页要 120Hz（1.14.3）。放 onResume 而不是 onCreate：窗口属性在
        // 切后台/回前台、旋转重建时都可能被系统重置，每次回来都重新声明一遍最稳。
        applyHighRefreshRate(true);
        readStartMs = System.currentTimeMillis();
        // 回到阅读页：工具栏先亮出来，几秒后自己收（进来就能看到页码和返回键）。
        // 首次 onResume 早于 onCreate 里的 findViewById，所以要挡一下空引用。
        if (topBar != null) setBarsVisible(true);
        // 1.14.12 / E6 + F7：页间距与渲染质量在「更多」页改，回到这里才生效。
        // 放在 onResume 是因为设置页是另一个 Activity，改完返回时视图还活着、
        // 直接用现有入口重排即可，不必重开文档。
        applyLayoutPrefsIfChanged();
        if (pdfView != null) pdfView.setAnimationPaused(false);
    }

    /**
     * 把「页间距 / 渲染质量」的变化应用到当前阅读视图（1.14.12 / E6 + F7）。
     *
     * <p>只在**值真的变了**时动手：两个入口都会清缓存/重排，
     * 每次 onResume 无条件调一遍等于每次切回来都重渲一次。
     */
    private void applyLayoutPrefsIfChanged() {
        if (pdfView == null) return;
        int gap = Prefs.getPageGap();
        if (gap != appliedPageGap) {
            appliedPageGap = gap;
            pdfView.setPageGapChanged();
        }
        int q = Prefs.getRenderQuality();
        if (q != appliedRenderQuality) {
            appliedRenderQuality = q;
            pdfView.setRenderQualityChanged();
        }
        pdfView.setComicAnimAutoPlay(Prefs.isComicAnimAutoPlay());
        pdfView.setComicTapZoom(Prefs.isComicTapZoom());
    }

    /** 已应用到视图的档位（用于「只在变了才动手」，1.14.12） */
    private int appliedPageGap = -1;
    private int appliedRenderQuality = -1;

    @Override
    protected void onPause() {
        super.onPause();
        cancelVolumeSearch();
        cancelAutoHide();
        // 浮动提示条跟着页面一起退场（1.14.5）：留着一个 ui.postDelayed
        // 在后台到点执行，虽然不会崩，但会对着已经不可见的窗口做动画。
        hideFloatPill();
        // 自动阅读在离开页面时停掉（1.14.0）。
        //
        // 不停的话，切到后台它还在主线程上每 50ms 一拍地跑——
        // 白白耗电，回来时画面已经翻过好几页，用户会以为自己点错了。
        // 这里用"停"而不是"记住开着的状态回来接着跑"：
        // 跟"进书永远是停的"同一条原则，回来想继续就再点一下。
        ui.removeCallbacks(autoSleepStop);
        if (pdfView != null) {
            if (pdfView.isAutoReading()) pdfView.setAutoReading(false);
            pdfView.setAnimationPaused(true);
        }
        // 离开阅读页就把高刷偏好还回去（1.14.3）。
        //
        // 窗口属性是跟着 Activity 走的，但某些 ROM 的刷新率控制器是
        // 全局记账的：只要有一个窗口写着 preferredRefreshRate=120，
        // 它可能把整机的 peak 都钉在 120，书架、桌面一起陪跑耗电。
        // 明确写回 0 让它知道「本窗口没有偏好」，代价只是一次 setAttributes。
        applyHighRefreshRate(false);
        // 存当前位置（页码 + 页内比例）。用 savePosition 而不是 setLastPage：
        // 后者只存页码，长条漫画页会丢掉页内位置。
        savePosition();
        // 累计阅读时长。放 onPause 而不是 onDestroy：切后台、来电都会走这里，
        // 更贴近「真的在看」。单次上限由 Prefs.addReadSeconds 兜底。
        // 与「自动接下一卷」共用同一个结算出口，避免两处各写一份算重。
        settleReadSeconds();
        readStartMs = 0;      // 真正离开页面了，下次 onResume 重新计时
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Debug.init(this);
        if (Debug.ON) Debug.log("PdfActivity onCreate");
        setContentView(R.layout.activity_pdf);

        pdfView = findViewById(R.id.pdf_view);
        topBar = findViewById(R.id.top_bar);
        bottomBar = findViewById(R.id.bottom_bar);
        pageInfo = findViewById(R.id.page_info);
        titleView = findViewById(R.id.title);
        chapterLabel = findViewById(R.id.chapter_label);
        dimView = findViewById(R.id.dim_view);
        loadingPanel = findViewById(R.id.loading_panel);
        AppDialogs.styleReaderLoading(loadingPanel);
        applyEdgeToEdge();
        setupGlassBars();
        overallProgress = ReaderTopBar.addProgress(findViewById(R.id.pdf_root), statusBarHeight());
        chromeLock = new ReaderChromeLock(findViewById(R.id.pdf_root), b,
                () -> setBarsVisible(!chromeLock.isLocked()));

        bottomBar.addOnLayoutChangeListener((v, l, t, r, bottom, ol, ot, or, ob) -> {
            if (bottom - t != ob - ot) updateReaderOverlayOffsets();
        });
        setBarsVisible(true);

        // ⚠️ 这里先读 path，因为「按文档记的阅读模式/亮度」（1.9.7）要用它。
        // 原来 path 是在这段之后才从 Intent 里取的，顺序得往前挪。
        path = Util.canonicalPath(getIntent().getStringExtra(EXTRA_PATH));
        // 带 EXTRA_PAGE 进来的：记住要跳的页，等 openResolved 里和阅读进度一起裁决
        //
        // 🔴 1.13.2 修的真 bug：**读完之后必须把这个 extra 删掉**。
        //
        // 之前这里是「只读不删」，注释里还把这当成正确的做法（说删了会丢跳页信息）。
        // 但 Activity 重建（recreate() 重读同一个 Intent）时，新实例会把
        // EXTRA_PAGE 再读一遍 —— 于是「跳到第 87 页、然后继续读到第 400 页」
        // 的这段，会在系统切换日夜模式 / 改字体 / 旋转等触发 recreate 时被拽回第 87 页；
        // 而且人一离开，savePosition 就把进度**永久写成 87**。读到哪儿全丢了。
        //
        // 跳页参数只服务「这一次打开」，消费完就该销毁。删掉之后重建走的是
        // 阅读进度那条路，正好是想要的语义（当前读到哪儿就回哪儿）。
        pendingJumpPage = getIntent().getIntExtra(EXTRA_PAGE, -1);
        if (pendingJumpPage >= 0) getIntent().removeExtra(EXTRA_PAGE);

        // 阅读模式：优先用这本书上次的选择，没有则用全局默认（1.9.7）。
        // ⚠️ 这里只是先摆个大概，真正的权威值在 openResolved() 里再应用一次——
        // 从外部 Uri 打开时此刻 path 还是 null。
        Boolean perDocVert = Prefs.getVerticalFor(path);
        pdfView.setVertical(perDocVert != null ? perDocVert : Prefs.isVertical());
        pdfView.setDark(isDarkNow());        // 跟随系统时以 uiMode 为准
        pdfView.setAutoCrop(Prefs.isAutoCrop());
        pdfView.setRtlPage(Prefs.isRtlPage());
        pdfView.setNightInvert(Prefs.isNightInvert());   // 夜间反色（1.13.4）
        pdfView.setComicAnimAutoPlay(Prefs.isComicAnimAutoPlay());
        pdfView.setComicTapZoom(Prefs.isComicTapZoom());
        applyBrightness();

        if (Prefs.isKeepOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        // 1.14.12：记录当前档位作为基线，避免首次 onResume 触发一次无意义的
        // 「变化」重排（值是从 -1 起算的，不初始化会在第一帧就清缓存）。
        appliedPageGap = Prefs.getPageGap();
        appliedRenderQuality = Prefs.getRenderQuality();

        pdfView.setListener(new PdfView.Listener() {
            @Override
            public void onPageChanged(int page, int total) {
                pageInfo.setText((page + 1) + " / " + total);
                if (progressWritable) updateReaderLocation(page, total);
                savePosition();

                refreshProgressUi();
            }

            @Override
            public void onLoaded(int total) {
                // 🔴 新文档的页数已经就绪 → 从这一刻起 position 才有意义
                // （与 openResolved 里那句 progressWritable = false 配对）。
                // The engine can recognize comics by file header even when the provider says PDF.
                comicDocument = pdfView.isComicEngine();
                pdfView.setRtlPage(comicDocument ? Prefs.getComicRtlFor(path) : Prefs.isRtlPage());
                progressWritable = true;
                if (Debug.ON) Debug.log("onLoaded: total=" + total
                        + " ready=" + pdfView.isPositionReady()
                        + " current=" + pdfView.getCurrentPage()
                        + " path=" + path);
                // 解析完成：收起加载层（1.14.10 / H2）。必须在这里收，
                // 不能用 open() 返回时机——open 现在是异步的，返回时还没解析完。
                hideLoading();
                titleView.setText(Util.displayName(path));
                loadReaderChapters(total);
                favorite.bind(path, isComicDocument() ? Prefs.FAV_SCOPE_COMIC : Prefs.FAV_SCOPE_PDF);
                if (!isOurCacheCopy(path)) {
                    if (isComicDocument()) ComicView.pushRecent(path);
                    else HomeView.pushRecent(path);
                }
                // 1.22.0：打开成功即标记已读，消除「新」角标。
                // 与翻页无关：点开没翻页直接退出的书也读过了。
                // PDF 与漫画共用本阅读器，这里是唯一的消除钩子。
                Prefs.markRead(path);
                if (isFinishing() || isDestroyed()) return;

                // 单页文档隐藏翻页控件。
                // ⚠️ 必须写全两条分支（1.9.8 修）：原来只有 `if (total <= 1) hide`，
                // 没有 else 恢复。自动接下一卷时同一个 PdfActivity 换文档，
                // 如果上一本是单页（按钮被 GONE），下一本是多页就再也看不到翻页按钮了。
                int vis = total <= 1 ? View.GONE : View.VISIBLE;
                findViewById(R.id.btn_prev).setVisibility(vis);
                findViewById(R.id.btn_next).setVisibility(vis);
                if (total <= 1) pageInfo.setText("1 页");

                refreshProgressUi();
                // 单页文档也支持自动阅读到卷末后切换下一卷。
                refreshAutoBtn();
                // 1.13.7：工具栏改成不透明实色后，这里不需要再「等第一页像素」。
                // 原来的 pagePixelsReady 门闸是为了不把纯黑底采进模糊层
                // （1.11.3 的「死暗横条」）；现在没有采样，换文档时也就没有
                // 「新书沿用上一本模糊层」的问题了。
                //
                // 位置的恢复仍然不在这里做——真实页比例就绪前算出来的 scrollY
                // 是错的，交给 setPendingRestore + PdfView 内部在比例就绪时摆好。

                // 🔬 1.14.21：真机手势自检（只在 dbg.on 存在时响应）。
                //
                // 为什么要藏在 Debug.ON 后面：这是个能合成触摸、跑完自己退出的入口。
                // 正式包里不该有任何外部 App 能触发的「自动操作」通道，
                // 所以判据不是 intent 里那个 extra，而是**本机有没有 dbg.on**——
                // 那个文件只有主人插了调试开关才会有。
                if (Debug.ON && getIntent().getBooleanExtra("selftest", false)) {
                    GestureSelfTest.start(PdfActivity.this, pdfView, PdfActivity.this::finish);
                }
            }

            @Override
            public void onFirstPageReady() {
                // 1.13.7：不再需要「等第一页像素上屏再采模糊」那一整条时序链。
                // 实色栏在任何时候画出来都是同一个样子，第一页什么时候就绪都无关。
            }

            @Override
            public void onError(String msg) {
                if (isFinishing() || isDestroyed()) return;
                hideLoading();
                // 漫画容器/图片文件夹打不开时别说成「PDF 损坏」，那会让人以为跑错页面
                String hint = (path != null
                        && (new java.io.File(path).isDirectory()
                            || Util.isComicContainerName(path)))
                        ? "支持 .cbz/.zip/.cb7/.7z/.cbr/.rar，以及至少 5 张图片的文件夹。"
                        : "支持标准 PDF。文件损坏时可能打不开。";
                AppDialogs.builder(PdfActivity.this)
                        .setTitle("打不开这个文件")
                        .setMessage("原因：" + msg + "\n\n" + hint)
                        .setPositiveButton("返回", (d, w) -> finish())
                        .setCancelable(false)
                        .show();
            }

            /**
             * 加密 PDF：弹密码框（1.9.2）。
             *
             * <p>取消 = 放弃打开；输错可以重来（不限制次数，本地文件不涉及暴力破解）。
             * 密码只在内存里传给 native，**不落盘**——记下来下次自动填方便，
             * 但那是把密码明文写进 SharedPreferences，本地阅读器不值这个风险。
             */
            @Override
            public void onNeedPassword() {
                if (isFinishing() || isDestroyed()) return;
                // 要密码：解析停下了，先把加载层收起，别让转圈陪着密码框一起转
                hideLoading();
                // 第一次（pendingPassword 为空）是「这文件要密码」；
                // 之后还走到这里，就是上一次输入的密码不对。
                showPasswordDialog(pendingPassword == null || pendingPassword.isEmpty()
                        ? null
                        : "刚才那个密码打不开。可以再试一次，或取消返回。");
            }

            @Override
            public void onLowMemory(int failedCount) {
                // 低内存兜底（1.24.18）：某页连续两次分配位图失败。
                //
                // 只提示一次、只在「标准/高清档」时提示 —— 用户已经在省内存档
                // 还说「建议降到省内存档」是废话。也不自动改设置：
                // 渲染质量是用户自己选的，静默改掉下次打开会觉得画质莫名其妙变差。
                if (isFinishing() || isDestroyed()) return;
                if (lowMemoryHintShown) return;
                if (Prefs.getRenderQuality() == 0) return;   // 已经是省内存档
                lowMemoryHintShown = true;
                toast("这一页内存不够，已按一半分辨率显示。\n"
                        + "想更稳可以到「更多 → 高级与维护 → 渲染质量」切到省内存。");
            }

            @Override
            public void onCenterTap() {
                // 点屏幕中间 = 上下栏的开关：
                //   收起状态 → 召出（并开始几秒的自动收起倒计时）
                //   显示状态 → 立刻收回去
                //
                // ⚠️ 自动阅读走着的时候，这一下同时当「停下」（1.24.16，与小说阅读器
                // 的 onCenterTap 一条路）：PdfView 在 ACTION_DOWN 已经停过一次，这里
                // 再判一次不是重复劳动——停的要连宿主的定时停止一起撤掉，而这件事
                // 只有 PdfActivity 自己知道。点一下 = 停，不让用户还得去找「暂停」。
                if (pdfView != null && pdfView.isAutoReading()) stopAutoReading();
                toggleBars();
            }

            /**
             * 长按页面（1.13.4 曾在此弹「加书签」；1.17.2 书签移除，回调保空）。
             */
            @Override
            public void onLongPressPage(int page, float ratio) {
                if (isComicDocument() && !chromeLock.isLocked()) openComicPageViewer(page);
            }

            @Override
            public void onComicPageTap(int page) {
                if (isComicDocument() && !chromeLock.isLocked()) openComicPageViewer(page);
            }

            @Override
            public void onReachEnd() {
                openNextVolume();
            }

            /** 在首页还想往前翻：回到上一卷（1.9.7） */
            @Override
            public void onReachStart() {
                if (!progressWritable || isFinishing() || isDestroyed()) return;
                if (!Prefs.isAutoNext()) {
                    toast("已到首页");
                    return;
                }
                requestVolume(false, isComicDocument());
            }

            /**
             * 自动阅读状态变了（1.14.0）。
             *
             * <p>这里是**唯一**的状态同步点：不管是谁改的（点按钮、
             * 手指碰到屏幕、读到本卷末尾自己停下、换文档后被 close 停掉），
             * 最后都会走到这儿。宿主只负责跟着改按钮文字，不自己维护一份状态，
             * 免得两边打架。
             */
            @Override
            public void onAutoReadChanged(boolean running) {
                if (isFinishing() || isDestroyed()) return;
                refreshAutoBtn();
                // 不管是谁停的（按钮、手指碰到屏幕、读到末尾、换文档），
                // 定时器都跟着撤掉，别让它在停下来的页面上再弹一次「定时结束」。
                if (!running) ui.removeCallbacks(autoSleepStop);
            }

            @Override
            public void onAutoReadFinished() {
                openNextVolume();
            }
        });

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        ReaderBottomBar.click(findViewById(R.id.btn_prev), v -> pdfView.goPage(pdfView.getCurrentPage() - 1));
        ReaderBottomBar.click(findViewById(R.id.btn_next), v -> {
            if (pdfView.isAtVerticalEnd()) openNextVolume();
            else pdfView.goPage(pdfView.getCurrentPage() + 1);
        });
        ReaderBottomBar.click(findViewById(R.id.btn_first), v -> {
            pdfView.goFirst();
            toast("已到首页");
        });
        ReaderBottomBar.click(findViewById(R.id.btn_last), v -> {
            pdfView.goLast();
            toast("已到末页");
        });
        favorite = new ReaderFavorite(this);
        ReaderBottomBar.click(findViewById(R.id.btn_menu), v -> showMenu());
        ReaderBottomBar.bind(bottomBar, () -> ReaderDialogs.showLocation(this),
                () -> ReaderDialogs.showReadingMode(this), () -> ReaderDialogs.showBrightness(this),
                () -> ReaderDialogs.showDisplay(this), this::showAutoControls, chromeLock::lock, false);

        // 自动阅读（1.14.0；本次改成小说同款面板）。
        //
        // 原来按钮直接 toggle：想调速得先开起来、再进「⋮ → 自动阅读速度」，
        // 开着的时候按钮还写着「暂停」，点一下是停不是调速。
        // 现在点「自动」先出面板：四档速度、定时停止、开始/暂停都在同一个地方，
        // 与小说阅读器一致；跑起来之后按钮文字改成「调速」。
        autoBtn = findViewById(R.id.btn_auto);

        setupProgressBar();

        // 1.17.2：书签按钮与书签功能已整体移除

        // 工具栏按钮的「按下缩一点、松手弹回去」（1.11.1）。
        // 原来只有 press_dark_bg 那张静态底图，手指按下去亮一下、缩放零反馈，
        // 跟 iOS 的按压手感差得远；这里统一挂上同一个动画，
        // 顺带保证两行按钮 + 顶栏三个按钮的节奏完全一致。
        bindGlassPress();

        // 🔴 被系统回收后重建（1.12.7 修）：先认 bundle，再认 Intent。
        //
        // README 1.10.1 起就记着这笔账：自动接卷读到第 3 卷时进程被回收，
        // 回来会跳回**最开始那本**。原因是上面那句
        // `path = getIntent().getStringExtra(EXTRA_PATH)` —— Intent 里装的是
        // 最初那次打开的书，重建时它把我们后来接续到的第 3 卷覆盖掉了。
        //
        // 进度本身一直是对的（每本书各存各的），错的是「重建后打开哪一本」。
        // 所以这里用 bundle 里记下的 path 覆盖 Intent 的值，页码交给
        // openResolved() 里既有的 Prefs.getProgress() 恢复，不重复一套逻辑。
        if (b != null) {
            readOrderKey = b.getString(STATE_READ_ORDER_KEY);
            String savedPath = b.getString(STATE_PATH);
            if (savedPath != null && !savedPath.isEmpty()) {
                // 临时副本可能已被系统清掉，别用一份不存在的路径盖掉 Intent 里
                // 那份还能打开的——不如让它走下面的「文件不存在」判断。
                if (new File(savedPath).exists()) { // PdfEngine also validates image directories.
                    path = savedPath;
                }
            }
        }

        // 打开文件
        // ⚠️ path 已在上面（按文档读设置之前）取过了，这里不再重复取。
        if (path == null) {
            Uri u = getIntent().getData();
            if (u != null) {
                openFromUri(u);      // 在后台解析本地路径或读取内容流。
                return;
            }
        }
        if (path == null || !new File(path).exists()) {
            toast("文件不存在或已被移动");
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        if (Debug.ON) Debug.log("opening: " + path);
        // 🔴 认领「自己制造的临时副本」（1.9.8 修的磁盘泄漏）。
        //
        // MainActivity 用系统选择器打开文件时，会在 onActivityResult 里
        // copyToCache 出一份 doc_<hash>.pdf，然后把那个路径用 EXTRA_PATH 传给本页。
        // 原来只有 openFromUri() 那一条路径会设 tempCopy，这条不会 ——
        // 于是这份副本**永远没人删**：一本 200MB 的漫画就在缓存里躺 200MB，
        // 全靠下次冷启动的 purgeStaleCacheCopies 兜（还要求 mtime 超过 10 分钟）。
        //
        // 判据：路径落在本应用 cacheDir 下、且文件名是我们自己的 doc_*.pdf 命名。
        // 两个条件都满足才认领，避免误删用户真实的 PDF 文件。
        if (tempCopy == null && isOurCacheCopy(path)) {
            tempCopy = path;
        }
        openResolved(path);
    }

    /**
     * 这个路径是不是「我们自己在 cacheDir 里造的副本」。
     *
     * <p>{@link Util#copyToCache} 的命名规则是 {@code doc_<16位hex>.pdf}，
     * 放在 {@code getCacheDir()} 根目录。两个条件都判，避免把用户真实的
     * PDF（哪怕恰好也叫 doc_xxx.pdf）当成垃圾删掉。
     */
    private boolean isOurCacheCopy(String p) {
        if (p == null) return false;
        try {
            File f = new File(p);
            File cacheDir = getCacheDir();
            if (cacheDir == null) return false;
            String dir = cacheDir.getAbsolutePath();
            String fileDir = f.getParent();
            if (fileDir == null || !fileDir.equals(dir)) return false;
            // 命名判定复用 Util 里那一份，避免两处各写一遍 hex 校验（1.10.1）
            return Util.isCacheCopyName(f.getName());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 从外部 Uri 打开：优先使用可读的本地原件；只把无法直接访问的内容流拷进缓存。
     *
     * <p>⚠️ 原来是主线程直接调 {@code Util.copyToCache}（1.9.1 修 ANR）。
     * 从文件管理器点开一本 200MB 的漫画，就会在 onCreate 里同步读完整份文件——
     * 主线程被钉死十几秒，系统直接弹 ANR 对话框。
     *
     * <p>拷贝期间显示一个「正在打开…」的转圈，拷完再真正 open。
     */
    private void openFromUri(final Uri uri) {
        toast("正在打开…");
        boolean pickedComic = getIntent().getBooleanExtra("pickedComic", false)
                || LocalDocuments.comicMime(getIntent().getType());
        new Thread(() -> {
            String externalPath = LocalDocuments.path(uri, false);
            File original = externalPath == null ? null : new File(externalPath);
            // 保持原件路径，书架、收藏和续读才能使用同一份记录。
            boolean useOriginal = original != null && Util.isSupportedName(original.getName())
                    && original.isFile() && original.canRead();
            boolean comic = pickedComic || Util.isComicContainerName(uri.getLastPathSegment());
            if (!useOriginal && !comic) {
                comic = Util.isComicContainerName(LocalDocuments.displayName(this, uri));
                if (!comic) try { comic = LocalDocuments.comicMime(getContentResolver().getType(uri)); }
                catch (RuntimeException ignored) { }
            }
            final String local = useOriginal ? externalPath
                    : Util.copyToCache(PdfActivity.this, uri, comic ? ".cbz" : ".pdf");
            // 私有缓存副本仍由阅读器负责清理；绝不认领外部原件。
            final boolean temporary = !useOriginal || isOurCacheCopy(local);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    // 页面已经关了，只清理由本阅读器管理的缓存副本。
                    if (temporary && local != null) Util.deleteQuietly(local);
                    return;
                }
                if (local == null) {
                    toast("读取文件失败");
                    finish();
                    return;
                }
                if (temporary) tempCopy = local;
                path = Util.canonicalPath(local);
                openResolved(path);
            });
        }, "pdf-copy").start();
    }

    /** 位置恢复 + 真正 open（主线程） */
    void openResolved(String p) {
        jumpReturn = null;
        if (Build.VERSION.SDK_INT >= 26) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        // 解析是异步的（1.14.10 / H2）：先把加载层亮出来，别让用户对着黑屏等
        showLoading();
        cancelVolumeSearch();
        comicDocument = Util.isComicContainerName(p) || new File(p).isDirectory();
        if (Debug.ON) Debug.log("opening: " + p);

        // ⚠️ 换文档时必须重置「上一本」留下的保存去重状态（1.9.8 修）。
        //
        // savePosition() 里有个「位置没变就别写」的快路径，靠 lastSavedPage/lastSavedRatio
        // 判断。换书后这两个值还是上一本的（比如第 55 页），而新书从头开始
        // （第 0 页），于是新书的第一次 savePosition 会被这条快路径**直接跳过**
        // —— 如果用户打开新书、看了一眼就返回，这本书的进度根本不会落盘。
        lastSavedPage = -1;
        lastSavedRatio = -1f;

        // 1.24.18：换文档重置「内存不够」提示 —— 否则第一本书 OOM 过之后，
        // 后面每一本再怎么缺内存都收不到提示了。
        lowMemoryHintShown = false;

        // 跳页标记只对「带 EXTRA_PAGE 打开的那一次」有效（1.12.7）。
        // 自动接下一卷、或者在同一本上重新 open，都该按正常进度恢复——
        // 否则用户早就翻到别处了，还会被拽回刚点的那个书签页。
        if (!p.equals(path)) pendingJumpPage = -1;

        // 🔴 换书后、onLoaded 之前，PdfView 里还挂着**上一本**的排版
        // （pageCount / pageTops）。这段窗口里任何 onPageChanged 都是旧数据，
        // savePosition 一旦被它触发，就会把「旧书第 N 页 + 旧书总页数」
        // 写进**新书**的进度里（见下面那段长注释描述的三连炸）。
        // 老代码只靠调用顺序躲，现在显式落闸：onLoaded 之前不许存位置。
        progressWritable = false;
        chapterRequest++;
        readerChapters = new ReaderChapters();
        ReaderTopBar.setLocation(chapterLabel, "");
        favorite.bind(null, Prefs.FAV_SCOPE_PDF);

        // ⚠️ 缩略图总览也必须跟着换（1.9.8 修）。
        //
        // thumbs 是 PageThumbStore，绑定在**打开时那个文件**上。
        // 自动接下一卷时同一个 Activity 换文档，如果不清掉它，
        // 点「总览」会看到**上一本书**的缩略图，而且页码对不上（新书页数可能更少，
        // 点下去会跳到错的位置）。这里关掉并置空，下次点总览会按新 path 重建。
        if (thumbs != null) {
            try { thumbs.close(); } catch (Throwable ignored) { }
            thumbs = null;
        }
        // 在途的缩略图加载也要「作废」（1.10.1）：
        // 那个 store 的回调里会比对 path 自动丢弃自己，但这里把标志清掉，
        // 免得换书后旧标志一直挂着，新书点总览被「正在准备，稍等一下」挡住。
        thumbsLoading = false;

        // ⚠️ 同理，阅读时长也要按书结算（1.9.8 修）。
        //
        // 自动接下一卷时走的是同一个 Activity、不经过 onPause，
        // 所以 readStartMs 一直累计。原来只在 onPause 里用「当时的 path」记账，
        // 结果第 1 本读的 10 分钟会全算到第 2 本头上，第 1 本显示 0 分钟。
        // 现在换书前先把这段时长记给**旧的那本**，再重新开始计时。
        if (readStartMs > 0) settleReadSeconds();
        prepareReadOrder(p, ++openRequest);
    }

    private void openPreparedDocument(String p) {
        // ⚠️ 按文档的阅读模式/亮度必须在这里应用，不能在 onCreate 里。
        // 从外部 Uri 打开时路径要等后台拷贝完才确定，onCreate 那一刻 path 还是 null，
        // 拿 null 去查「这本书上次的模式」必然是空的。
        //
        // 🔴 但**不能再在这里调**——必须等 pdfView.open(p) 之后（1.9.8 修的真 bug）。
        //
        // setVertical() 的前提是「当前排版属于当前文档」：它会用 getPosition()
        // 读**当前**的 pageTops/current 算 anchor，然后同步回调
        // listener.onPageChanged(anchor, pageCount)。若在 open() 之前调，
        // 那里的 pageTops/pageCount 还是**上一本书**的，于是：
        //   1. onPageChanged 触发 savePosition()，而 this.path 已被换书逻辑改成新书
        //      → 把「旧书第 N 页 + 旧书总页数」写进**新书**的进度
        //   2. 紧接着下面的 Prefs.getProgress(p) 读到的就是这个刚被写坏的值
        //      → 新书一打开就跳到旧书那一页，还弹「已回到上次读到第 N 页」
        //   3. total 错了会让 percent/finished 全算错，新书可能直接显示「✓ 已读」
        // 触发条件很低：只要为任意一本书单独切过阅读模式，之后接续就中招。
        //
        // 挪到 open() 之后是安全的：open() 内部已经 setPendingRestore，
        // 而 submitRatioTask 的 post 会先 computeLayout 再消费 pendingRestore，
        // 模式切在中间仍能正确重排（open 里 ratiosReady=false 时也会走这条路）。

        // 恢复上次位置：必须在 open 之前告诉 PdfView。
        // 单独调 goPage 不行——那时真实页比例还没到，会被比例就绪时的
        // "scrollY = pageTops[current]" 顶回页首（长条页差 5 屏内容）。
        // 指定页跳转优先于阅读进度（1.12.7）：用户是带着页号进来的，
        // 再按「上次读到第 12 页」把他拽回去就是跟他的操作对着干。
        // 跳完立刻把 pendingJumpPage 清掉——它只服务这一次打开。
        if (pendingJumpPage >= 0) {
            final int jump = pendingJumpPage;
            pendingJumpPage = -1;
            pdfView.setPendingRestore(jump, 0f);
            pdfView.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                // 跳页用浮条而不是 toast（1.14.5）：带页号进来的人，落地瞬间
                // 最想确认的就是「跳到了没」。toast 一闪就没了，
                // 而这条浮条给一个「回到第 1 页」的反悔入口。
                showFloatPill("已跳到第 " + (jump + 1) + " 页",
                        "回到第 1 页",
                        () -> { if (pdfView != null) pdfView.goFirst(); },
                        3600);
            }, 600);
            pdfView.open(p, pendingPassword == null ? "" : pendingPassword);
            applyPerDocumentPrefs(p);
            return;
        }

        Prefs.Progress saved = Prefs.getProgress(p);
        if (Debug.ON) Debug.log("openResolved: " + p + " saved="
                + (saved == null ? "-" : saved.page + "@" + saved.ratio + "/" + saved.total));
        if (saved != null && (saved.page > 0 || saved.ratio > 0.02f)) {
            pdfView.setPendingRestore(saved.page, saved.ratio);
            final int pg = saved.page;
            final boolean deep = saved.ratio > 0.02f;
            // 续读提示（1.14.5 重做）。
            //
            // 老版本这里是一句 600ms 后弹出的 toast：「已回到上次读到第 N 页」。
            // 三个问题：①toast 两秒就散，抬头就没了；②被顶栏/底栏挡着；
            // ③**没有出口** —— 用户可能是想从头重读，只能自己翻回第 1 页，
            // 而这本书明明是他刚说「回到上次」才恢复的，反悔成本太高。
            //
            // 现在换成屏幕下方一条可点的浮条：停 5 秒，右边带「回到第 1 页」。
            // 停 5 秒的理由：进书那几秒用户正在「认这一页」，多留一会儿才看得见；
            // 但也不能不动，否则挡住正文。5 秒 + 淡出，是「够看、不碍事」的折中。
            pdfView.postDelayed(() -> {
                // show()/toast 之前都要挡住「已销毁」——recreate() 不调 finish()，
                // 只判 isFinishing() 会让弹窗落在死掉的 Activity 上
                if (isFinishing() || isDestroyed()) return;
                showFloatPill(
                        deep ? "回到上次的位置 · 第 " + (pg + 1) + " 页"
                             : "上次读到第 " + (pg + 1) + " 页",
                        "回到第 1 页",
                        () -> { if (pdfView != null) pdfView.goFirst(); },
                        5000);
            }, 600);
        }
        pdfView.open(p, pendingPassword == null ? "" : pendingPassword);

        // ✅ 换文档完成后再套用这本书的模式/亮度（顺序见上面的长注释）
        applyPerDocumentPrefs(p);
    }

    /**
     * 把当前这段阅读时长结算给**当前 path** 指向的那本书，然后重新开始计时。
     *
     * <p>换书（自动接下一卷）时必须在改 `path` 之前调 —— 否则时长会记到新书上。
     * onPause 里也调它，两处共用一个出口，不会重复记（结算完 readStartMs 归零）。
     */
    private void settleReadSeconds() {
        if (readStartMs <= 0 || path == null) {
            readStartMs = System.currentTimeMillis();
            return;
        }
        long sec = (System.currentTimeMillis() - readStartMs) / 1000;
        if (sec >= 5) {
            Prefs.addReadSeconds(path, sec);   // 小于 5 秒不算
            // 同一段时长同时记进每日统计（1.13.0）。两处口径一致：都只认 >= 5 秒。
            //
            // ⚠️ 1.13.2 修：这里原来调 addTodaySeconds，用的是**结算那一刻**的日期。
            // 23:50 开始看、00:10 退出，整段 20 分钟会全记到第二天，前一天是 0。
            // addReadingSpan 按「这段阅读**开始**的那一天」入账，跨零点不再串天。
            Prefs.addReadingSpan(readStartMs, sec);
        }
        readStartMs = System.currentTimeMillis();
    }

    /**
     * 应用「这本书」的阅读模式与亮度（1.9.7）。
     *
     * <p>优先用按文档记住的值；没有记录（新书）就沿用全局默认，
     * 用户为它做的第一次改动会被记下来，下次打开直接生效。
     */
    private void applyPerDocumentPrefs(String p) {
        pdfView.setRtlPage(isComicDocument() ? Prefs.getComicRtlFor(p) : Prefs.isRtlPage());
        Boolean vert = Prefs.getVerticalFor(p);
        boolean target = vert != null ? vert : Prefs.isVertical();
        if (pdfView.isVertical() != target) {
            pdfView.setVertical(target);
            refreshProgressUi();      // 两模式的「位置」算法不同，必须重刷底栏
        }
        // 自动阅读（1.14.0）：**只同步档位，不自动开**。
        // 换书之后保持原样（停着），跟"进书永远是停的"这条一致；
        // 走得正欢时换书，open() → close() 也会把状态清干净。
        pdfView.setAutoReadSpeed(Prefs.getAutoReadSpeed());
        refreshAutoBtn();
        applyBrightness();
    }

    /**
     * 密码输入框（1.9.2）。
     *
     * @param wrongHint 非空时显示「密码不对，再试一次」的提示
     */
    private void showPasswordDialog(String wrongHint) { ReaderDialogs.showPassword(this, wrongHint); }

    /** 本次尝试用的密码（只在内存里，不落盘） */
    String pendingPassword = null;

    /**
     * 「内存不够」的提示是否已经弹过（1.24.18）。
     *
     * <p>每次打开文档重置一次。不重置的话，一本书里第一页 OOM 之后
     * 翻到第五十页又 OOM，用户就再也收不到提示了。
     */
    private boolean lowMemoryHintShown = false;

    /**
     * 保存当前位置（页码 + 页内比例）。
     *
     * <p>页内比例是为了长条漫画页——一页 5.9 个屏幕高，
     * 只记页码的话退出再进会丢掉最多 5 屏内容。
     */
    void savePosition() {
        if (pdfView == null || path == null) return;
        int total = pdfView.getPageCount();
        if (total <= 0) return;

        // ⚠️⚠️ **位置还没就绪时绝对不许写**（1.9.1 修的真 bug）。
        //
        // PdfView.open() 末尾会同步回调 onPageChanged(0, pageCount)，而
        // PdfActivity 的 onPageChanged 里就调了本方法。那一刻窗口还没 layout、
        // pageTops == null，getPosition() 直接返回 {0, 0f}——
        // 于是「第 0 页 / 比例 0」被写进 SharedPreferences，**把用户读到
        // 第 600 页的真实进度覆盖成第 1 页**。
        //
        // 虽然几百毫秒后 restore 会把正确值写回来，但这段窗口期里用户
        // 按返回、来电、或进程被回收，进度就**永久变成第 1 页**了。
        // 长文档 + 快速进出可稳定复现。
        //
        // 判据用 PdfView.isPositionReady()：排版数组已建好、且真实比例已就绪。
        // 这两个条件都满足时 getPosition() 才是有意义的。
        if (!pdfView.isPositionReady()) {
            // 1.14.14 诊断：BBC 那类「读了一小时仍停在 1%」如果复现，
            // 日志里会看到这里一直 skip —— 说明卡在「页比例没就绪」而不是没写盘。
            if (Debug.ON) Debug.log("savePosition skip: position not ready");
            return;
        }
        // 🔴 换书中途（open 已发起、onLoaded 还没来）：此刻 PdfView 里的
        // pageCount/pageTops 仍是**上一本**的，isPositionReady() 也还是 true，
        // 光靠它挡不住。见 openResolved 里的 progressWritable。
        if (!progressWritable) {
            if (Debug.ON) Debug.log("savePosition skip: progressWritable=false");
            return;
        }

        // ⚠️ 拖动进度条期间不存。那时 onPageChanged 会以毫秒级触发
        // （实测拖 0.8 秒触发 63 次），每一次都是「经过」的页而不是用户要停留的页。
        // 松手时 onStopTrackingTouch 会再调一次 savePosition，那时才是最终位置。
        if (draggingProgress) return;

        // ⚠️ 页码和比例必须来自同一个基准（都是 getPosition 的视口顶部页）。
        // 之前页码用 getCurrentPage()（按屏幕**中心**算），比例用 getPosition()
        // （按视口**顶部**算）——两者可以差一页，于是出现
        // 「存的是第 7 页 + 第 6 页的比例」，恢复时整页串位（实测偏 538px）。
        float[] pos = pdfView.getPosition();
        int page = Math.max(0, Math.min(total - 1, (int) pos[0]));
        float ratio = pos[1];

        // 🔴 1.14.13 修：「读完了却不算已读」的根因。
        //
        // 末页比屏幕短时（漫画单页普遍如此），滚到最底那一刻**视口顶部**
        // 还停在倒数第二页——比如 161 页的书停在 160/161、2153 页的书停在
        // 2151/2153，percent() 会四舍五入成 99%~100%，但 finished() 要求
        // page >= total-1，于是永远差一两页、永远进不了「已读」。
        //
        // 这里以「内容底部」为准：只要滚到底，就把位置钉在末页、比例 1.0。
        // 恢复时 goPosition(末页, 1.0) → clampScroll 会落到同一个底部位置。
        if (pdfView.isAtEnd()) {
            page = total - 1;
            ratio = 1f;
        }

        // 位置没变就别写（SharedPreferences 的 apply 虽然异步落盘，
        // 但每次都构造 Editor + 提交内存变更，滚动时同样没必要）
        if (page == lastSavedPage && Math.abs(ratio - lastSavedRatio) < 0.005f) return;
        lastSavedPage = page;
        lastSavedRatio = ratio;

        Prefs.setProgress(path, page, total, ratio);
        if (Debug.ON) Debug.log("savePosition: page=" + page + " ratio=" + ratio
                + " atEnd=" + pdfView.isAtEnd()
                + " (中心页=" + pdfView.getCurrentPage() + ")");
    }

    /** 上次写入的位置，用于去重（见 savePosition 里的说明） */
    private int lastSavedPage = -1;
    private float lastSavedRatio = -1f;

    /**
     * 当前是否允许落盘阅读进度。
     *
     * <p>false 的窗口 = 「已经发起换书，但新文档的页数还没就绪」。
     * 这段窗口里 {@link PdfView#isPositionReady()} 仍为 true（它反映的是
     * **上一本**的排版），所以必须有一道独立的闸，否则 onPageChanged
     * 会把旧书的位置写进新书的键里（见 {@code openResolved} 的长注释）。
     */
    private boolean progressWritable = true;

    /**
     * 刷新底栏「自动」按钮的文字与亮度（1.14.0）。
     *
     * <p>三种状态：
     * <ul>
     *   <li>走着 —— 文字「调速」，全亮</li>
     *   <li>停着 —— 文字「自动」，全亮</li>
     *   <li>文档还未打开 —— 文字「自动」但压暗</li>
     * </ul>
     *
     * <p>压暗而不隐藏：位置固定，下次进书找得到；隐藏了会让这一行的
     * 格子数变化，别的按钮会横向跳一下。
     */
    private void refreshAutoBtn() {
        if (autoBtn == null || pdfView == null) return;
        boolean running = pdfView.isAutoReading();
        autoBtn.setText(running ? "调速" : "自动");
        boolean usable = pdfView.getPageCount() > 0;
        autoBtn.setAlpha(usable ? 1f : 0.35f);
    }

    /** 跳页对话框（大文档翻页用，比如 143 页的 BBC） */
    /**
     * 打开「页面总览」（缩略图导航）。
     *
     * <p>缩略图另开一个引擎实例在后台线程渲染——阅读页的引擎被渲染线程独占，
     * 两个引擎都不是线程安全的，不能混用。第一次打开要等就绪，所以给个提示。
     */
    /**
     * 底栏进度条：拖动定位到全文任意位置。
     *
     * <p>两个坑：
     * 1. `onProgressChanged` 在代码设置进度时也会触发（fromUser=false），
     *    必须靠 fromUser 区分，否则会自己触发自己、页面乱跳。
     * 2. 拖动过程中要用 {@link #draggingProgress} 抑制「按当前页回写滑块」，
     *    否则用户的手和代码会互相抢——拖到一半被拽回去。
     *
     * <p>进度取 0~1000（不要 0~100）：1904 页的文档用百分比做单位，
     * 每格代表 19 页，拖不准。
     */
    private void setupProgressBar() {
        progressBar = findViewById(R.id.progress_bar);
        if (progressBar == null) return;
        progressBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            private int lastDragPage = -1;
            @Override public void onProgressChanged(android.widget.SeekBar s, int value, boolean fromUser) {
                if (!fromUser) return;                    // 代码设的不算
                int total = pdfView.getPageCount();
                if (total <= 1) return;
                int page = ReaderProgress.page(value, total);
                if (page == lastDragPage) return;         // 同页不重复触发 beginJump 与动画
                lastDragPage = page;
                pdfView.goPage(page);
                pageInfo.setText((page + 1) + " / " + total);
                // 页码抬到手上面去（1.14.5）：底栏那一行正好在指头底下
                updateDragPill(page, total);
                // 手指停在这一页 150ms 不动就提前把它渲上——
                // 松手时往往已经好了，省掉那段黑屏等待
                pdfView.noteDragTarget(page);
                if (Debug.ON) Debug.log("progressBar: value=" + value + " → page=" + page);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {
                lastDragPage = -1;
                draggingProgress = true;
                // 摸到进度条就别自动收起了——否则拖到一半工具栏消失，
                // 手指一松连自己在拖什么都看不见（真机实测踩到）
                cancelAutoHide();
                // 拖动期间不渲染：屏幕上都是过路页，渲了立刻被划走，
                // 还占着渲染线程让你想看的那页排不上队
                pdfView.setSuppressRender(true);
                if (Debug.ON) Debug.log("progressBar: 开始拖动");
            }
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {
                draggingProgress = false;
                refreshProgressUi();
                savePosition();
                // 松手后页码浮条再留 700ms（1.14.5）：手指刚抬起时眼睛还没
                // 落到目标页上，立刻撤掉会让人来不及确认「是不是这一页」。
                hideFloatPillAfter(700);
                scheduleAutoHide();       // 拖完了再开始计时
                // 关键：松手立刻渲当前页，不等 onDraw 慢慢触发。
                // 「拖完黑屏要等一会」就是这里修的。
                pdfView.endSuppressRender();
                if (Debug.ON) Debug.log("progressBar: 拖动结束");
            }
        });
    }

    /** 让进度条、页码、整体百分比跟上当前阅读位置 */
    void refreshProgressUi() {
        if (pdfView == null) return;
        int total = pdfView.getPageCount();
        if (total <= 0) return;
        if (progressBar != null && !draggingProgress) {
            float[] pos = pdfView.getPosition();
            int page = Math.max(0, Math.min(total - 1, (int) pos[0]));
            progressBar.setProgress(ReaderProgress.value(page, pos[1], total, pdfView.isVertical()));
        }
        int pct = pdfView.getOverallPercent();
        if (overallProgress != null) overallProgress.easeTo(pct / 100f);
        ReaderBottomBar.updateProgressLabels(bottomBar, "第 " + (pdfView.getCurrentPage() + 1) + " / " + total + " 页", pct);
    }

    /**
     * 应用阅读亮度。
     *
     * <p>走「叠加半透明黑色遮罩」而不是改系统亮度：不需要 WRITE_SETTINGS 权限，
     * 退出页面自动失效，不影响系统其他部分。
     */
    /**
     * 显示「正在解析…」（1.14.10 / H2）。
     *
     * <p>换书时也要重新显示：自动接下一卷走的是同一个 Activity，
     * 上一本已经 hideLoading 过了，不重新显示的话新书解析那几秒又是黑屏。
     */
    private void showLoading() {
        if (loadingPanel == null) return;
        loadingPanel.setVisibility(View.VISIBLE);
    }

    /** 收起加载层。幂等，多处调用无副作用 */
    private void hideLoading() {
        if (loadingPanel == null) return;
        if (loadingPanel.getVisibility() != View.VISIBLE) return;
        loadingPanel.setVisibility(View.GONE);
    }

    void applyBrightness() {
        if (dimView == null) return;
        // 这本书单独调过就用它的，否则用全局默认（1.9.7）
        Float perDoc = Prefs.getBrightnessFor(path);
        float b = perDoc != null ? perDoc : Prefs.getBrightness();
        float alpha = 1f - Math.max(0.2f, Math.min(1f, b));
        dimView.setAlpha(alpha);
        dimView.setVisibility(alpha <= 0.001f ? View.GONE : View.VISIBLE);
    }

    /** 当前生效的亮度（按文档优先，回退全局） */
    float currentBrightness() {
        Float perDoc = Prefs.getBrightnessFor(path);
        return perDoc != null ? perDoc : Prefs.getBrightness();
    }

    // ==================== 浮动提示条（1.14.5）====================

    /**
     * 拿到（必要时创建）屏幕下方的浮动提示条。
     *
     * <p>走动态创建而不是写进 activity_pdf.xml：它只在「刚进书那两秒」和
     * 「手指压在进度条上」这两种极短时刻出现，常驻一个 XML 节点只会让
     * 顶栏/底栏/遮罩这层结构更难读。创建一次后复用，字段也就多两个。
     *
     * <p>⚠️ 它被加到 {@code pdf_root} 的最后，也就是**盖在 dim_view 之上**。
     * 亮度调到 20% 时遮罩很黑，提示条若被压暗就看不清了——提示条是
     * 「几秒钟就消失的临时信息」，可读性优先于亮度一致性，这个次序是故意的。
     */
    private TextView obtainFloatPill() {
        if (floatPill != null) return floatPill;
        android.view.ViewGroup root = findViewById(R.id.pdf_root);
        if (root == null) return null;

        TextView tv = new TextView(this);
        tv.setTextSize(13.5f);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(android.view.Gravity.CENTER);
        int ph = dp(16), pv = dp(10);
        tv.setPadding(ph, pv, ph, pv);

        tv.setBackground(AppDialogs.frost(this, true, 22));
        tv.setElevation(dp(6));

        tv.setAlpha(0f);
        tv.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = floatPillMargin();
        root.addView(tv, lp);

        floatPill = tv;
        return tv;
    }

    /**
     * 显示提示条。
     *
     * @param text      正文
     * @param action    可点的操作文字（null / 空 = 纯提示，不可点）
     * @param actionRun 点了之后做什么
     * @param autoHideMs 多久后自动消失；<= 0 表示不自动消失（拖进度条时用）
     */
    private void showFloatPill(String text, String action, Runnable actionRun, long autoHideMs) {
        TextView tv = obtainFloatPill();
        if (tv == null) return;
        cancelFloatPillHide();

        if (action != null && action.length() > 0) {
            // 操作文字染色加粗，让「这一段可以点」一眼看出来——
            // 提示条很小，靠布局分隔成本太高，靠颜色最省空间。
            android.text.SpannableString ss =
                    new android.text.SpannableString(text + "   " + action);
            int start = text.length() + 3;
            ss.setSpan(new android.text.style.ForegroundColorSpan(Palette.preset(this).primary(true)),
                    start, ss.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    start, ss.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            tv.setText(ss);
            final Runnable r = actionRun;
            tv.setOnClickListener(v -> {
                hideFloatPill();
                if (r != null) r.run();
            });
            tv.setClickable(true);
        } else {
            tv.setText(text);
            tv.setOnClickListener(null);
            tv.setClickable(false);
        }

        tv.setVisibility(View.VISIBLE);
        tv.animate().cancel();
        tv.animate().alpha(1f).setDuration(140).start();

        if (autoHideMs > 0) hideFloatPillAfter(autoHideMs);
    }

    private void hideFloatPillAfter(long ms) {
        cancelFloatPillHide();
        floatPillHideTask = this::hideFloatPill;
        ui.postDelayed(floatPillHideTask, Math.max(0, ms));
    }

    private void cancelFloatPillHide() {
        if (floatPillHideTask != null) {
            ui.removeCallbacks(floatPillHideTask);
            floatPillHideTask = null;
        }
    }

    private void hideFloatPill() {
        cancelFloatPillHide();
        if (floatPill == null || floatPill.getVisibility() != View.VISIBLE) return;
        floatPill.animate().cancel();
        floatPill.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            if (floatPill != null && floatPill.getAlpha() <= 0.01f) {
                floatPill.setVisibility(View.GONE);
            }
        }).start();
    }

    /**
     * 拖进度条时把页码放大显示在栏上方。
     *
     * <p>为什么需要：手指压在进度条上的那一刻，正好挡住拇指下方那一小截，
     * 而底栏里的 {@code page_info} 也被手挡着 —— 拖动时其实**看不见自己在哪**，
     * 只能凭感觉松手再瞄一眼。这个浮条把页码抬到手上面去。
     */
    private void updateDragPill(int page, int total) {
        if (total <= 1) return;
        int pct = Math.round(page / (float) Math.max(1, total - 1) * 100f);
        showFloatPill((page + 1) + " / " + total + "  ·  " + pct + "%", null, null, 0);
    }

        /**
     * 让内容始终铺满整屏（含系统状态栏所占的那一条）。
     *
     * <p>⚠️ 为什么必须这么做：接管系统状态栏的显隐（收/放）会改变窗口可用高度。
     * 不铺满的话，每次显隐都会把整个阅读内容**上下推移一条状态栏的高度**——
     * 用户正看着页面中间，工具栏一收，画面就跳一下（实测像素差 28.6）。
     * 铺满整屏后窗口尺寸恒定，显隐状态栏只影响那条区域画什么，内容不动。
     *
     * <p>代价是顶栏会顶到状态栏底下，所以给它补一条状态栏高度的上边距。
     */
    private void applyEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
        // ⚠️ 状态栏这一条必须「透明」，不能涂成任何实色（1.11.2 修）。
        // 窗口已经铺满整屏，状态栏那 99px 现在归我们画：上面是顶栏自己
        // （1.13.7 起是一块不透明墨色，不再是半透明玻璃）。
        // 原来的 setBarsVisible() 往这里刷 @color/primary（橙）和 Color.BLACK，
        // 前者让状态栏变成一条不透明色带、后者在首帧把整条涂黑 —— 两种都
        // 会盖住顶栏已有的配色，用户看到的就只剩「纯色/纯黑的状态栏」。
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        // 阅读页背景永远是黑的，状态栏图标只能用浅色（白），否则黑底黑字看不见。
        // AppTheme.Full 继承的是 Light 主题，默认给的是深色图标，这里显式改回来。
        ReaderTopBar.statusInk(this, !Palette.dark(this));
        if (topBar != null) ReaderTopBar.applyHeight(topBar, titleView, chapterLabel, statusBarHeight());
    }

    /**
     * 让阅读页用上用户想要的刷新率（1.14.3 起，1.14.4 改成可选）。
     *
     * <p>为什么需要这一句：Android 默认给普通 App 的窗口排 60Hz，
     * 即使屏幕本身是 120Hz。只有窗口自己声明偏好，系统才会考虑为它切档。
     *
     * <p>三种偏好（见 {@link Prefs#getRefreshRate()}）：
     * <ul>
     *   <li>{@code -1} 最高可用：取 {@code getSupportedModes()} 里刷新率最大的那档</li>
     *   <li>{@code 0} 跟随系统：两个字段都写 0，等于「本窗口没有偏好」</li>
     *   <li>{@code >0} 指定 Hz：取最接近该值的模式，设备没有就退到最接近的</li>
     * </ul>
     *
     * <p>两条路一起写，因为不同 ROM 认的不是同一条：
     * <ul>
     *   <li>{@code preferredRefreshRate}：API 21 就有，给个浮点期望值，
     *       由 WindowManager 挑最接近的显示模式。AOSP 认这个。</li>
     *   <li>{@code preferredDisplayModeId}：直接钉死显示模式 id。
     *       部分国产 ROM 对浮点期望值不敏感，但对模式 id 认账。</li>
     * </ul>
     *
     * <p>⚠️ 只作用于阅读页窗口，{@link #onPause()} 里会还原成「无偏好」——
     * 书架和其它 App 不该被我们一起拉上高刷，那是纯耗电。
     *
     * <p>⚠️ 请求不等于兑现。厂商的刷新率控制器可以拒绝（本机红魔就把
     * {@code appRequestRanges} 钉在 60），所以这里只负责「说清楚我想要什么」，
     * 不负责确认系统给了什么。
     */
    private void applyHighRefreshRate(boolean on) {
        // 这里原来有一句 `if (Build.VERSION.SDK_INT < 23) return;`，
        // 属于死代码：preferredDisplayModeId 是 API 23 引入的，
        // 而本项目 minSdk = 24，条件永远为假。删掉，免得后来的人
        // 以为这里还藏着一条低版本兼容分支。
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (!on) {
            lp.preferredRefreshRate = 0f;      // 0 = 没有偏好，交回系统决定
            lp.preferredDisplayModeId = 0;
            getWindow().setAttributes(lp);
            return;
        }
        final int want = Prefs.getRefreshRate();
        if (want == 0) {
            // 用户明确选择「跟随系统」：和离开阅读页时一样，什么都不声明。
            lp.preferredRefreshRate = 0f;
            lp.preferredDisplayModeId = 0;
            getWindow().setAttributes(lp);
            return;
        }
        float bestRate = 0f;
        int bestId = 0;
        try {
            android.view.Display d = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode[] modes = d.getSupportedModes();
            if (modes != null) {
                if (want < 0) {
                    // 最高可用：挑刷新率最大的那档
                    for (android.view.Display.Mode m : modes) {
                        if (m.getRefreshRate() > bestRate) {
                            bestRate = m.getRefreshRate();
                            bestId = m.getModeId();
                        }
                    }
                } else {
                    // 指定 Hz：挑离目标最近的那档（距离相同取更高的，宁可顺一点）
                    float bestDiff = Float.MAX_VALUE;
                    for (android.view.Display.Mode m : modes) {
                        float diff = Math.abs(m.getRefreshRate() - want);
                        if (diff < bestDiff - 0.01f
                                || (Math.abs(diff - bestDiff) <= 0.01f
                                    && m.getRefreshRate() > bestRate)) {
                            bestDiff = diff;
                            bestRate = m.getRefreshRate();
                            bestId = m.getModeId();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // 查不到模式就保持 0，下面会直接返回，不动窗口属性
        }
        if (bestRate <= 0f || bestId <= 0) return;
        lp.preferredRefreshRate = bestRate;
        lp.preferredDisplayModeId = bestId;
        getWindow().setAttributes(lp);
    }

    /** 系统状态栏高度（px）；取不到就退回 24dp */
    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            int h = getResources().getDimensionPixelSize(id);
            if (h > 0) return h;
        }
        return dp(24);
    }

    /**
     * 阅读器上下栏的配色与 inset（1.11.0 建，1.13.7 改为实色）。
     *
     * <p>⚠️ 1.13.7：用户要求去掉毛玻璃。这个方法原来负责「指认被采样的下层
     * {@link #pdfView}、给两块玻璃各配一个透明度」，现在没有采样也没有半透明，
     * 只剩两件事：
     * <ol>
     *   <li><b>固定墨色</b>：阅读页底色永远是黑（{@code pdf_root = @color/black}），
     *       栏内文字与图标恒为白（activity_pdf.xml 全是 {@code @color/white}），
     *       所以栏也必须永远是一块深色 —— 不能跟 App 日夜主题走。
     *       浅色主题下跟主题走的结果就是「白底白字」，工具栏整条消失
     *       （1.13.6 实测 ≈ (250,250,251)，那次只是把它压深成 88% 墨玻璃，
     *       这次连那 12% 的透明也一并去掉，见 {@link Glass#READER_BAR_SOLID}）。</li>
     *   <li><b>底栏给手势条让位</b>：见下面 1.12.7 那段。</li>
     * </ol>
     */
    private void setupGlassBars() {
        // ⚠️ 1.12.7 修：底栏要给系统手势条让位。
        //
        // 阅读器是 edge-to-edge（见 applyEdgeToEdge），底栏 bottom margin 是 0，
        ReaderBottomBar.applyInsets(bottomBar);
        ReaderTopBar.applySurface(topBar);
        ReaderTopBar.applySurface(bottomBar);
    }

    /**
     * 工具栏按钮统一挂按压反馈（1.11.1）。
     *
     * <p>用 {@link Anim#bindPress} 而不是每处自己写：它把「按下缩到 0.96（120ms）
     * / 松手弹回 1.0（220ms）」这一对节奏封在一处，十几个按钮不会各弹各的。
     * 回弹刻意比按下慢 100ms —— 手指离开后那点余韵是 iOS 手感的来源。
     *
     * <p>⚠️ 只挂真正的「按钮」。SeekBar（进度条）不挂：它自己就在处理拖动，
     * 再叠一层缩放会让拇指附近的画面跟着抖。
     */
    private void bindGlassPress() {
        Anim.bindPress(findViewById(R.id.btn_back));
        Anim.bindPress(findViewById(R.id.btn_menu));
    }

    /**
     * 单独控制**系统状态栏**的显隐（不动布局尺寸）。
     *
     * <p>配合 {@link #applyEdgeToEdge()}：窗口始终是满屏的，
     * 所以这里只是「那条区域画状态栏还是画内容」的区别，不会引起重排。
     */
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
                // 划一下能临时唤出，松手自动再收——阅读时不打断
                c.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            if (visible) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            else getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
    }

    /**
     * 单条栏的滑入/滑出。
     *
     * <p>幂等：已经在目标状态就什么都不做，所以可以放心重复调用。
     * 动画结束时会核对一次 {@link #barVisible}——防止「收起动画还没播完
     * 又被叫回来显示」时被错误地置成 GONE。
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
            // 曲线换成 iOS 那套「快起慢收 + 末尾微顿」（1.11.1）：
            // 原来的 DecelerateInterpolator 是标准减速，尾巴拖得均匀，
            // 看起来像滑动门；cubic-bezier(0.32,0.72,0,1) 在前 30% 路程就把
            // 大部分位移走完，最后一点点轻轻贴上去 —— 这是 iOS 面板收放的手感。
            bar.animate()
                    .translationY(0f)
                    .setDuration(Glass.DUR_SWITCH_MS)
                    .setInterpolator(Glass.appear())
                    .start();
            // 1.13.7：这里原来有个「等滑入动画结束再 refresh 玻璃」的 withEndAction
            // （1.11.4 修的那个「先暗后亮」）。现在栏是实色、没有采样，
            // 滑到哪一帧画出来都是同一个色，等动画结束这件事本身失去意义。
            // 一并删掉，也省掉每回收放一次多余的重绘。
        } else {
            if (bar.getVisibility() == View.GONE) return;
            bar.animate()
                    .translationY(dir * h)
                    .setDuration(180)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        if (!barVisible) {
                            bar.setVisibility(View.GONE);
                            bar.setTranslationY(0f);      // 复位，下次显示才不会从错位置滑
                        }
                    })
                    .start();
        }
    }

    private void toggleBars() {
        if (!chromeLock.isLocked()) setBarsVisible(!barVisible);
    }

    private int shownBottomBarHeight() {
        return barVisible ? Math.max(bottomBar.getHeight(), bottomBar.getMinimumHeight()) : 0;
    }

    private int floatPillMargin() { return shownBottomBarHeight() + dp(8); }

    private void updateReaderOverlayOffsets() {
        int top = barVisible ? topBar.getLayoutParams().height : 0;
        int bottom = shownBottomBarHeight();
        android.widget.FrameLayout.LayoutParams viewport =
                (android.widget.FrameLayout.LayoutParams) pdfView.getLayoutParams();
        if (viewport.topMargin != top || viewport.bottomMargin != bottom) {
            viewport.topMargin = top;
            viewport.bottomMargin = bottom;
            pdfView.setLayoutParams(viewport);
        }
        if (floatPill != null) {
            android.widget.FrameLayout.LayoutParams lp =
                    (android.widget.FrameLayout.LayoutParams) floatPill.getLayoutParams();
            int margin = floatPillMargin();
            if (lp.bottomMargin != margin) {
                lp.bottomMargin = margin;
                floatPill.setLayoutParams(lp);
            }
        }
    }

    /**
     * 显示/隐藏上下栏（连带系统状态栏一起收）。
     *
     * <p>显示时会自动排一次「几秒后收起」，所以调用方不用自己续期。
     * 带滑动动画：顶栏从上方滑出/收回、底栏从下方，比直接 GONE 柔和。
     */
    void setBarsVisible(boolean visible) {
        // Also guard non-touch callers (e.g. returning to the reader from the background).
        visible &= !chromeLock.isLocked();
        barVisible = visible;
        animateBar(topBar, visible, -1);
        animateBar(bottomBar, visible, 1);
        ReaderTopBar.positionProgress(overallProgress, visible ? statusBarHeight() : 0);
        updateReaderOverlayOffsets();
        // 内容已经铺满整屏了，这里只是决定「状态栏那条画什么」，不会引起重排
        setSystemBarVisible(visible);
        // ⚠️ 这里**不再**改状态栏颜色（1.11.2 修）。
        // 原来显示时刷 @color/primary、隐藏时刷 Color.BLACK：
        //   · 窗口是 edge-to-edge 的，状态栏那一条本来就是顶栏在画，
        //     往窗口上刷实色等于给顶栏盖了一块不透明板；
        //   · 而且 Color.BLACK 是在「栏隐藏」时刷的 —— 下次把栏叫回来时，
        //     顶栏从上方滑入的那一帧，状态栏底还是黑的，看起来就是
        //     「先黑一下，等系统栏自己重绘才变正常」。
        // 状态栏颜色统一在 applyEdgeToEdge() 里定成透明，之后不再动它。
        if (visible) scheduleAutoHide();
        else cancelAutoHide();
    }

    /**
     * 排一次自动收起。
     *
     * <p>每次调用都先撤掉旧的，等于「重新计时」——所以点屏幕中间召回工具栏后，
     * 是重新数几秒，而不是接着上一轮的剩余时间。
     *
     * <p>1.14.17 起，「碰一下工具栏」也算一次（见 {@link #dispatchTouchEvent}）：
     * 原来只有「叫出栏」和「关掉对话框」会排队，用户连点按钮时栏照样到点消失。
     */
    private void scheduleAutoHide() {
        ui.removeCallbacks(hideBarsTask);
        long ms = barAutoHideMs();
        if (barVisible && ms > 0) ui.postDelayed(hideBarsTask, ms);
    }

    private void cancelAutoHide() {
        ui.removeCallbacks(hideBarsTask);
    }

    /**
     * 对话框/菜单占着焦点时别自动收起。
     *
     * <p>弹出 AlertDialog 会让本页窗口失去焦点，关掉再拿回来——
     * 正好可以用它统一处理**所有**对话框，不用在每一处 show() 前后手动暂停/恢复。
     * 否则会出现「菜单看到一半，底下工具栏自己缩回去，关掉菜单少一半控件」。
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            if (chromeLock != null && chromeLock.isLocked()) setSystemBarVisible(false);
            else if (barVisible) scheduleAutoHide();
        } else {
            cancelAutoHide();
        }
    }

    /**
     * 碰上下栏就重新计时（1.14.17）。
     *
     * <p>🔴 原来的病：{@link #scheduleAutoHide()} 只在「把栏叫出来」和
     * 「对话框关掉」这两个时机排队，**用户点栏上的按钮不算**。于是 3 秒一到，
     * 你正连着点「下一页」，栏当着你的面缩回去 —— 手还在半空，控件没了。
     * 真机实测：连点两次没问题，第三次前栏就消失了。
     *
     * <p>为什么挂在这里而不是给每个按钮加监听：栏里有两行按钮 + 一条进度条
     * 十来个控件，逐个挂既啰嗦又容易漏；而 {@code dispatchTouchEvent} 是
     * 所有触摸的必经之路，判一次「落点在不在栏的范围内」就够了。
     * 用 {@code getLocationInWindow} 而不是 {@code getTop()}：栏是带动画
     * 上滑/下滑的，translationY 变化时只有前者跟着走。
     *
     * <p>只处理 {@code ACTION_DOWN}：一次手势续一次时，MOVE/UP 重复续期没有意义。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && barVisible
                && (ReaderBottomBar.containsY(topBar, ev.getY())
                        || ReaderBottomBar.containsY(bottomBar, ev.getY()))) {
            scheduleAutoHide();
        }
        return super.dispatchTouchEvent(ev);
    }

    private float[] jumpReturn;
    private android.app.AlertDialog volumeDialog;

    /** 在全屏大图预览器中查看指定漫画页（静态图与动图均支持放大与保存到手机）。 */
    void openComicPageViewer(int page) {
        if (!isComicDocument() || isFinishing() || isDestroyed() || chromeLock.isLocked()) return;
        if (pdfView.isAutoReading()) stopAutoReading();
        pdfView.requestComicPageBundle(page, bundle -> {
            if (isFinishing() || isDestroyed() || chromeLock.isLocked()) return;
            if (bundle == null || bundle.bytes == null || bundle.bytes.length == 0) {
                toast("当前页原图超过 16 MB 上限或无法读取");
                return;
            }
            pdfView.setAnimationPaused(true);
            ReaderImageViewer.show(this, bundle.name, () -> bundle.bytes, () -> {
                if (pdfView != null) pdfView.setAnimationPaused(false);
            });
        });
    }

    void showReaderGifs(int page, boolean showEmpty) {
        boolean comic = isComicDocument();
        pdfView.requestGifNames(page, names -> {
            if (isFinishing() || isDestroyed() || chromeLock.isLocked()) return;
            if (names == null || names.length == 0) {
                if (showEmpty) android.widget.Toast.makeText(this, comic
                        ? "当前页没有动图原图（支持 GIF / 动图 WebP）"
                        : "未找到动图附件（支持 GIF / 动图 WebP）。已转成静态图片的动图无法播放。",
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            if (pdfView.isAutoReading()) stopAutoReading();
            java.util.function.IntConsumer preview = index -> pdfView.requestGif(page, index, bytes -> {
                if (!isFinishing() && !isDestroyed() && !chromeLock.isLocked()) {
                    if (bytes == null) {
                        android.widget.Toast.makeText(this, comic
                                ? "当前动图无法播放或超过 16 MB 上限"
                                : "该附件不是有效动图（仅支持 GIF / 动图 WebP，且不超过 16 MB）",
                                android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String suggested = (index >= 0 && index < names.length) ? names[index] : null;
                    pdfView.setAnimationPaused(true);
                    ReaderImageViewer.show(this, suggested, () -> bytes, () -> {
                        if (pdfView != null) pdfView.setAnimationPaused(false);
                    });
                }
            });
            if (comic && names.length == 1) preview.accept(0);
            else AppDialogs.builder(this).setTitle(comic ? "动图原图" : "动图附件")
                    .setItems(names, (d, index) -> preview.accept(index)).setNegativeButton("取消", null).show();
        });
    }

    private void loadReaderChapters(int total) {
        updateReaderLocation(pdfView.getCurrentPage(), total);
        if (isComicDocument()) return;  // Image archives have one volume, not a reliable chapter index.
        final int request = chapterRequest;
        pdfView.requestOutline(entries -> {
            if (request != chapterRequest || isFinishing() || isDestroyed() || entries == null) return;
            for (PdfEngine.OutlineEntry entry : entries) {
                readerChapters.add(entry.page, entry.depth, entry.title, total);
            }
            updateReaderLocation(pdfView.getCurrentPage(), total);
        });
    }

    private void updateReaderLocation(int page, int total) {
        ReaderTopBar.setLocation(chapterLabel, readerChapters.location(page, total));
    }

    boolean isComicDocument() {
        return comicDocument;
    }

    // Capture the previous order before onLoaded writes the new last-open timestamp.
    private void prepareReadOrder(String p, int request) {
        String dir = new File(p).getParent();
        if (dir == null || isOurCacheCopy(p) || comicDocument || Prefs.getSortMode() != Prefs.SORT_READ) {
            readOrderDir = readOrderKey = null;
            readOrderSnapshot = null;
            openPreparedDocument(p);
            return;
        }
        if (dir.equals(readOrderDir) && readOrderSnapshot != null) {
            openPreparedDocument(p);
            return;
        }
        String savedKey = readOrderKey;
        new Thread(() -> {
            File cache = getCacheDir();
            java.util.ArrayList<String> snapshot = ReadOrderStore.load(cache, dir, savedKey);
            String key = savedKey;
            if (snapshot == null || !snapshot.contains(p)) {
                java.util.List<File> ordered = Util.listSiblingBooks(p, Prefs.SCOPE_PDF, Prefs.SORT_READ,
                        file -> !Prefs.isExcluded(file.getAbsolutePath(), Prefs.SCOPE_PDF));
                snapshot = new java.util.ArrayList<>(ordered.size());
                for (File file : ordered) snapshot.add(file.getAbsolutePath());
                key = ReadOrderStore.save(cache, dir, snapshot);
            }
            String resultKey = key;
            java.util.ArrayList<String> result = snapshot;
            runOnUiThread(() -> {
                if (request != openRequest || !p.equals(path) || isFinishing() || isDestroyed()) return;
                readOrderDir = dir;
                readOrderKey = resultKey;
                readOrderSnapshot = result;
                openPreparedDocument(p);
            });
        }, "pdf-read-order").start();
    }

    private static File adjacentVolume(String opened, boolean forward, boolean comic,
                                       java.util.List<String> snapshot) {
        if (!comic && Prefs.getSortMode() == Prefs.SORT_READ && snapshot != null && !snapshot.isEmpty()) {
            File candidate = Util.siblingFromSnapshot(snapshot, opened, forward,
                    file -> !Prefs.isExcluded(file.getAbsolutePath(), Prefs.SCOPE_PDF));
            if (candidate != null || snapshot.contains(new File(opened).getAbsolutePath())) return candidate;
        }
        return Util.siblingBook(opened, forward, comic ? Prefs.SCOPE_COMIC : Prefs.SCOPE_PDF);
    }

    private void openNextVolume() { requestVolume(true, false); }

    void confirmSiblingVolume(boolean forward) { requestVolume(forward, true); }

    private void cancelVolumeSearch() {
        ++volumeRequest;
        locatingVolume = false;
        if (locatingDialog != null) {
            locatingDialog.dismiss();
            locatingDialog = null;
        }
    }

    private void requestVolume(boolean forward, boolean confirm) {
        if (locatingVolume || readStartMs <= 0 || !progressWritable || !pdfView.isPositionReady()
                || isFinishing() || isDestroyed() || (volumeDialog != null && volumeDialog.isShowing())) return;
        if (isOurCacheCopy(path)) { toast("请从书库打开原文件后再切换同目录文件"); return; }
        int request = ++volumeRequest;
        locatingVolume = true;
        String opened = path;
        int page = pdfView.getCurrentPage();
        boolean comic = isComicDocument();
        java.util.List<String> snapshot = readOrderSnapshot;
        ui.postDelayed(() -> {
            if (request != volumeRequest || !locatingVolume || isFinishing() || isDestroyed()) return;
            locatingDialog = AppDialogs.builder(this).setMessage("正在查找同目录书籍…")
                    .setNegativeButton("取消", (d, w) -> cancelVolumeSearch())
                    .setOnCancelListener(d -> cancelVolumeSearch()).show();
        }, 350);
        new Thread(() -> {
            File candidate;
            boolean readable;
            try {
                candidate = adjacentVolume(opened, forward, comic, snapshot);
                readable = candidate == null || candidate.canRead();
            } catch (RuntimeException ignored) {
                candidate = null;
                readable = false;
            }
            File result = candidate;
            boolean ok = readable;
            runOnUiThread(() -> {
                if (request != volumeRequest || isFinishing() || isDestroyed()) return;
                cancelVolumeSearch();
                if (!opened.equals(path) || readStartMs <= 0 || !progressWritable
                        || (!confirm && pdfView.getCurrentPage() != page)) return;
                if (!ok) { toast("无法读取同目录书籍，请检查权限"); return; }
                offerVolume(opened, result, forward, confirm);
            });
        }, "reader-sibling").start();
    }

    private void offerVolume(String opened, File candidate, boolean forward, boolean confirm) {
        String direction = forward ? "下一卷" : "上一卷";
        if (candidate == null) {
            toast(confirm ? "没有" + direction : forward ? "已到最后一卷" : "已经是第一本了");
            return;
        }
        if (confirm) {
            volumeDialog = AppDialogs.builder(this).setTitle(direction).setMessage(candidate.getName())
                    .setPositiveButton("打开", (dialog, which) -> {
                        if (progressWritable && opened.equals(path)) switchVolume(candidate);
                    }).setNegativeButton("取消", null).show();
        } else if (Prefs.isAutoNext()) {
            if (!forward) toast("回到上一卷：" + candidate.getName());
            switchVolume(candidate);
        } else if (forward) {
            volumeDialog = ReaderDialogs.offerAutoNextVolume(this, candidate, () -> {
                if (readStartMs <= 0 || !progressWritable || isFinishing() || isDestroyed()
                        || !opened.equals(path)) return;
                Prefs.setAutoNext(true);
                switchVolume(candidate);
            });
        }
    }

    private void switchVolume(File candidate) {
        savePosition();
        settleReadSeconds();
        path = candidate.getAbsolutePath();
        pendingPassword = null;
        lowMemoryHintShown = false;
        openResolved(path);
    }

    void jumpWithReturn(int page) {
        if (!pdfView.isPositionReady() || page < 0 || page >= pdfView.getPageCount()) return;
        pdfView.setAutoReading(false);
        float[] before = pdfView.getPosition();
        boolean moved = (int) before[0] != page || before[1] > 0.001f;
        if (moved) jumpReturn = before;
        pdfView.goPage(page);
        refreshProgressUi();
        if (moved) showFloatPill("已跳至第 " + (page + 1) + " 页", "返回跳转前", this::returnFromJump, 5000);
    }

    boolean hasJumpReturn() { return jumpReturn != null; }

    void returnFromJump() {
        if (jumpReturn == null || !pdfView.isPositionReady()) return;
        float[] previous = jumpReturn;
        jumpReturn = null;
        hideFloatPill();
        pdfView.setAutoReading(false);
        pdfView.goPosition((int) previous[0], previous[1]);
        refreshProgressUi();
    }

    void searchPdfText() {
        if (android.os.Build.VERSION.SDK_INT < 35) {
            toast("正文搜索需要 Android 15 或更新版本");
            return;
        }
        if (path == null || isComicDocument() || !pdfView.isPositionReady()) return;
        pdfView.setAutoReading(false);
        final String opened = path, password = pendingPassword;
        ReaderSearch.ask(this, "搜索 PDF 正文", query -> ReaderSearch.run(this, query,
                () -> PdfTextSearch.find(opened, password, query), hit -> {
                    if (opened.equals(path)) jumpWithReturn(hit.chapter);
                }));
    }

    private void showMenu() { ReaderDialogs.showMenu(this); }

    /**
     * 目录（大纲）跳转（1.14.10 / M6）。
     *
     * <p>为什么值得有：这是「PDF 工具」和「PDF 阅读器」最直观的差距——
     * 一本带章节的 PDF 打不开目录，用户只能靠翻页找位置。
     *
     * <p>为什么用单列 + 缩进而不是折叠树：手机上目录通常只有十几到几十条，
     * 折叠多一层操作、少一层信息；缩进 + 滚动反而更快命中。
     *
     * <p>没有目标页的条目（page < 0）照样显示但置灰不可点：让用户知道
     * 「这书有这一章，只是这本 PDF 没写页码」比整条藏起来诚实。
     */
    /**
     * 「自动」按钮的控制面板（与小说阅读器同一套，本次从 NovelActivity 搬过来）。
     *
     * <p>面板里一次给全：四档速度、定时停止、开始 / 暂停。原来的按钮只管
     * toggle，调速得再进「⋮ → 自动阅读速度」，而跑起来之后按钮写着「暂停」，
     * 点它只会停——想调速的人第一步就点错。
     *
     * <p>标题按当前模式换：纵向叫「自动滚动速度」，横向（含漫画默认）叫
     * 「自动翻页速度」。⚠️ 标题里不换行，AlertDialog 的标题只占一行。
     */
    private void showAutoControls() {
        if (pdfView == null) return;
        if (pdfView.getPageCount() <= 0) {
            toast("页面还没准备好");
            return;
        }
        // 面板打开期间别让上下栏自己收走：按钮就在底栏上，收走了看着像闪一下
        ui.removeCallbacks(hideBarsTask);
        String title = (pdfView.isVertical() ? "自动滚动速度" : "自动翻页速度")
                + (autoSleepMinutes > 0 ? " · " + autoSleepMinutes + " 分钟定时" : "");
        AlertDialog.Builder controls = AppDialogs.builder(this)
                .setTitle(title)
                .setSingleChoiceItems(AUTO_SPEED_LABELS, Prefs.getAutoReadSpeed(), (d, which) -> {
                    // 选档即生效：跑着的时候 PdfView 会按新档重排下一拍
                    Prefs.setAutoReadSpeed(which);
                    pdfView.setAutoReadSpeed(which);
                })
                .setNegativeButton("关闭", null)
                .setNeutralButton("定时停止", (d, w) -> pickAutoSleepTimer());
        if (pdfView.isAutoReading()) {
            controls.setPositiveButton("暂停自动阅读", (d, w) -> stopAutoReading());
        } else {
            controls.setPositiveButton("开始自动阅读", (d, w) -> startAutoReading());
        }
        controls.show().setOnDismissListener(d -> {
            if (barVisible) scheduleAutoHide();
        });
    }

    /** 定时停止：选项与小说阅读器一致，选完回到控制面板 */
    private void pickAutoSleepTimer() {
        ui.removeCallbacks(hideBarsTask);
        int[] minutes = {0, 1, 5, 10, 20, 30, 60};
        String[] labels = {"不定时", "1 分钟", "5 分钟", "10 分钟", "20 分钟", "30 分钟", "60 分钟"};
        int selected = 0;
        for (int i = 0; i < minutes.length; i++) {
            if (minutes[i] == autoSleepMinutes) selected = i;
        }
        AppDialogs.builder(this).setTitle("定时停止自动阅读")
                .setSingleChoiceItems(labels, selected, (d, index) -> {
                    autoSleepMinutes = minutes[index];
                    armAutoSleep();
                    d.dismiss();
                    showAutoControls();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 重新计时；停着的时候只记下分钟数，等真正开始再 arm */
    private void armAutoSleep() {
        ui.removeCallbacks(autoSleepStop);
        if (autoSleepMinutes > 0 && pdfView != null && pdfView.isAutoReading()) {
            ui.postDelayed(autoSleepStop, autoSleepMinutes * 60_000L);
        }
    }

    private void startAutoReading() {
        // 同步一次档位：设置页 / 旧面板改过之后不用重启 Activity
        pdfView.setAutoReadSpeed(Prefs.getAutoReadSpeed());
        pdfView.setAutoReading(true);
        if (!pdfView.isAutoReading()) {
            toast("页面还没准备好");
            return;
        }
        armAutoSleep();
    }

    private void stopAutoReading() {
        ui.removeCallbacks(autoSleepStop);
        if (pdfView != null && pdfView.isAutoReading()) pdfView.setAutoReading(false);
    }

    // 「音量键翻页」1.14.5 已移除（连同 Prefs 里的 volume 键与设置页那一行）。
    //
    // 移除的原因是它跟系统音量条抢同一组按键：在 onKeyDown 里 return true
    // 只能让 Activity 自己不再处理，系统音量条走 AudioService 那条路，
    // 该弹还是弹。想在应用层干净屏蔽，得申请音频焦点并接管音量流——
    // 那是拿阅读器的职责去管系统音量，越界。翻页本来就有横向滑动、
    // 底栏按钮、进度条、总览、跳页五条路，不缺这一条。
    //
    // ⚠️ 连 onKeyDown 这个 override 一起删掉了：留着空壳等于给后来的人
    // 一个"这里应该处理按键"的假线索。

    /**
     * 记下「重建时该打开哪一本」（1.12.7）。
     *
     * <p>为什么需要：除了 {@link #EXTRA_PATH} 里那本「进来时的书」，
     * 用户还可能被「自动接下一卷」带到第 3 卷。系统回收进程后重建，
     * Intent 仍是原始那次 —— 只认它就会跳回第 1 卷（README 1.10.1 的账）。
     *
     * <p>为什么只存 path、不存页码：页码/页内比例在 {@link #onPause} 的
     * savePosition() 里已经按书写进 Prefs 了，openResolved() 会读回来并
     * 走 setPendingRestore 摆位。这里再存一份页码，就等于给位置恢复
     * 开了第二条通路 —— 两套逻辑打架是 1.9.8 那轮踩过的坑。
     */
    /**
     * 系统内存紧张时主动交还位图缓存（1.14.10 / M2）。
     *
     * <p>为什么要在 Activity 上实现：{@code ComponentCallbacks2} 是接收
     * onTrimMemory 的标准入口，注册在 Activity 上就跟随它的生命周期，
     * 不用在 Application 里维护一个全局单例。
     *
     * <p>与 onLowMemory 的关系：后者是 API 14 的老回调，只在「已经快没内存」
     * 时触发；onTrimMemory 分等级、能更早介入，所以主逻辑放这里，
     * onLowMemory 直接转调同一个出口。
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (pdfView != null) {
            // 返回值只用于调试：真的释放了才值得打日志
            pdfView.trimMemory(level);
        }
        // 缩略图总览与书架缩略图缓存一并交还
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            PageThumbStore.trimMemory(level);
            ThumbLoader.trimMemory(level);
            VideoThumbnails.trimMemory(level);
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        chromeLock.save(out);
        if (path != null) out.putString(STATE_PATH, path);
        if (readOrderKey != null) out.putString(STATE_READ_ORDER_KEY, readOrderKey);
    }

    @Override
    protected void onDestroy() {
        ++openRequest;
        cancelVolumeSearch();
        if (volumeDialog != null) volumeDialog.dismiss();
        // 漏网之鱼兜底（1.13.0 每日统计）：正常退出都会经过 onPause，
        // 但「进程被系统直接回收」「Activity 被 finish 时 onPause 已被
        // 上层提前吃掉」这类情况下，最后一段时长会整段丢掉。
        // settleReadSeconds() 自带 readStartMs 归零，重复调不会记两遍。
        if (readStartMs > 0) settleReadSeconds();
        // 提示条挂在 ui Handler 上，退出前把待执行的收起与延迟回调一并撤掉
        cancelFloatPillHide();
        ui.removeCallbacksAndMessages(null);
        // 缩略图总览的引擎要显式关，否则这本 PDF 的 mmap 会一直挂着
        if (thumbs != null) {
            thumbs.close();
            thumbs = null;
        }
        if (pdfView != null) pdfView.close();
        // ⚠️ 清掉自己拷出来的临时副本（1.9.1）：
        // 这是外部打开时我们制造的垃圾，不删会一直堆在 cacheDir 里。
        // 只删「我们自己拷的那一个」，绝不碰用户原文件。
        if (tempCopy != null) {
            Util.deleteQuietly(tempCopy);
            tempCopy = null;
        }
        super.onDestroy();
    }
}
