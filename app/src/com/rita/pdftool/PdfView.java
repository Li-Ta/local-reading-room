package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
// 引擎通过 PdfEngine 抽象，具体用 Rust(hayro) 还是系统 PdfRenderer 由它决定
import android.graphics.pdf.PdfRenderer;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * PDF 渲染视图（性能优化版 v2）
 *
 * ⚠️ 重要约束：两个 PDF 引擎（Rust hayro / 系统 PdfRenderer）都不是线程安全的。
 *    所有引擎调用必须集中在同一个线程（本类的 pdf-render 线程）。
 *    本类用单一的渲染线程承载全部 PDF 访问，主线程只读取位图缓存。
 *
 * 优化点：
 *  1. 页宽高比缓存（由渲染线程读取），绘制时不再 openPage
 *  2. 二分查找可见页区间，每帧只处理 2~3 页
 *  3. 多页位图 LRU 缓存
 *  4. 渲染线程 + 任务队列（串行访问引擎）
 *  5. OverScroller 惯性滚动
 *  6. 复用 Paint / Rect / RectF
 */
public class PdfView extends View {

    public interface Listener {
        void onPageChanged(int page, int total);
        void onLoaded(int total);
        void onError(String msg);
        /** 缩放倍数变化（双击、双指、复位都会回调）。默认空实现，老调用方不用改 */
        default void onZoomChanged(float scale) { }
        /**
         * 点了屏幕中间（既不是上一页也不是下一页的那块）。
         * 阅读页用它把上下栏召回来。
         *
         * <p>之所以用「确认单击」而不是「单击抬起」：后者在双击的第一下就会触发，
         * 双击缩放时会把工具栏闪出来一下。确认单击要等过双击判定窗口（约 300ms），
         * 代价是召出工具栏略有延迟，但不会误触发。
         */
        default void onCenterTap() { }

        /**
         * 文档是加密的、需要密码（1.9.2）。
         *
         * <p>调用方应弹输入框，拿到密码后调 {@code open(path, password)} 重试。
         * 默认空实现，老调用方不用改。
         */
        default void onNeedPassword() { }

        /**
         * 某页连续两次分配位图失败（低内存兜底，1.24.18）。
         *
         * <p>只在「某页真的渲不出来」时触发一次��之后的页再次失败会再报，
         * 调用方自己做去重）。阅读页用它提示「可以切到省内存档」。
         *
         * <p>⚠️ 收到这个回调**不要**自己去改 {@code Prefs.setRenderQuality}：
         * 渲染质量是用户设置，静默改掉会让下次打开时观感莫名其妙变差。
         * 提示、让用户自己决定。
         *
         * @param failedCount 当前文档累计失败页数
         */
        default void onLowMemory(int failedCount) { }

        /**
         * 用户试图越过最后一页继续往后翻（1.9.7「读完自动接下一卷」）。
         *
         * <p>触发点有三个，都收敛到这一个回调：
         * <ul>
         *   <li>横向模式：滑到末页后再往后滑（onFling / settleHorizontal）</li>
         *   <li>纵向模式：向上滑到卷末，包括松手后的惯性滚动</li>
         *   <li>底栏「下一页」按钮停在末页时再点</li>
         * </ul>
         *
         * <p>横向翻页显示完末页后，下一次向前翻页才触发。纵向以实际滚动位置为准。
         *
         * <p>调用方决定要不要真的接下一本（看设置、看有没有下一本）。
         * 默认空实现，老调用方不用改。
         */
        default void onReachEnd() { }

        /**
         * 用户在第一页还想往前翻（1.9.7，配合 {@link #onReachEnd()}）。
         * 用于「回到上一卷最后一页」的场景。
         */
        default void onReachStart() { }

        /**
         * 第一页的像素**真的画出来了**（1.11.3）。
         *
         * <p>为什么需要它：{@link #onLoaded(int)} 只代表「文档对象打开了、页数知道了」，
         * 此刻渲染线程连第一页都还没开始解，屏幕上是一整片 {@code bgPaint} 黑底。
         * 谁在这时候去拿画面做界面装饰，拿到的就是纯黑。
         *
         * <p>⚠️ 1.13.7 去掉毛玻璃后，宿主已经不再用它重采样了
         * （{@code PdfActivity} 里那条时序链整条删掉），但回调本身保留 ——
         * 它是「屏幕上有画面了」的客观信号，以后要用还有。
         *
         * <p>触发点：第一页位图进 LRU 缓存并 {@code invalidate()} 之**后**，
         * 每份文档只回调一次。换文档（自动接下一卷、重新打开）会重新计数，
         * 所以第二本书也会再报一次。
         *
         * <p>默认空实现，老调用方不用改。
         */
        default void onFirstPageReady() { }

        /**
         * 长按了页面（1.13.4）。
         *
         * <p>为什么要加：加书签原来必须走底栏「书签」按钮 → 弹面板 →「在此处加书签」，
         * 三步；而长按是漫画阅读器里最自然的「我想在这一页做个记号」。
         *
         * <p>{@code page} 用的是 {@link #getPosition()} 的基准（视口顶部所在页），
         * 跟「加书签」存进度用的是同一套，两处不会错页。
         *
         * <p>⚠️ 只在**没在缩放/拖拽**时回调：长按拖动看图时不该弹加书签框。
         * 默认空实现，老调用方不用改。
         */
        default void onLongPressPage(int page, float ratio) { }

        /**
         * 自动阅读的开关状态变了（1.14.0）。
         *
         * <p>三种来源都会回调：用户按按钮开/关、手一碰屏幕被打断、
         * 读到本卷末尾自己停下。宿主只负责刷新按钮文字，不用自己猜状态。
         *
         * <p>默认空实现，老调用方不用改。
         */
        default void onAutoReadChanged(boolean running) { }

        /**
         * 自动阅读读到卷末，由宿主决定是否接下一卷。
         */
        default void onAutoReadFinished() { }
    }

    private static final float DEFAULT_RATIO = 1.414f;   // A4 兜底比例

    /**
     * 页间距档位对应的比例（1.14.12 / E6）。
     *
     * <p>索引与 {@code Prefs.getPageGap()} 的档位一一对应。
     * 默认档（1）= 0.02f，就是原来写死的值——**升级不改观感**。
     *
     * <p>为什么用「视口宽度的百分比」而不是固定 dp：间距要跟着屏幕宽度走，
     * 同一本书在手机和平板上看起来才是一致的疏密。
     */
    private static final float[] GAP_RATIO = {0f, 0.02f, 0.05f, 0.09f};

    /** 当前页间距比例（按偏好档位取） */
    private float gapRatio() {
        int q = Prefs.getPageGap();
        if (q < 0 || q >= GAP_RATIO.length) q = 1;
        return GAP_RATIO[q];
    }

    /**
     * 渲染质量档位对应的「位图宽度相对视口的上限倍数」（1.14.12 / F7）。
     *
     * <p>索引与 {@code Prefs.getRenderQuality()} 对应：
     * <ul>
     *   <li>0 省内存 —— 1.5 倍（原来固定 2400 上限在 1080 屏上约等于 2.2 倍，
     *       这里更保守，给老机器留余量）；</li>
     *   <li>1 标准（默认）—— 2.2 倍，**等价于 1.14.11 的观感**；</li>
     *   <li>2 高清 —— 4 倍（E1 修复后的行为：按视口真实需求取，
     *       再受设备位图上限与像素预算约束）。</li>
     * </ul>
     */
    private static final float[] QUALITY_MAX_SCALE = {1.5f, 2.2f, 4f};

    /** 当前质量档位允许的位图宽上限倍数 */
    private float qualityMaxScale() {
        int q = Prefs.getRenderQuality();
        if (q < 0 || q >= QUALITY_MAX_SCALE.length) q = 1;
        return QUALITY_MAX_SCALE[q];
    }

    /**
     * 质量档位对应的预取页数增量（1.14.12 / F7）。
     *
     * <p>省内存档少预取（少占缓存、少占 CPU），高清档多预取（翻页更少等待）。
     */
    private static final int[] QUALITY_PREFETCH_EXTRA = {-1, 0, 2};

    private int qualityPrefetchExtra() {
        int q = Prefs.getRenderQuality();
        if (q < 0 || q >= QUALITY_PREFETCH_EXTRA.length) q = 1;
        return QUALITY_PREFETCH_EXTRA[q];
    }

    /**
     * 设备能渲染的最大位图宽/高（1.14.11 / L11）。
     *
     * <p>来自 {@code Canvas.getMaximumBitmapWidth()}，它反映的是底层 Skia 的
     * 实际限制（老 GPU 常见 4096）。取不到时退回 4096 —— 这个值在 API 24 起的
     * 设备上不会误伤（现代设备普遍 ≥ 4096），而能挡住「创建得出来、画不出来」的坑。
     */
    private volatile int maxBitmapW = 4096;
    private volatile int maxBitmapH = 4096;
    private boolean maxBitmapMeasured;

    private int canvasMaxBitmapWidth() { return maxBitmapW; }

    private int canvasMaxBitmapHeight() { return maxBitmapH; }
    /** 单页位图像素上限（长条漫画页可达 1:13，不限会 OOM） */
    private static final long MAX_PAGE_PIXELS = 9_000_000L;

    /** drawHorizontal 的绘制顺序：左右邻页先画，当前页最后画（压在上面） */
    private static final int[] DRAW_ORDER = {-1, 1, 0};

    /**
     * 主线程 Handler，给渲染线程回投结果用。
     *
     * <p>⚠️ 不用 {@code View.post()}：它在视图未 attach 时会把任务压进
     * HandlerActionQueue 而不执行，导致「位图已渲好但永远进不了缓存、
     * inFlight 也永远摘不掉」→ onDraw 每帧重排同一页（实测加密 PDF 撞上
     * 这条，261 次/几秒）。用显式 Handler 没有 attach 依赖。
     */
    private static final android.os.Handler MAIN_HANDLER =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /** 占位块上的页码字色、HUD 底色——onDraw 每帧用，别每帧 parse */
    private static final int COLOR_PLACEHOLDER_TEXT = 0x55FFFFFF;
    /** 渲染失败页的提示色（1.14.12 / E4）：偏暖的暗黄，与普通占位区分 */
    private static final int COLOR_FAILED_TEXT = 0x99FFB74D;
    private static final int COLOR_HUD_BG = 0xB0000000;

    // ---------- 自动阅读（1.14.0，1.14.1 平滑化）----------

    /**
     * 纵向连续滚动的速度（dp/秒），下标 = 档位 0..3。
     *
     * <p>换算基准：一屏高约 826dp（1116×2480 的手机）。
     * 当前四档 ≈ 22 / 10 / 6.4 / 4.2 秒一屏。
     *
     * <p>⚠️ 上调过三轮：
     * <ul>
     *   <li>1.14.0 原始值 {15, 30, 55, 90}，正常档 26 秒一屏</li>
     *   <li>1.14.1 上调到 {22, 48, 80, 130}，真机仍反馈「有点慢」</li>
     *   <li>1.14.2 上调到 {30, 65, 105, 160}，真机反馈「还是慢了一点」</li>
     *   <li>1.14.3 上调到 {38, 82, 130, 195}。正常档一屏 10 秒 —— 这是「一眼扫完
     *       一屏、眼睛刚好有点余裕」的节奏。再快（低于 4 秒一屏）就开始追不上
     *       字了，所以最快档停在 195。</li>
     * </ul>
     */
    private static final float[] AUTO_SCROLL_DP = {38f, 82f, 130f, 195f};

    /**
     * 横向自动翻页的每页停留（毫秒），下标 = 档位 0..3。
     *
     * <p>横向是"一眼一页"的漫画读法，没有滚动过程，只能按停留时间给节奏。
     * 1.14.3 再收一档（1.14.2 是 {6500, 4200, 2800, 1800}）。
     */
    private static final long[] AUTO_PAGE_DWELL = {5500L, 3600L, 2400L, 1500L};

    /** 当前档位的纵向滚动速度（dp/秒） */
    private float autoScrollDpPerSec() {
        int i = Math.max(0, Math.min(AUTO_SCROLL_DP.length - 1, autoSpeed));
        return AUTO_SCROLL_DP[i];
    }

    /** 当前档位的横向翻页停留（毫秒） */
    private long autoPageDwellMs() {
        int i = Math.max(0, Math.min(AUTO_PAGE_DWELL.length - 1, autoSpeed));
        return AUTO_PAGE_DWELL[i];
    }

    // ---------- PDF 状态 ----------
    /**
     * 当前文档引擎。
     *
     * <p>⚠️ 1.14.11（H2）起加 volatile：引擎现在**在渲染线程上创建**
     * （open → submitTask → PdfEngine.open），主线程随后要读它做判断。
     * 没有 volatile，主线程可能读到 null、或读到已 close 的旧实例。
     */
    private volatile PdfEngine engine;
    private volatile int pageCount = 0;

    /** 正在打开文档（1.14.11 / H2）：挡住「再打开一本」与「读位置」 */
    private volatile boolean opening = false;

    /**
     * 「打开请求」的序号（1.14.11 / H2）。
     *
     * <p>⚠️ **不能用 renderGen 代替**：PdfActivity.openResolved 的顺序是
     * setPendingRestore → open() → applyPerDocumentPrefs()，
     * 而 setVertical 在「这本书的模式与当前不同」时会调 beginJump()，
     * 让 renderGen 自增。若拿它当打开请求的身份，这个自增会把刚发起的打开
     * 判成过期、结果被丢弃 —— 表现是「切过模式的书第二次打开空白」。
     */
    private volatile int openSeq = 0;
    // Guarded by taskLock. The worker owns an opened engine until the UI claims it.
    private PdfEngine pendingOpenedEngine;


    // ---------- 排版 ----------
    /**
     * 每页高宽比。**主线程写**（open 里建数组、比例任务 post 里赋值），
     * **渲染线程读**（renderPageBitmap 拿它算位图高度）。
     * 加 volatile 是为了让「写完立刻能被渲染线程看到」有明确保证，
     * 不依赖锁的边缘效应（审计提出：原来靠 happens-before 侥幸成立，
     * 万一读到 null 会在渲染线程抛 NPE，还会被 renderLoop 的
     * catch (Throwable ignored) 吞掉，表现为「某一页不渲」这种极难查的现象）。
     */
    private volatile float[] pageRatios;
    float[] pageTops;
    private float[] pageHeights;
    float contentH = 0f;
    private float gapPx = 0f;
    private volatile boolean layoutReady = false;
    /** 真实页比例是否已就绪；未就绪前不渲染，避免用占位比例产出报废位图 */
    private volatile boolean ratiosReady = false;

    // ---------- 视图状态 ----------
    int current = 0;
    volatile float scale = 1f;
    float scrollY = 0f;
    float pageScrollX = 0f;
    /**
     * 横向模式放大后的**页内平移量**（像素，负 = 内容往左移）。
     *
     * <p>与 {@link #pageScrollX} 的区别（别混）：
     * <ul>
     *   <li>{@code pageScrollX} 是「翻页手势」的位移，松手会被
     *       settleHorizontal() 吸附归零 —— 它服务于**换页**。</li>
     *   <li>{@code panX} 是放大之后的「看页面另一块」，松手**不归零**，
     *       只被 clamp 在页面宽度范围内 —— 它服务于**阅读**。</li>
     * </ul>
     * 1.9.2 之前根本没有 panX，所以横向放大后只能看中间那块。
     */
    float panX = 0f;
    boolean vertical = true;
    private boolean dark = false;
    /** 夜间反色（1.13.4）：把页面位图灰度反相，与「深色阅读背景」是两件事 */
    private volatile boolean nightInvert = false;
    /** 自动裁白边开关（由 PdfActivity 从 Prefs 同步进来） */
    private volatile boolean autoCrop = false;
    /** 横向翻页从右往左（日式漫画习惯） */
    volatile boolean rtlPage = false;
    /** 每页裁边结果（null 值表示「检测过但整页无内容」），渲染线程写、主线程读 */
    private final java.util.concurrent.ConcurrentHashMap<Integer, AutoCrop.Rect> cropCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * 待恢复的阅读位置 {页码, 页内比例}。
     *
     * <p>不能在 {@link #open} 里直接跳——那时 pageRatios 还是占位值 1.414，
     * 算出来的 scrollY 是错的。这里先存下来，等真实比例就绪
     * （{@link #submitRatioTask} 的回调）再一次性摆好。
     */
    private float[] pendingRestore;
    private float[] nextRestore;
    private String openedPath;

    // ---------- 位图缓存 ----------
    private volatile LruCache<Integer, Bitmap> cache;

    // ---------- 渲染线程 ----------
    private Thread renderThread;
    private volatile boolean renderRunning = false;
    /** 收尾队列独立于可取消的任务。只有创建引擎的工作线程执行 close。 */
    private final ArrayDeque<PdfEngine> retiredEngines = new ArrayDeque<>();
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    /** 待渲染的页：按「离视口多远」排序 */
    /**
     * 渲染任务队列（1.14.11 / L3：抽成 RenderQueue 纯类，可被 PC 侧测试直接调用）。
     * 锁仍在外面（taskLock），见 RenderQueue 类注释里关于「为什么不自己加锁」的说明。
     */
    private final RenderQueue pageJobs = new RenderQueue();
    /** 页码 → 队列里的那个 job（重新请求时要把它捞出来更新距离） */
    // jobByPage 已并入 RenderQueue（按页索引去重），不再单独维护
    /**
     * 「正在渲 + 已渲好但还没进缓存」的页。
     *
     * <p>为什么需要：位图现在不是渲完立刻入缓存，而是先 post 回主线程、
     * 等排版更新完再入（见 {@link #runRenderJob}）。这段空窗期里
     * {@code cache.get()} 还是 null，若不加这个集合，同一页会被重复排队渲染。
     */
    private final Set<Integer> inFlight = new HashSet<>();

    /**
     * 渲染**失败过**的页（1.14.9 加）。
     *
     * <p>为什么必须有这个集合：{@link #runRenderJob} 里 `renderPageBitmap` 返回 null
     * 时直接 return，`finally` 会把该页从 {@link #inFlight} 摘掉。而下一帧
     * {@code onDraw} → {@code enqueueRender} 看到的仍是「缓存里没有、也没在渲」，
     * 于是**重新排队、再失败、再摘掉**——无限循环。
     *
     * <p>什么页会这样：加密 PDF 里解不开的那几页、MediaBox 畸形（宽 0 或负数）
     * 的页、单页元素多到 hayro 抛异常的页。表现是「一直转圈 / 一直占位块」，
     * 用户看不出问题，后台每帧都在重渲同一页 —— 纯耗电和发热。
     *
     * <p>**不是永久放弃**：{@link #clearFailedPages()} 会在「缩放级别变化」和
     * 「换文档」时清空。缩放变了像素尺寸就变了，之前失败的页可能只是那一档
     * 分辨率下分配不到内存，值得再给一次机会。
     */
    private final Set<Integer> failedPages = new HashSet<>();
    /** 记住失败时的缩放级别，缩放变了才重试（见 clearFailedPages） */
    private float failedAtScale = -1f;

    /**
     * 免掉已经失败过的页。
     *
     * <p>只有真的失败过才同步进集合（绝大多数文档一次都不会进来，
     * 所以这里不需要额外优化）。
     *
     * <p>1.24.18：连 OOM 时**上报一次**给宿主（{@link Listener#onLowMemory}），
     * 让 Activity 能提示「可以降到省内存档」。这里只负责报事实，
     * **不改用户的渲染质量设置** —— 设置是用户的，静默改掉比不变还糟。
     */
    private void markRenderFailed(int index, int gen) {
        int failedCount;
        synchronized (taskLock) {
            if (!renderRunning || gen != renderGen) return;
            failedPages.add(index);
            failedAtScale = scale;
            failedCount = failedPages.size();
        }
        final int count = failedCount;
        MAIN_HANDLER.post(() -> {
            if (gen != renderGen) return;
            Listener l = listener;
            if (l != null) {
                try {
                    l.onLowMemory(count);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /**
     * 清空失败名单。
     *
     * <p>调用时机：换文档（{@link #open} / {@link #close}）、缩放级别变化。
     * 后者有意义——同一页在 1.0 倍下 OOM，不代表 3.0 倍下也必然 OOM，
     * 更可能是那一档的位图尺寸正好踩到分配边界。
     */
    private void clearFailedPages() {
        synchronized (taskLock) {
            if (failedPages.isEmpty()) return;
            if (Debug.ON) Debug.log("clearFailedPages: 放行 " + failedPages.size() + " 页重试");
            failedPages.clear();
            failedAtScale = -1f;
        }
    }

    /**
     * 缩放级别变化时放行失败页。
     *
     * <p>只判「有没有失败过」+「scale 是否变了」，都没发生就是一次读取 + 比较，
     * 放在 setScale 末尾不影响手势流畅度。
     */
    void maybeRetryFailedOnScaleChange() {
        boolean stale;
        synchronized (taskLock) {
            stale = !failedPages.isEmpty() && Math.abs(scale - failedAtScale) > 0.001f;
        }
        if (stale) clearFailedPages();
    }

    /**
     * 渲染代际。每次「跳转」（翻页、跳页、拖进度条、换文档）都 +1，
     * 队列里属于旧代际的任务直接丢弃。
     *
     * <p>为什么需要：拖进度条时你滑过的每一页都会被排队。停下来的那一页
     * 如果排在队尾，就得等前面二十几页渲完——这正是「拖完黑屏、要等一会」的主因。
     * 有了代际，过路页的任务瞬间作废。
     *
     * <p>⚠️ 这个字段是**主线程在 beginJump() 里自增**（锁内），
     * 而**渲染线程在 runRenderJob / renderLoop 里读**（锁外）。
     * 加 volatile 让「+1 之后渲染线程立刻能看到」有硬保证——
     * 否则可能读到过期值，把已作废的页渲完并塞进缓存（多一次无用渲染，
     * 偶发一帧旧图）。审计指出原来只靠锁的边缘效应侥幸成立。
     */
    private volatile int renderGen = 0;

    /**
     * 拖动定位期间抑制渲染。
     *
     * <p>此时屏幕上快速闪过的是过路页，渲一张要一两百毫秒，渲完立刻被划走——
     * 纯属浪费，还占着渲染线程，让你真正想看的那一页排不上队。
     */
    private volatile boolean suppressRender = false;

    /**
     * 抑制渲染期间，只放行这一页。
     *
     * <p>拖动定位时大多数页都是过路页（渲了立刻被划走），但**用户停下来的那一页**是
     * 真正要看的。光靠松手后再渲会有一段黑屏——长条页一张要 300ms 左右。
     *
     * <p>做法：拖动过程中若手指停顿 {@link #TARGET_SETTLE_MS} 毫秒不动，
     * 就把那一页设为「放行页」并提前渲上。等你松手时它往往已经好了，
     * 黑屏期基本消失。过路页照旧一个都不渲。
     */
    private volatile int suppressAllowPage = -1;

    /** 拖动停多久算「停下来了」，可以提前渲目标页 */
    private static final int TARGET_SETTLE_MS = 150;

    /** 待执行的「提前渲目标页」任务（手指继续动就取消重排） */
    private Runnable pendingTargetJob = null;


    private final Object taskLock = new Object();

    // RenderJob 内部类已抽到 RenderQueue.Job（1.14.11 / L3）：
    // 排序/重排/超距丢弃那套语义与 PC 侧测试共用同一份实现。

    // ---------- 手势 ----------
    ScaleGestureDetector scaleDetector;
    GestureDetector gestureDetector;
    OverScroller scroller;
    Listener listener;

    // ---------- 复用对象 ----------
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint animBgPaint = new Paint();
    private final Paint gifBadge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.util.SparseIntArray comicAnimTypes = new android.util.SparseIntArray();
    private final java.util.Set<Integer> pendingComicAnims = new java.util.HashSet<>();
    private static final int MAX_ACTIVE_ANIMATED = 4;
    private static final int MAX_ANIMATED_PAGES = 6;
    private volatile boolean comicAnimAutoPlay = true;
    private boolean animationPaused = false;
    private final java.util.HashMap<Integer, android.graphics.drawable.Drawable> animatedPages =
            new java.util.HashMap<>();
    private final android.util.SparseLongArray animatedTouchSeq = new android.util.SparseLongArray();
    private long animatedFrameSeq = 0L;
    private final java.util.Set<Integer> pendingAnimatedPages = new java.util.HashSet<>();
    private final java.util.Set<Integer> failedAnimatedPages = new java.util.HashSet<>();
    private final android.util.SparseBooleanArray visibleAnimatedPages = new android.util.SparseBooleanArray();
    private final android.util.SparseIntArray visibleAnimDist = new android.util.SparseIntArray();
    private boolean syncAnimatedScheduled = false;
    private final Runnable syncAnimatedTask = () -> {
        syncAnimatedScheduled = false;
        syncAnimatedPlayback();
    };
    private final Paint bgPaint = new Paint();
    private final Paint hudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint phPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 渲染失败页的底色（1.14.12 / E4）：复用一个 Paint，避免每帧 new */
    private final Paint phPaintFailed = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint phPaint2 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final RectF phRect = new RectF();
    private final RectF hudRect = new RectF();

    float downY;
    boolean moved;
    boolean flinging;
    private boolean continueFromVerticalSwipe;
    private boolean warned = false;
    private boolean drewOnce = false;

    // ---------- 自动阅读（1.14.0，1.14.1 平滑化）----------
    //
    // 设计要点（都是踩过的坑逼出来的）：
    //
    // ① 全程只在主线程改 scrollY，不新起 Timer/线程，碰都不碰渲染线程，
    //    也就不用担心跟 native 引擎抢锁。
    //
    // ② 纵向和横向是两套推进，因为它们的"快慢"根本不是一回事：
    //
    //    纵向 = 连续滚动。**逐帧推进**（1.14.1 改）：位移在
    //           {@link #advanceAutoScroll()} 里按「距上一帧的真实秒数」现算，
    //           float 直接累加，末尾用 postInvalidateOnAnimation 接下一帧。
    //           1.14.0 用的是 50ms 的 Handler 定时器 + 整数像素，两个毛病：
    //           定时器不对齐 vsync（有时一帧吃两拍、有时一拍跨两帧），
    //           整数取整又让每步在 4px/5px 之间跳 —— 合起来就是"一抽一抽"。
    //
    //    横向 = 定时翻页，没有中间过程，每 dwell 毫秒 goPage(current+1)，
    //           到末页就停。这种"到点做一件事"用定时器正合适。
    //
    //    单位完全不同，所以常量分开写，不硬凑成一个"速度"。
    //
    // ③ 用户一碰屏幕就**停**。手指按下是"我要接管了"的强信号，
    //    这时候还自己往下滚，就是跟用户抢。
    //    注意这里只能"停"不能"暂停"：状态只有一个 autoReading 布尔，
    //    没有单独记"暂停前跑到哪"的地方（1.24.16 起把措辞也改准了，
    //    以前写成"暂停"容易让人以为能原地接着跑）。
    //    要重新跑就走「自动」面板的「开始自动阅读」，与小说阅读器一致。
    //
    // ④ 到达卷末后由宿主根据「读完接下一卷」处理。

    /** 自动阅读是否在走 */
    private boolean autoReading = false;
    /**
     * 纵向自动滚动的**时间轴**（1.14.23 抽成纯类 {@link AutoScroller}，可被 PC 侧测试直接调用）。
     *
     * <p>为什么搬：这套「绝对时间轴 + 单帧封顶 + 外部改动重立锚点」的规则
     * 是 1.14.0 → 1.14.2 三轮真机反馈逼出来的，却一行测试都没有 ——
     * 它依赖 View 跑不了单测，改坏了只能等主人读两分钟才发现。
     * 现在规则在 {@code AutoScroller} 里，边界由 {@code AutoScrollTest} 钉死；
     * 这里只剩「取速度、调 clamp、写回 scrollY」这些必须碰 View 的部分。
     */
    private final AutoScroller autoScroller = new AutoScroller();
    /** 当前速度档位（0..3），由宿主通过 setAutoReadSpeed 同步进来 */
    private int autoSpeed = 1;

    /**
     * 横向自动翻页的计时任务。
     *
     * <p>⚠️ 1.14.1 把纵向从 Handler 定时器改成了「逐帧推进」，这个 Runnable
     * 现在只管横向。
     *
     * <p>改的原因（真机反馈「一抽一抽的」）：老实现每 50ms 跳一次**整数**像素，
     * 等于 20fps 的硬跳；而且 postDelayed 不对齐 vsync，落点相对屏幕刷新是
     * 随机的，有时一帧吃两拍、有时一拍跨两帧，看着更抖。现在纵向的位移在
     * {@code onDraw} 里按「距上一帧过了多少秒」现算，由
     * {@code postInvalidateOnAnimation()} 接下一帧，跟系统动画同一条节拍。
     * 横向只是「到点翻页」，没有中间过程，定时器仍然是合适的工具。
     */
    private final Runnable autoPageStep = new Runnable() {
        @Override public void run() {
            if (!autoReading || vertical) return;

            // 排版还没就绪（刚 open、窗口没 layout）就等一会儿，别乱动
            if (!isPositionReady()) {
                MAIN_HANDLER.postDelayed(this, 500L);
                return;
            }

            int next = current + 1;
            if (next >= pageCount) {
                stopAutoRead(true);
                return;
            }
            // goPage 会重置 scale/pan/jump 队列，但**不会**动 autoReading，
            // 所以这里接着排下一拍即可
            goPage(next);
            if (autoReading) MAIN_HANDLER.postDelayed(this, autoPageDwellMs());
        }
    };

    /**
     * 纵向自动滚动的**一帧**推进（由 onDraw 调用）。
     *
     * <p>时间轴规则都在 {@link AutoScroller#advance} 里（那边有完整注释与 PC 侧断言），
     * 这里只做三件必须碰 View 的事：把档位换算成「屏幕像素/秒」、拿到位置上限、
     * 把结果写回 {@code scrollY} 并夹住。
     *
     * <p>⚠️ 速度**不乘 scale**：它是屏幕观感速度，放大到 2 倍还按内容像素走的话，
     * 字会跑得比 1 倍时快一倍。
     *
     * @return true = 还在跑，调用方要用 {@code postInvalidateOnAnimation()} 续下一帧；
     *         false = 已经读到末尾并停下了（stopAutoRead 里已重绘过）
     */
    private boolean advanceAutoScroll() {
        final float pxPerSec = autoScrollDpPerSec() * getResources().getDisplayMetrics().density;
        final float max = Math.max(0, contentH * scale - getHeight());
        AutoScroller.Step step = autoScroller.advance(System.nanoTime(), scrollY, pxPerSec, max);
        scrollY = step.scrollY;
        clampScroll();
        if (!step.continueRunning) {
            stopAutoRead(true);          // 到底了：停下并通知宿主
        }
        return step.continueRunning;
    }

    public PdfView(Context c) { this(c, null); }

    public PdfView(Context c, AttributeSet a) {
        super(c, a);
        bgPaint.setColor(Color.BLACK);
        // 1.14.11 / L8：自绘控件默认不参与无障碍树，显式声明可聚焦，
        // TalkBack 才会把「第 X 页，共 Y 页」读出来（否则是一片空白）。
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        phPaint.setColor(Color.parseColor("#1A1A1A"));
        phPaintFailed.setColor(Color.parseColor("#2A2318"));   // E4：失败页底色（暗黄调）
        hudPaint.setColor(Color.parseColor("#B0000000"));
        setFocusable(true);
        scroller = new OverScroller(c);

        scaleDetector = new ScaleGestureDetector(c, new PdfGestures.ScaleListener(this));
        gestureDetector = new GestureDetector(c, new PdfGestures.GestureListener(this));
    }

    // ==================== 打开 / 关闭 ====================

    public void open(String path) {
        open(path, "");
    }

    /**
     * 打开文档（可带密码）。
     *
     * @param password 空字符串 = 先按不加密试。加密文件失败后会通过
     *                 {@link Listener#onNeedPassword()} 通知调用方弹输入框。
     */
    public void open(String path, String password) {
        // 仅同一文件重试密码时沿用未消费的续读位置。
        float[] restore = nextRestore != null ? nextRestore
                : path != null && path.equals(openedPath) ? pendingRestore : null;
        close();
        openedPath = path;
        pendingRestore = restore;
        cropCache.clear();          // 换文档必须清，否则上一本的裁边结果会套到新页上
        // 失败名单在 close() 里已经清了（见那里的注释），这里不用重复。
        // ⚠️ 「到头」去重标记也要清（1.9.7 踩到）：不清的话，
        // 上一本书读到末页时 endNotified 已经是 true，
        // 换到下一本后翻到它的末页就**永远不再通知** —— 自动接续只生效一次。
        resetReachFlags();
        // 同理，「第一页已画出像素」的去重标记也要复位（1.11.3）：
        // 自动接下一卷时是同一个 PdfView 换文档，不清就不可能再报第二次。
        firstPageNotified = false;
        // 独立于打开序号，使上一文档已投递的位图失效。
        beginJump();

        // ⚠️⚠️ 1.14.11（H2）：引擎**在渲染线程上创建**，主线程不再同步等解析。
        //
        // 为什么必须改：PdfEngine.open → nativeOpen 里是 mmap + 解析 xref/页树
        // + 遍历**全部页**尺寸，大文件要几秒（注释里 2GB 实测 25.4 秒）。
        // 这段原来跑在主线程上 = 白屏 + 掉帧 + 可能 ANR。
        //
        // 为什么连创建都要挪：Doc 里含 Rc<RefCell<...>> 的 RenderCache
        // （rust/src/lib.rs 开头的线程约定），它**不是 Send**。主线程创建、
        // 渲染线程使用，等于跨线程搬一个非 Send 对象——以前靠 Thread.start()
        // 的 happens-before 侥幸不炸，但那不是保证（M1）。
        final String openPath = path;
        final String openPw = password;
        final int seqAtOpen = ++openSeq;
        opening = true;
        if (!startRenderThread()) {
            if (Debug.ON) Debug.log("open(): 渲染线程起不来，拒绝打开");
            opening = false;
            if (listener != null) listener.onError("无法启动渲染线程，请稍后再试");
            return;
        }
        submitTask(() -> {
            PdfEngine e = null;
            Throwable err = null;
            try {
                e = PdfEngine.open(openPath, openPw);
            } catch (Throwable t) {
                err = t;
            }
            final PdfEngine opened = e;
            final Throwable failure = err;
            final boolean needPw = PdfEngine.lastErrorWasPassword();
            final boolean panicked = PdfEngine.lastErrorWasEnginePanic();
            final String openMsg = PdfEngine.lastOpenMessage();
            boolean cancelled;
            synchronized (taskLock) {
                cancelled = seqAtOpen != openSeq || !renderRunning;
                if (!cancelled) pendingOpenedEngine = opened;
            }
            if (cancelled) {
                if (opened != null) opened.close(); // Creating thread; never block the UI's task lock.
                return;
            }
            if (!MAIN_HANDLER.post(() -> openFinishedOnMain(seqAtOpen, opened, failure, needPw, panicked, openMsg))) {
                closePendingOpen();
            }
        });
    }

    /**
     * 打开流程的收尾（**主线程**，1.14.11 / H2）。
     *
     * @param seqAtOpen 发起打开时的 openSeq；期间又发起过 open/close 就把结果丢掉
     */
    private void openFinishedOnMain(int seqAtOpen, PdfEngine opened,
                                    Throwable failure, boolean needPw, boolean panicked, String openMsg) {
        // 已取消的打开由工作线程或收尾队列负责关闭。
        if (seqAtOpen != openSeq) return;
        synchronized (taskLock) {
            if (!renderRunning || pendingOpenedEngine != opened) return;
            pendingOpenedEngine = null;
            engine = opened;
        }
        opening = false;
        if (failure != null) {
            if (listener != null) listener.onError(String.valueOf(failure.getMessage()));
            return;
        }
        if (opened == null) {
            if (listener != null) {
                // ⚠️ 区分「要密码」「引擎内部异常」和「打不开」（1.9.2 / 1.14.11）：
                if (needPw) listener.onNeedPassword();
                else if (panicked) {
                    listener.onError("这个文件的结构让渲染内核出错了（已安全拦下，未影响其它文件）");
                } else {
                    listener.onError(openMsg != null && openMsg.length() > 0 ? openMsg : "无法打开该文件");
                }
            }
            return;
        }
        pageCount = opened.pageCount();
        if (Debug.ON) Debug.log("open(): pages=" + pageCount + " engine=" + opened.name());

        // 先用兜底比例建数组，真实比例稍后由渲染线程补齐
        pageRatios = new float[pageCount];
        Arrays.fill(pageRatios, DEFAULT_RATIO);
        current = 0;
        scale = 1f;
        scrollY = 0;
        pageScrollX = 0;
        panX = 0;
        layoutReady = false;
        ratiosReady = false;

        // 提交"读取真实页比例"任务（在渲染线程内访问 renderer）
        submitRatioTask();

        if (getWidth() > 0 && getHeight() > 0) {
            // ⚠️ 先建缓存再排版（1.9.2）：open 是异步完成的，此时 window
            // 早就 layout 过了、onDraw 里那两条建缓存的分支都跑不到。
            initCache();
            computeLayout();
            layoutReady = true;
        }
        if (listener != null) {
            listener.onLoaded(pageCount);
            listener.onPageChanged(0, pageCount);
        }
        invalidate();
    }

    public void close() {
        // 作废「正在进行的打开」（1.14.11 / H2）：close 之后再回来的打开结果
        // 不该被当成有效结果。
        openSeq++;
        opening = false;
        openedPath = null;
        nextRestore = null;
        pendingRestore = null;
        continueFromVerticalSwipe = false;
        scroller.forceFinished(true);
        flinging = false;
        // 自动阅读先停（1.14.0）：它是主线程上链式 postDelayed 的，
        // 不停的话下面把 pageCount 清零之后还会有一拍打进来，
        // 虽然 isPositionReady() 会挡住，但白白多一次 post 循环。
        stopAutoRead(false);
        // 不等待正在进行的原生渲染。工作线程会在下一次打开之前释放旧引擎。
        synchronized (taskLock) {
            renderRunning = false;
            renderGen++;
            if (engine != null) retiredEngines.addLast(engine);
            if (pendingOpenedEngine != null) retiredEngines.addLast(pendingOpenedEngine);
            engine = null;
            pendingOpenedEngine = null;
            tasks.clear();
            pageJobs.clear();
            inFlight.clear();
            failedPages.clear();
            failedAtScale = -1f;
            taskLock.notifyAll();
        }
        if (cache != null) { cache.evictAll(); cache = null; }
        setSuppressRender(false);
        pageCount = 0;
        comicAnimTypes.clear();
        pendingComicAnims.clear();
        clearAnimatedPages();
        pageRatios = null;
        pageTops = null;
        pageHeights = null;
        contentH = 0;
        layoutReady = false;
        ratiosReady = false;
    }

    public void setListener(Listener l) { listener = l; }

    void requestGifNames(int page, java.util.function.Consumer<String[]> callback) {
        requestReaderData(e -> {
            if (!(e instanceof ComicEngine)) return e.gifNames(page);
            String name = ((ComicEngine) e).gifPageName(page);
            return name == null ? new String[0] : new String[]{name};
        }, callback);
    }

    void requestGif(int page, int index, java.util.function.Consumer<byte[]> callback) {
        requestReaderData(e -> e instanceof ComicEngine ? ((ComicEngine) e).gifPage(page) : e.gifBytes(page, index), callback);
    }

    private void requestComicAnimType(int page, java.util.function.Consumer<Byte> callback) {
        requestReaderData(e -> e instanceof ComicEngine
                ? ((ComicEngine) e).animatedPageType(page) : ImageHeaderProbe.ANIM_NONE, callback);
    }

    public void setComicAnimAutoPlay(boolean on) {
        if (comicAnimAutoPlay == on) return;
        comicAnimAutoPlay = on;
        if (!on) clearAnimatedPages();
        invalidate();
    }

    public boolean isComicAnimAutoPlay() { return comicAnimAutoPlay; }

    public void setAnimationPaused(boolean paused) {
        if (animationPaused == paused) return;
        animationPaused = paused;
        syncAnimatedPlayback();
        if (!paused) invalidate();
    }

    private void releaseAnimatedDrawable(android.graphics.drawable.Drawable d) {
        if (d == null) return;
        if (d instanceof android.graphics.drawable.Animatable) {
            ((android.graphics.drawable.Animatable) d).stop();
        }
        unscheduleDrawable(d);
        d.setCallback(null);
    }

    private void clearAnimatedPages() {
        MAIN_HANDLER.removeCallbacks(syncAnimatedTask);
        syncAnimatedScheduled = false;
        for (android.graphics.drawable.Drawable d : animatedPages.values()) {
            releaseAnimatedDrawable(d);
        }
        animatedPages.clear();
        animatedTouchSeq.clear();
        pendingAnimatedPages.clear();
        failedAnimatedPages.clear();
        visibleAnimatedPages.clear();
        visibleAnimDist.clear();
    }

    private void scheduleSyncAnimatedPlayback() {
        if (syncAnimatedScheduled) return;
        syncAnimatedScheduled = true;
        MAIN_HANDLER.post(syncAnimatedTask);
    }

    private void syncAnimatedPlayback() {
        boolean active = comicAnimAutoPlay && !animationPaused
                && isAttachedToWindow() && getWindowVisibility() == VISIBLE;
        for (java.util.Map.Entry<Integer, android.graphics.drawable.Drawable> entry : animatedPages.entrySet()) {
            android.graphics.drawable.Drawable d = entry.getValue();
            if (!(d instanceof android.graphics.drawable.Animatable)) continue;
            android.graphics.drawable.Animatable anim = (android.graphics.drawable.Animatable) d;
            boolean shouldRun = active && visibleAnimatedPages.get(entry.getKey(), false);
            if (shouldRun) {
                if (!anim.isRunning()) anim.start();
            } else if (anim.isRunning()) {
                anim.stop();
            }
        }
    }

    /**
     * 每帧绘制后统一裁决本帧活跃动图页：
     * 1) 仅选离屏幕中心最近的最多 MAX_ACTIVE_ANIMATED 页作为活跃播放集合；
     * 2) 仅为活跃集合中尚未加载的页发起异步解码（绝不与边缘页互踢）；
     * 3) 仅当存在运行状态不一致时，异步触发一次 start()/stop()，避免在 onDraw 内重入 invalidateSelf()。
     */
    private void reconcileAnimatedAfterDraw() {
        visibleAnimatedPages.clear();
        int count = visibleAnimDist.size();
        if (count > 0) {
            if (count <= MAX_ACTIVE_ANIMATED) {
                for (int i = 0; i < count; i++) {
                    visibleAnimatedPages.put(visibleAnimDist.keyAt(i), true);
                }
            } else {
                // 从少量可见页中挑选距离屏幕中心最近的 MAX_ACTIVE_ANIMATED 页
                for (int pick = 0; pick < MAX_ACTIVE_ANIMATED; pick++) {
                    int bestPage = -1;
                    int bestDist = Integer.MAX_VALUE;
                    for (int i = 0; i < count; i++) {
                        int page = visibleAnimDist.keyAt(i);
                        if (visibleAnimatedPages.get(page, false)) continue;
                        int dist = visibleAnimDist.valueAt(i);
                        if (dist < bestDist) {
                            bestDist = dist;
                            bestPage = page;
                        }
                    }
                    if (bestPage < 0) break;
                    visibleAnimatedPages.put(bestPage, true);
                }
            }
        }

        boolean canDecode = comicAnimAutoPlay && !animationPaused && !flinging
                && android.os.Build.VERSION.SDK_INT >= 28
                && isAttachedToWindow() && getWindowVisibility() == VISIBLE;
        if (canDecode) {
            for (int i = 0; i < visibleAnimatedPages.size(); i++) {
                int page = visibleAnimatedPages.keyAt(i);
                if (!animatedPages.containsKey(page) && !failedAnimatedPages.contains(page)) {
                    enqueueAnimatedPage(page);
                }
            }
        }

        boolean active = comicAnimAutoPlay && !animationPaused
                && isAttachedToWindow() && getWindowVisibility() == VISIBLE;
        for (java.util.Map.Entry<Integer, android.graphics.drawable.Drawable> entry : animatedPages.entrySet()) {
            android.graphics.drawable.Drawable d = entry.getValue();
            if (!(d instanceof android.graphics.drawable.Animatable)) continue;
            boolean running = ((android.graphics.drawable.Animatable) d).isRunning();
            boolean shouldRun = active && visibleAnimatedPages.get(entry.getKey(), false);
            if (running != shouldRun) {
                scheduleSyncAnimatedPlayback();
                break;
            }
        }
    }

    /** 腾出一个缓存槽位：优先淘汰不在屏幕活跃集合内的最老条目；绝不踢掉离屏幕中心更近的活跃页。 */
    private boolean evictAnimatedSlotFor(int incomingPage) {
        if (animatedPages.size() < MAX_ANIMATED_PAGES) return true;
        int victim = -1;
        long oldestSeq = Long.MAX_VALUE;
        for (Integer page : animatedPages.keySet()) {
            if (visibleAnimatedPages.get(page, false)) continue;
            long seq = animatedTouchSeq.get(page, 0L);
            if (seq < oldestSeq) {
                oldestSeq = seq;
                victim = page;
            }
        }
        if (victim < 0) {
            int incomingDist = visibleAnimDist.get(incomingPage, Integer.MAX_VALUE);
            int farthestDist = -1;
            for (Integer page : animatedPages.keySet()) {
                int dist = visibleAnimDist.get(page, Integer.MAX_VALUE);
                if (dist > farthestDist) {
                    farthestDist = dist;
                    victim = page;
                }
            }
            if (victim < 0 || incomingDist >= farthestDist) return false;
        }
        android.graphics.drawable.Drawable removed = animatedPages.remove(victim);
        animatedTouchSeq.delete(victim);
        releaseAnimatedDrawable(removed);
        return true;
    }

    private void enqueueAnimatedPage(int index) {
        if (android.os.Build.VERSION.SDK_INT < 28 || !comicAnimAutoPlay || animationPaused) return;
        if (animatedPages.containsKey(index) || failedAnimatedPages.contains(index)) return;
        if (pendingAnimatedPages.size() >= 2 || !pendingAnimatedPages.add(index)) return;
        final int docSeq = openSeq;
        final int maxEdge = Math.max(800, Math.min(1280, Math.max(getWidth(), getHeight())));
        requestReaderData(e -> {
            if (!(e instanceof ComicEngine)) return null;
            ComicEngine ce = (ComicEngine) e;
            return ce.canInlineAnimate(index) ? ce.gifPage(index) : null;
        }, bytes -> {
            if (docSeq != openSeq) return;
            if (bytes == null || !comicAnimAutoPlay) {
                pendingAnimatedPages.remove(index);
                if (bytes == null) failedAnimatedPages.add(index);
                return;
            }
            ReaderImageViewer.decodeAsync(() -> {
                android.graphics.drawable.Drawable decoded =
                        ReaderImageViewer.decodeAnimatedDrawable(bytes, maxEdge);
                MAIN_HANDLER.post(() -> {
                    if (docSeq != openSeq || !renderRunning || !comicAnimAutoPlay || !isAttachedToWindow()) {
                        releaseAnimatedDrawable(decoded);
                        return;
                    }
                    pendingAnimatedPages.remove(index);
                    if (decoded instanceof android.graphics.drawable.Animatable
                            && decoded.getIntrinsicWidth() > 0 && decoded.getIntrinsicHeight() > 0) {
                        android.graphics.drawable.Drawable prev = animatedPages.remove(index);
                        if (prev != null) releaseAnimatedDrawable(prev);
                        if (!evictAnimatedSlotFor(index)) {
                            releaseAnimatedDrawable(decoded);
                            return;
                        }
                        decoded.setBounds(0, 0, decoded.getIntrinsicWidth(), decoded.getIntrinsicHeight());
                        decoded.setColorFilter(bmpPaint.getColorFilter());
                        decoded.setCallback(PdfView.this);
                        animatedPages.put(index, decoded);
                        animatedTouchSeq.put(index, ++animatedFrameSeq);
                        scheduleSyncAnimatedPlayback();
                        invalidate();
                    } else {
                        releaseAnimatedDrawable(decoded);
                        failedAnimatedPages.add(index);
                    }
                });
            });
        });
    }

    @Override
    protected boolean verifyDrawable(android.graphics.drawable.Drawable who) {
        if (who != null) {
            for (android.graphics.drawable.Drawable d : animatedPages.values()) {
                if (d == who) return true;
            }
        }
        return super.verifyDrawable(who);
    }

    @Override
    public void invalidateDrawable(android.graphics.drawable.Drawable drawable) {
        if (verifyDrawable(drawable)) {
            invalidate();
            return;
        }
        super.invalidateDrawable(drawable);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncAnimatedPlayback();
    }

    /** 在渲染线程读取当前漫画页的原图字节（供保存到手机相册用）。 */
    void requestComicPageImage(int page, java.util.function.Consumer<byte[]> callback) {
        requestReaderData(e -> e instanceof ComicEngine ? ((ComicEngine) e).pageImageBytes(page) : null, callback);
    }

    private <T> void requestReaderData(java.util.function.Function<PdfEngine, T> read,
                                       java.util.function.Consumer<T> callback) {
        if (!renderRunning || engine == null) { callback.accept(null); return; }
        int document = openSeq;
        submitTask(() -> {
            if (document != openSeq) return;
            T data = null;
            try { if (engine != null) data = read.apply(engine); }
            catch (RuntimeException | OutOfMemoryError ignored) { }
            T result = data;
            MAIN_HANDLER.post(() -> { if (document == openSeq) callback.accept(result); });
        });
    }

    /**
     * 读取文档大纲（目录），回调在主线程（1.14.11 / M6）。
     *
     * <p>为什么要绕到渲染线程：nativeOutline 要用同一个 Doc 句柄，
     * 而该句柄只允许在创建它的线程（渲染线程）上使用 —— 与渲染同一条约定。
     *
     * @param cb 收到条目表（无大纲时是空表，不是 null）
     */
    public void requestOutline(final java.util.function.Consumer<
            java.util.List<PdfEngine.OutlineEntry>> cb) {
        if (cb == null) return;
        if (!renderRunning || engine == null) {
            // E3：没引擎 = 读不了，报「不支持」（null），不是「没有目录」
            MAIN_HANDLER.post(() -> cb.accept(null));
            return;
        }
        final int seqAtSubmit = openSeq;
        submitTask(() -> {
            // E3：null 原样透传下去（=「本引擎不支持读大纲」），
            // 只有真出异常才降级成空表——异常与「不支持」是两件事。
            java.util.List<PdfEngine.OutlineEntry> got;
            PdfEngine e = engine;
            try {
                got = (e == null) ? null : e.outline();
            } catch (Throwable t) {
                got = java.util.Collections.emptyList();
            }
            final java.util.List<PdfEngine.OutlineEntry> result = got;
            MAIN_HANDLER.post(() -> {
                // 期间换过文档：这份大纲属于上一本，丢掉
                if (seqAtSubmit != openSeq) {
                    cb.accept(java.util.Collections.emptyList());
                    return;
                }
                cb.accept(result);
            });
        });
    }
    // ============================================================
    //  无障碍（1.14.11 / L8）
    // ============================================================
    //
    // 为什么现在才加：这是一个**整屏自绘**的 View（onDraw 里自己排版、画位图），
    // 系统看不到任何子节点，TalkBack 读到的是一个空白块 —— 视障用户完全无法使用。
    //
    // 做到「完全可读」需要把每一页的内容都暴露成虚拟节点（依赖文本抽取，
    // 属于另一个量级的工程）。这里先做**能用的最小集**：
    //   · 声明自己是可聚焦的控件，并播报「第 X 页，共 Y 页」；
    //   · 提供「上一页 / 下一页 / 跳到第 N 页」三个无障碍动作，
    //     让 TalkBack 的手势菜单里能翻页（否则连翻页都做不到）；
    //   · 翻页后主动播报新页码，用户知道自己在哪。
    //
    // 这套东西不影响普通用户：无障碍服务未开启时这些回调不会被调用。

    @Override
    public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(PdfView.class.getName());
        // 滚动类控件：让阅读器知道「这可以上下翻」
        info.setScrollable(pageCount > 1);
        if (pageCount > 0) {
            info.setContentDescription(pageA11yText());
        }
    }

    /** 无障碍播报用的一句话 */
    private String pageA11yText() {
        if (pageCount <= 0) return "正在解析文档";
        return "第 " + (current + 1) + " 页，共 " + pageCount + " 页";
    }

    @Override
    public boolean performAccessibilityAction(int action, android.os.Bundle args) {
        if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            if (current + 1 < pageCount) {
                goPage(current + 1);
                announcePageForA11y();
                return true;
            }
            return false;
        }
        if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            if (current > 0) {
                goPage(current - 1);
                announcePageForA11y();
                return true;
            }
            return false;
        }
        return super.performAccessibilityAction(action, args);
    }

    /**
     * 翻页后主动播报（1.14.11 / L8）。
     *
     * <p>没有这一句，TalkBack 用户按了「下一页」之后没有任何反馈——
     * 内容变了但读屏读的是旧的描述，等于「按了没反应」。
     */
    private void announcePageForA11y() {
        if (android.os.Build.VERSION.SDK_INT >= 16) {
            announceForAccessibility(pageA11yText());
        }
    }

    public int getCurrentPage() { return current; }
    public int getPageCount() { return pageCount; }
    public boolean isComicEngine() { return engine instanceof ComicEngine; }
    public boolean isVertical() { return vertical; }

    // ==================== 自动阅读（1.14.0）====================

    /** 自动阅读是否在走 */
    public boolean isAutoReading() { return autoReading; }

    /**
     * 设定速度档位（0 慢 / 1 正常 / 2 快 / 3 很快）。
     *
     * <p>跑着的时候改也立刻生效：纵向下一拍就用新速度，
     * 横向则等当前这一页的停留走完再用新值。
     */
    public void setAutoReadSpeed(int speed) {
        autoSpeed = Math.max(0, Math.min(3, speed));
        if (!autoReading) return;
        // 横向的下一拍已经按旧值排好了，重排一次让新速度立刻生效；
        // 纵向每帧现算速度，改完下一帧就是新值，不用管
        if (!vertical) {
            MAIN_HANDLER.removeCallbacks(autoPageStep);
            MAIN_HANDLER.postDelayed(autoPageStep, autoPageDwellMs());
        }
    }

    /** 自动阅读开关。开的时候从当前位置接着走，不动滚动位置 */
    public void setAutoReading(boolean on) {
        if (autoReading == on) return;
        if (!on) {
            stopAutoRead(false);
            return;
        }
        if (!isPositionReady() || pageCount <= 0) {
            // 还没排版完 / 空文档：不装作开了。宿主会收到一次 false，
            // 自己决定要不要提示"页面还没准备好"。
            if (listener != null) listener.onAutoReadChanged(false);
            return;
        }
        autoReading = true;
        autoScroller.start(scrollY);
        // 开的时候顺手灭掉惯性滑动，免得跟自动滚动抢 scrollY
        scroller.forceFinished(true);
        flinging = false;
        if (listener != null) listener.onAutoReadChanged(true);
        MAIN_HANDLER.removeCallbacks(autoPageStep);
        if (vertical) {
            // 纵向：排一帧就够，onDraw 自己会一帧接一帧地续
            setFrameRateHint(true);
            postInvalidateOnAnimation();
        } else {
            MAIN_HANDLER.postDelayed(autoPageStep, autoPageDwellMs());
        }
    }

    /** 开关取反，给"一个按钮管开和关"的界面用 */
    public void toggleAutoReading() { setAutoReading(!autoReading); }

    /**
     * 把「接下来这段时间我要按高帧率出帧」告诉系统（1.14.3）。
     *
     * <p>窗口上的 {@code preferredRefreshRate} 和这里是两件事：
     * 前者是「请把这个窗口排进高刷显示模式」，后者是 API 35 新增的
     * {@code View.setRequestedFrameRate}——「我这个 View 接下来会按这个速率产帧」。
     * 系统拿两份信息一起决定要不要为这一帧升档。自动阅读期间两条都写，
     * 停下就都还原：书架、静止画面不该陪着一起耗电。
     *
     * <p>低版本没有这个接口，直接跳过（窗口层那条 API 21 就有，兜底用）。
     * 用全限定名 + SDK 判断，避免为了一个提示去动 imports。
     */
    private void setFrameRateHint(boolean on) {
        if (android.os.Build.VERSION.SDK_INT < 35) return;
        try {
            if (on) {
                setRequestedFrameRate(120f);
            } else {
                setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE);
            }
        } catch (Throwable ignored) {
            // 个别 ROM 这个接口会抛，忽略即可——帧率提示不是功能本身
        }
    }

    /**
     * 停下来。
     *
     * @param atEnd true = 是"读到头了"自己停的（宿主可以据此换个提示），
     *              false = 用户主动关 / 被打断
     */
    private void stopAutoRead(boolean atEnd) {
        if (!autoReading) {
            MAIN_HANDLER.removeCallbacks(autoPageStep);
            return;
        }
        autoReading = false;
        autoScroller.reset();
        MAIN_HANDLER.removeCallbacks(autoPageStep);
        setFrameRateHint(false);
        // ⚠️ 必须重绘（1.14.0 真机实测踩到的）：HUD 上的绿点是在 drawHud 里
        // 按 autoReading 画出来的，而此刻画面**正好静止**——自动滚动一停，
        // 就再没有别的 invalidate 会来重画这一帧。少了这句，绿点会一直挂在
        // 屏幕上，用户看着像"还在自动阅读"，其实是停住的。
        invalidate();
        if (listener != null) listener.onAutoReadChanged(false);
        if (atEnd) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            int finishedDocument = openSeq;
            // 纵向自动滚动在 onDraw 内结束，等当前帧绘制完再允许换卷。
            MAIN_HANDLER.post(() -> {
                if (finishedDocument == openSeq && !autoReading && listener != null) {
                    listener.onAutoReadFinished();
                }
            });
        }
    }

    /**
     * 「阅读位置」是否已经可以可信地读取（1.9.1 新增）。
     *
     * <p>什么时候为 false：刚 {@link #open} 完、渲染线程还没来得及把真实页比例
     * 搬过来（{@code ratiosReady == false}），或者窗口还没 layout
     * （{@code pageTops == null}）。这两个状态下 {@link #getPosition()}
     * 会返回兜底的 {@code {0, 0f}}——它**不是一个真实位置**。
     *
     * <p>调用方（PdfActivity.savePosition）必须先用它挡一下，否则会把
     * 「第 0 页」写进阅读进度，覆盖用户真实读到的地方。
     */
    public boolean isPositionReady() {
        return ratiosReady && layoutReady && pageTops != null && pageCount > 0;
    }

    /**
     * 设定「打开后要恢复到哪」。
     *
     * <p>必须在 {@link #open} 之前调用。真实页比例就绪时会自动摆好位置，
     * 不会像以前那样被 `scrollY = pageTops[current]` 顶回页首。
     */
    public void setPendingRestore(int page, float ratio) {
        nextRestore = new float[]{Math.max(0, page), Math.max(0f, Math.min(1f, ratio))};
    }

    public void setDark(boolean d) {
        dark = d;
        bgPaint.setColor(d ? Color.parseColor("#121212") : Color.BLACK);
        phPaint.setColor(d ? Color.parseColor("#242424") : Color.parseColor("#1A1A1A"));
        // E4：失败页底色跟着深浅色走（深色下也要能分辨出来）
        phPaintFailed.setColor(d ? Color.parseColor("#2A2318") : Color.parseColor("#EDE0C8"));
        if (cache != null) cache.evictAll();
        invalidate();
    }

    /** 自动裁白边开关。切换时清掉裁边缓存与位图缓存，强制重算 */
    public void setAutoCrop(boolean on) {
        if (autoCrop == on) return;
        autoCrop = on;
        cropCache.clear();
        if (cache != null) cache.evictAll();
        if (getWidth() > 0) computeLayout();
        invalidate();
    }

    public boolean isAutoCrop() { return autoCrop; }

    /**
     * 页间距改了，重排并保持当前阅读位置（1.14.12 / E6）。
     *
     * <p>⚠️ 必须**保持**当前页的位置，不能像 {@code setAutoCrop} 那样简单
     * {@code invalidate()}：页间距变了，{@code pageTops} 全变，纵向模式下
     * {@code scrollY} 是全文档连续坐标，不重新锚定就会跳到别处
     * （这正是双击缩放那次踩过的坑，见 onDoubleTap 的注释）。
     */
    public void setPageGapChanged() {
        if (getWidth() <= 0 || pageCount <= 0) {
            invalidate();
            return;
        }
        computeLayout();
        if (vertical && pageTops != null && current >= 0 && current < pageTops.length) {
            // 锚定到当前页页首：间距变化不影响「我在看哪一页」的语义
            scrollY = pageTops[current] * scale;
            clampScroll();
        }
        invalidate();
    }

    /**
     * 渲染质量档位变了，清缓存并重渲可见页（1.14.12 / F7）。
     *
     * <p>必须清缓存：位图宽度是按档位算的，旧位图尺寸不对，
     * 留着会被拉伸显示（比重新渲更难看）。清完后 {@code enqueueRender}
     * 会在下一帧把可见页重新排上。
     */
    public void setRenderQualityChanged() {
        cropCache.clear();
        if (cache != null) cache.evictAll();
        if (getWidth() > 0) computeLayout();
        invalidate();
        if (pageCount > 0) enqueueRender(Math.max(0, Math.min(pageCount - 1, current)), true);
    }

    /** 横向翻页方向：true = 从右往左（日式漫画） */
    public void setRtlPage(boolean rtl) {
        if (rtlPage == rtl) return;
        rtlPage = rtl;
        pageScrollX = 0;
        panX = 0;
        invalidate();
    }

    public boolean isRtlPage() { return rtlPage; }

    /**
     * 夜间反色开关（1.13.4）。
     *
     * <p>为什么不复用 {@link #setDark}：深色阅读背景只是把**页面外的底色**换成
     * 深灰，纸面本身还是白的 —— 夜里在全黑的房间里看，一整块白纸糊在脸上。
     * 反色是把位图本身翻过来（白纸变黑纸、黑字变白字），是另一件事。
     *
     * <p>用 ColorMatrix 而不是逐像素处理：位图是 LRU 里共享的，
     * 就地改像素会污染缓存（关掉反色后那页还是反的，只能全量重渲）；
     * ColorMatrix 挂在 Paint 上，onDraw 时即时算完，一分钱缓存也不用清。
     *
     * <p>⚠️ 这里**必须**是「反相 + 灰度化」两步矩阵，不能只反相：
     * 漫画的彩色页反相之后是负片（肤色变青绿），比原样更难看。
     * 先算亮度再加权的反相（v' = 1 - v）能让彩色页变成「黑底灰图」，
     * 跟夜读的实际需求（夜里看得清、不刺眼）对得上。
     */
    public void setNightInvert(boolean on) {
        if (nightInvert == on) return;
        nightInvert = on;
        if (on) {
            // 每个通道都取「1 - 亮度」，前四行相同 = 先灰度再反相。
            //
            // ⚠️ 第 5 列（平移量）的单位是 **0~255 的色阶**，不是 0~1 的比例！
            // 这里必须写 255f。写成 1f 的话：红(255,0,0) 会算成
            // -0.299*255 + 1 = -75 → 被夹到 0 → 整页纯黑，
            // 而不是预期的 1-0.299=0.701 → 179（中灰）。
            // 真机实测过：写 1f 时开反色整屏黑成一片，什么都看不见。
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix(new float[]{
                    -0.299f, -0.587f, -0.114f, 0f, 255f,
                    -0.299f, -0.587f, -0.114f, 0f, 255f,
                    -0.299f, -0.587f, -0.114f, 0f, 255f,
                     0f,      0f,      0f,      1f, 0f,
            });
            bmpPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        } else {
            bmpPaint.setColorFilter(null);
        }
        android.graphics.ColorFilter cf = bmpPaint.getColorFilter();
        for (android.graphics.drawable.Drawable d : animatedPages.values()) {
            d.setColorFilter(cf);
        }
        invalidate();
    }

    public boolean isNightInvert() { return nightInvert; }

    // ==================== 位置记忆（页内偏移）====================

    /**
     * 当前阅读位置：页码 + **页内偏移比例**。
     *
     * <p>为什么需要页内比例：漫画是长条页（1:13），一页有 5.9 个屏幕高。
     * 只记页码的话，在第 3 屏退出、再进来会跳回这页第 1 屏，最多丢 5 屏内容。
     *
     * <p>⚠️ 这里的页码是**视口顶部所在的那一页**，不是 {@link #current}
     * （那个按屏幕中心算，用于页码显示）。两者基准必须统一，否则会出现
     * 「存下 ratio=1.0（第 5 页最底部）」这种有歧义的值——
     * 它同时等于「第 6 页开头」，恢复时可能落到另一页上。
     *
     * <p>⚠️⚠️ **横向翻页模式必须单独处理**：那种模式下滚动量在
     * {@link #pageScrollX}，{@code scrollY} 恒为 0（切模式时被清掉、
     * 之后没人再写）。1.8.0 引入页内比例时漏了这点，导致横向模式
     * 读进度永远存成第 1 页——翻到第 50 页退出再进会跳回第 1 页。
     * 横向模式没有「页内偏移」的概念（一屏一页），直接返回整页比例 0。
     *
     * @return {页码, 页内比例 0~1}
     */
    public float[] getPosition() {
        if (pageCount == 0) return new float[]{0f, 0f};

        // 横向翻页：一屏一页，没有页内滚动，页码就是 current
        if (!vertical || pageTops == null) {
            return new float[]{Math.max(0, Math.min(pageCount - 1, current)), 0f};
        }

        float coords = scrollY / Math.max(scale, 0.01f);   // 视口顶部的内容坐标

        // 二分找出「包含视口顶部」的那一页（与 updateCurrentByScroll 共用同一份逻辑）
        int p = pageIndexAt(coords);
        if (p >= pageTops.length || p >= pageHeights.length) return new float[]{0f, 0f};

        float h = Math.max(1f, pageHeights[p]);
        float off = (coords - pageTops[p]) / h;
        // 落在页间空隙（gap）里时 off 会略小于 0 或略大于 1，夹一下就好
        return new float[]{p, Math.max(0f, Math.min(1f, off))};
    }

    /**
     * 是否已经滚到全书末尾（1.14.13）。
     *
     * <p>为什么不能只看 {@link #getPosition()} 的页码：最后几页比屏幕短时，
     * 滚到最底那一刻**视口顶部**仍停在倒数第二/第三页（实测 161 页的书
     * 停在 160、2153 页的书停在 2151），「顶部页 == total-1」这个条件
     * 永远满足不了。可用户明明已经把最后一页看完了。
     *
     * <p>判据按模式分开：
     * <ul>
     *   <li>纵向连续滚动：scrollY 贴住内容底部（留 1.5px 浮点容差）</li>
     *   <li>横向翻页：已经停在最后一页</li>
     * </ul>
     *
     * <p>⚠️ 只判「滚到底」而不判「末页露出来」：末页刚露出一角时用户可能
     * 还没读，只有真滚到底（最后一页的下沿贴住屏幕下沿）才算看完。
     */
    public boolean isAtEnd() {
        // ⚠️ 必须先确认排版就绪：contentH 还是 0 时 max 也等于 0，
        // 会被判成「整本书一屏高」→ 打开瞬间就把书标成已读。
        if (pageCount <= 0 || !isPositionReady()) return false;
        if (!vertical) return current >= pageCount - 1;
        float max = Math.max(0f, contentH * scale - getHeight());
        if (max <= 0f) return true;            // 整本书还没一屏高
        return scrollY >= max - 1.5f;
    }

    /**
     * 恢复到指定位置（页码 + 页内比例）。比例会被夹在 0~1。
     *
     * <p>调用时机很讲究：必须在**真实页比例就绪之后**（computeLayout 跑完），
     * 否则页高还是占位值，算出来的 scrollY 是错的。
     */
    public void goPosition(int page, float ratio) {
        if (pageCount == 0) {
            if (opening) pendingRestore = new float[]{Math.max(0, page), Math.max(0f, Math.min(1f, ratio))};
            return;
        }
        int n = Math.max(0, Math.min(pageCount - 1, page));
        if (!isPositionReady()) pendingRestore = new float[]{n, Math.max(0f, Math.min(1f, ratio))};
        current = n;
        pageScrollX = 0;
        panX = 0;            // 换页/切模式/复位后，平移量必须一起归零
        scroller.forceFinished(true);
        flinging = false;
        beginJump();
        if (vertical && pageTops != null && n < pageTops.length) {
            float h = Math.max(1f, pageHeights[n]);
            float r = Math.max(0f, Math.min(1f, ratio));
            scrollY = (pageTops[n] + h * r) * scale;
            clampScroll();
        }
        if (listener != null) listener.onPageChanged(current, pageCount);
        invalidate();
    }

    /**
     * 整体阅读进度 0~100。
     *
     * <p>跟 {@link #getPosition} 用同一套基准（视口顶部的内容坐标 ÷ 全文高度），
     * 两者必须一致——否则会出现「页码显示 50%，位置却存在第 40 页」这种错位。
     */
    public int getOverallPercent() {
        if (pageCount <= 1) return 0;
        // 横向翻页：没有连续滚动，进度直接按页码算
        if (!vertical || pageTops == null || contentH <= 0f) {
            float p = pageCount <= 1 ? 0f : current / (float) (pageCount - 1);
            return Math.max(0, Math.min(100, Math.round(p * 100f)));
        }
        float coords = scrollY / Math.max(scale, 0.01f);
        float pos = Math.max(0f, Math.min(contentH, coords));
        int pct = Math.round(pos / contentH * 100f);
        return Math.max(0, Math.min(100, pct));
    }

    /** 跳首页 / 跳末页 */
    public void goFirst() { goPage(0); }
    public void goLast()  { goPage(pageCount - 1); }

    /**
     * 打印当前完整位置状态（排查用）。
     *
     * <p>光看「页内比例」对不上号时要靠它：把 scrollY、当选页的 top/height、
     * 以及**该页画到屏幕上的位置**一起打出来，就能判断到底哪一环变了。
     */
    public void dumpPosition(String tag) {
        if (pageTops == null || pageCount == 0) {
            if (Debug.ON) Debug.log("dumpPos[" + tag + "]: 无排版");
            return;
        }
        int p = Math.max(0, Math.min(pageCount - 1, current));
        float top = p < pageTops.length ? pageTops[p] : -1;
        float h = p < pageHeights.length ? pageHeights[p] : -1;
        float[] pos = getPosition();
        // 该页画到屏幕上的位置：top 就是页顶相对视口顶部的偏移
        float screenTop = top * scale - scrollY;
        if (Debug.ON) Debug.log("dumpPos[" + tag + "]: cur=" + current + " pos=(" + pos[0] + "," + pos[1] + ")"
                + " scrollY=" + scrollY + " scale=" + scale
                + " pageTop=" + top + " pageH=" + h
                + " 页顶在屏幕 y=" + screenTop
                + " contentH=" + contentH + " crop=" + cropCache.containsKey(p));
    }

    /**
     * 缩放复位：回到 1.0 倍（适应宽度），并让当前页顶部对齐视口。
     * 双指放大后想「一键回正」时调用。
     */
    public void resetZoom() {
        scale = 1f;
        pageScrollX = 0;
        panX = 0;            // 换页/切模式/复位后，平移量必须一起归零
        scroller.forceFinished(true);
        flinging = false;
        if (getWidth() > 0) computeLayout();
        if (vertical && pageTops != null && current < pageTops.length) {
            scrollY = pageTops[current] * scale;
            clampScroll();
        } else {
            scrollY = 0;
        }
        // 复位到 1.0 倍同样是一次缩放级别变化 → 放行失败页（1.14.9）
        maybeRetryFailedOnScaleChange();
        invalidate();
        notifyZoomChanged();
    }

    /** 是否处于放大状态（供界面显示按钮可用性） */
    public boolean isZoomed() { return scale > 1.01f; }

    /**
     * 横向模式是否进入「放大平移」而不是「翻页」。
     *
     * <p>只在**横向 + 真的放大了**时成立；纵向的放大平移靠 scrollY 本来就有。
     */
    boolean zoomedPanning() {
        return !vertical && scale > 1.01f;
    }

    /**
     * 当前页在放大后，横向**最大可平移量**（像素）。
     *
     * <p>页面按 contain 装进视口后再乘 scale，所以放大后宽度可能超出屏幕，
     * 超出的那部分才是可以平移的行程。没超出就返回 0（不许平白乱动）。
     */
    float maxPanX() {
        if (!zoomedPanning() || pageCount == 0) return 0f;
        int i = Math.max(0, Math.min(pageCount - 1, current));
        float ratio = Math.max(0.05f, effectiveRatio(i));
        float vw = Math.max(getWidth(), 1);
        float vh = Math.max(getHeight(), 1);
        float fitW = Math.min(vw * 0.96f, (vh * 0.96f) / ratio);
        float pw = fitW * scale;
        return Math.max(0f, pw - vw);
    }

    /** 把 panX 夹在 ±maxPanX 内（以页面中心为 0，左右各一半） */
    void clampPanX() {
        float max = maxPanX();
        if (max <= 0f) { panX = 0f; return; }
        float half = max / 2f;
        panX = Math.max(-half, Math.min(half, panX));
    }

        /**
     * 当前滚动位置（排查 / 真机自检用；1.14.23）。
     *
     * <p>自动阅读的「匀速」没法靠页码断言——长条页一页有 5~6 屏，页码在几帧里
     * 根本不动。要看的是位移曲线的**线性度**，所以得把这个原始值暴露出来。
     *
     * <p>⚠️ 不能叫 {@code getScrollY}：{@code View} 自己有个
     * {@code public final int getScrollY()}，同名同参只是返回类型不同 ——
     * 报「无法覆盖，被覆盖的方法为 final」。命名上避开是唯一解，别想着绕。
     */
    public float getContentOffsetY() { return scrollY; }

    /** 通知监听者缩放变了（复位按钮的亮/灰靠它刷新） */
    void notifyZoomChanged() {
        Listener l = listener;
        if (l != null) {
            try {
                l.onZoomChanged(scale);
            } catch (Throwable ignored) { }
        }
    }

    /**
     * 切换 纵向连续滚动 / 横向翻页。
     *
     * <p>⚠️ 切换时必须**把阅读位置接过去**，不能简单清零。
     * 两个模式的「位置」载体不同：
     * <ul>
     *   <li>纵向：{@code scrollY} 是连续坐标（第 80 页在很远的地方）</li>
     *   <li>横向：{@code current} 是页码，{@code scrollY} 恒为 0</li>
     * </ul>
     * 老代码只写 `scrollY = 0`、不管 {@code current}——于是从纵向切横向时，
     * {@link #getPosition} 用 scrollY=0 去二分，查到的是**第 0 页**，
     * 用户读到一半切个模式就跳回开头了（真机实测踩到）。
     *
     * <p>现在的做法：切换前先把当前页码记下来，切换后按新模式摆好。
     */
    public void setVertical(boolean v) {
        if (vertical == v) return;

        // 切换前：记住用户实际在哪一页。
        // 纵向模式用 getPosition()（视口顶部那页，比 current 更贴近"正在看什么"）；
        // 横向模式 current 本身就是页码。
        int anchor = current;
        if (vertical && pageTops != null && pageCount > 0) {
            float[] pos = getPosition();
            anchor = Math.max(0, Math.min(pageCount - 1, (int) pos[0]));
        }

        vertical = v;
        pageScrollX = 0;
        panX = 0;            // 换页/切模式/复位后，平移量必须一起归零
        scroller.forceFinished(true);
        flinging = false;
        current = anchor;

        if (vertical && pageTops != null && anchor < pageTops.length) {
            // 切回纵向：把目标页顶到视口
            scrollY = pageTops[anchor] * scale;
            clampScroll();
        } else {
            scrollY = 0;
        }

        beginJump();                 // 旧模式的过路页任务作废
        if (listener != null) listener.onPageChanged(current, pageCount);
        invalidate();
    }

    public void goPage(int idx) {
        if (pageCount == 0) {
            if (opening && idx >= 0) pendingRestore = new float[]{idx, 0f};
            return;
        }
        // ⚠️ 「越界」要单独判，不能被 clamp 悄悄吃掉（1.9.7）。
        //
        // goPage 会把 idx 夹进 [0, pageCount-1]。底栏「下一页」在末页时
        // 调的是 goPage(pageCount)，夹完还是末页——表现就是「点了没反应」。
        // 现在先把越界意图报给 listener，由它决定接下一本还是给句提示。
        //
        // 🔴 通知完必须**立刻 return**（1.9.8 修的重入缺陷）。
        //
        // notifyReachEnd() 是**同步**回调，PdfActivity.onReachEnd() 会在里面
        // 调 openResolved() 换掉整个文档（pageCount / pageTops / current 全变）。
        // 如果这里继续往下走，后面那句 `n = min(pageCount-1, idx)` 用的是
        // **新书**的 pageCount 去夹**旧书**的 idx ——
        // 实测场景：旧书 20 页读到末页点「下一页」，新书 30 页，
        // 结果直接落到新书第 21 页；新书更短则落到它的末页。
        //
        // 之所以不明显：新书若**有**阅读记录，pendingRestore 会把它盖回去；
        // 但新书是第一次打开时 pendingRestore 为 null，就直接暴露了。
        if (idx >= pageCount) {
            // 底栏「下一页」是离散点击，也按新手势处理。
            armReachEndForNewGesture();
            notifyReachEnd();
            return;                       // ← 状态可能已被回调换掉，不能再动
        }
        if (idx < 0) {
            notifyReachStart();
            return;                       // ← 同上
        }
        // 正常范围内跳转：复位去重标记，让下次到末页还能通知
        if (idx < pageCount - 1) endNotified = false;
        if (idx > 0) startNotified = false;

        int n = Math.max(0, Math.min(pageCount - 1, idx));
        if (!isPositionReady()) pendingRestore = new float[]{n, 0f};
        current = n;
        pageScrollX = 0;
        panX = 0;            // 换页/切模式/复位后，平移量必须一起归零
        scroller.forceFinished(true);
        flinging = false;
        // 跳转 = 作废队列里那些「过路页」的渲染任务。
        // 拖进度条时每滑过一页都会清一次，最后只剩目标页，不用排在队尾干等。
        beginJump();
        if (vertical && pageTops != null) {
            scrollY = pageTops[n] * scale;
            clampScroll();
        }
        if (listener != null) listener.onPageChanged(current, pageCount);
        invalidate();
        announcePageForA11y();
    }

    // ==================== 到头的通知（1.9.7）====================

    /**
     * 到头通知的去重标记。
     *
     * <p>⚠️ 必须去重：横向模式下一次「滑到底又弹回」会在 onFling 和
     * settleHorizontal 里各判一次越界，不去重就会连弹两个对话框。
     * 离开末页（onPageChanged 报到非末页）时复位。
     */
    private boolean endNotified = false;
    private boolean startNotified = false;

    /**
     * 「第一页已画出像素」是否已经报过（1.11.3）。
     *
     * <p>每份文档只报一次：渲染线程回投位图时可能连着投好几页，
     * 不去重的话 {@code Listener} 那边每页都会触发一次重采样 —— 玻璃栏会跟着抖。
     * 在 {@link #open(String, String)} 里复位，保证换书后还能再报一次。
     */
    private boolean firstPageNotified = false;

    void notifyReachEnd() {
        if (endNotified) return;
        endNotified = true;
        Listener l = listener;
        if (l != null) {
            try { l.onReachEnd(); } catch (Throwable ignored) { }
        }
    }

    /** 每个手势或翻页按钮点击最多上报一次卷尾。 */
    private void armReachEndForNewGesture() {
        endNotified = false;
    }

    private void notifyReachStart() {
        if (startNotified) return;
        startNotified = true;
        Listener l = listener;
        if (l != null) {
            try { l.onReachStart(); } catch (Throwable ignored) { }
        }
    }

    /** 换文档 / 重新定位时清掉去掉重标记，否则下一本书读到末页不响应 */
    private void resetReachFlags() {
        endNotified = false;
        startNotified = false;
    }

    /**
     * 报一次「第一页真的有像素了」（1.11.3）。
     *
     * <p>去重逻辑和 {@link #notifyReachEnd()} 同一套：先置位再回调，
     * 回调里抛异常也不会导致重复触发。异常一律吞掉 —— 这是给宿主做
     * 界面装饰用的旁路通知（1.13.7 起暂时没人接），不该影响阅读本身。
     */
    private void notifyFirstPageReady() {
        if (firstPageNotified) return;
        firstPageNotified = true;
        Listener l = listener;
        if (l != null) {
            try { l.onFirstPageReady(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 重排但**保持当前阅读位置**。
     *
     * <p>什么时候需要：页面高度会因为「自动裁白边」的检测结果到达而变化
     * （{@link #effectiveRatio} 用裁后比例）。如果只是 `computeLayout()`，
     * 页高变了而 scrollY 没跟着换算，画面就会漂移——
     * 实测每页漂 164px（一页的 1.1%），累积起来就是"位置记不准"。
     *
     * <p>做法：重排前记下「当前页 + 页内比例」，重排后按新页高还原。
     */
    private void recomputeLayoutKeepingPosition() {
        float[] before = getPosition();
        int pageBefore = current;
        final float scrollBefore = scrollY;
        computeLayout();
        if (!vertical || pageTops == null || pageCount == 0) return;
        int p = Math.max(0, Math.min(pageCount - 1, (int) before[0]));
        current = p;
        if (p < pageTops.length) {
            float h = Math.max(1f, pageHeights[p]);
            scrollY = (pageTops[p] + h * before[1]) * scale;
            clampScroll();
        }
        // ⚠️ 自动阅读期间：重排把 scrollY 换算了多少，锚点就跟着平移多少（1.14.2）。
        //
        // 不这么做的话，下一帧 advanceAutoScroll 会发现「scrollY 和上一帧我设的值对不上」，
        // 于是重立锚点、本帧不位移 —— 每开一次自动裁白边就白丢一帧，
        // 密集滚动时一秒能丢好几次，看着就是「抽」。
        // 平移锚点能让画面在重排前后保持同一条匀速直线，一帧都不丢。
        if (autoReading) {
            autoScroller.shiftAnchor(scrollY - scrollBefore, scrollY);
        }
        if (Debug.ON) Debug.log("recomputeKeep: page=" + p + " ratio=" + before[1]
                + " → h=" + (p < pageHeights.length ? pageHeights[p] : -1)
                + " scrollY=" + scrollY);
        // 页码可能因为重排而变（理论上不会，但夹一下更稳）
        if (p != pageBefore && listener != null) listener.onPageChanged(p, pageCount);
    }

    // ==================== 排版 ====================

    /**
     * 某页在排版时该用的宽高比。
     *
     * <p>开了自动裁白边、且这页已经检测出内容边界时，用**裁后位图**的比例——
     * 这样页面高度会跟着变小，白边不再占用屏幕。没检测出来就用原始比例。
     */
    private float effectiveRatio(int i) {
        float base = (pageRatios != null && i < pageRatios.length && pageRatios[i] > 0.05f)
                ? pageRatios[i] : DEFAULT_RATIO;
        if (!autoCrop) return base;
        AutoCrop.Rect r = cropCache.get(i);
        if (r == null || r.width() <= 0 || r.height() <= 0) return base;
        float cr = r.height() / (float) r.width();
        return cr > 0.05f ? cr : base;
    }

    /**
     * 第 i 页上方的间距（px）。
     *
     * <p>1.15.1：漫画长图的相邻切片返回 0，直接贴紧；其它页保持原来的
     * 「2 × gapPx」，行为与改动前一致。
     */
    private float gapBefore(int i) {
        if (i > 0 && engine != null) {
            int px = engine.pageGapBefore(i);
            if (px >= 0) return px;
        }
        return gapPx * 2;
    }

    /** 只用已缓存的比例数组计算位置，不访问 renderer */
    void computeLayout() {
        if (pageCount == 0 || pageRatios == null) return;
        if (pageTops == null || pageTops.length != pageCount) {
            pageTops = new float[pageCount];
            pageHeights = new float[pageCount];
        }
        float vw = Math.max(getWidth(), 1);
        // 1.14.12 / E6：页间距改为可配置档位（原来写死 2%）。
        // 默认档「标准」= 0.02f，与改动前完全一致。
        gapPx = vw * gapRatio();
        float y = gapPx;
        for (int i = 0; i < pageCount; i++) {
            pageHeights[i] = vw * effectiveRatio(i);
            pageTops[i] = y;
            y += pageHeights[i];
            if (i + 1 < pageCount) y += gapBefore(i + 1);
        }
        contentH = y + gapPx;
        clampScroll();
        if (Debug.ON) Debug.log("computeLayout: vw=" + vw + " contentH=" + contentH
                + " h0=" + (pageHeights.length > 0 ? pageHeights[0] : -1)
                + " top0=" + (pageTops.length > 0 ? pageTops[0] : -1));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (Debug.ON) Debug.log("onSizeChanged " + ow + "x" + oh + " -> " + w + "x" + h + " pages=" + pageCount);
        if (engine != null && pageCount > 0 && w > 0 && h > 0) {
            if (w != ow || !layoutReady) {
                boolean firstLayout = !layoutReady;
                initCache();
                computeLayout();
                layoutReady = true;
                if (firstLayout) {
                    applyPendingPosition();
                } else if (w != ow && vertical && pageTops != null && current < pageTops.length) {
                    scrollY = pageTops[current] * scale;
                }
            }
            // Height-only changes leave the page-relative position where the user read it.
            clampScroll();
            invalidate();
        }
    }

    void clampScroll() {
        float max = Math.max(0, contentH * scale - getHeight());
        scrollY = Math.max(0, Math.min(max, scrollY));
    }

    boolean isAtVerticalEnd() {
        return vertical && isAtEnd();
    }

    // ==================== 渲染线程 ====================

    /** 启停与取任务共用 taskLock。上一本还在渲染时，新打开请求直接排在其收尾之后。 */
    private boolean startRenderThread() {
        synchronized (taskLock) {
            renderRunning = true;
            if (renderThread != null) return true;
            try {
                renderThread = new Thread(this::renderLoop, "pdf-render");
                renderThread.setPriority(Thread.NORM_PRIORITY - 1);
                renderThread.start();
                return true;
            } catch (RuntimeException | OutOfMemoryError failure) {
                renderThread = null;
                renderRunning = false;
                return false;
            }
        }
    }

    /** 提交控制类任务（只在渲染线程内执行，串行访问 renderer） */
    private void submitTask(Runnable r) {
        synchronized (taskLock) {
            if (!renderRunning) return;
            tasks.addLast(r);
            taskLock.notifyAll();
        }
    }

    private void closePendingOpen() {
        PdfEngine pending;
        synchronized (taskLock) {
            pending = pendingOpenedEngine;
            pendingOpenedEngine = null;
        }
        if (pending != null) { try { pending.close(); } catch (Throwable ignored) { } }
    }

    private void renderLoop() {
        while (true) {
            PdfEngine retired;
            Runnable task = null;
            int pageToRender = -1;
            int jobGen = 0;
            synchronized (taskLock) {
                while (renderRunning && retiredEngines.isEmpty() && tasks.isEmpty() && pageJobs.isEmpty()) {
                    // 关闭和切卷只用标志与队列通知。中断不能让持有 native 句柄的线程直接退出。
                    try { taskLock.wait(); } catch (InterruptedException ignored) { }
                }
                retired = retiredEngines.pollFirst();
                if (retired == null) {
                    if (!renderRunning) {
                        // 与 startRenderThread 原子交接。释放锁后本线程不再访问引擎或队列。
                        renderThread = null;
                        return;
                    }
                    task = tasks.pollFirst();
                    if (task == null) {
                        RenderQueue.Job job = pageJobs.poll();
                        if (job != null && job.gen == renderGen
                                && (!suppressRender || job.page == suppressAllowPage)) {
                            pageToRender = job.page;
                            jobGen = job.gen;
                        }
                    }
                }
            }
            try {
                if (retired != null) {
                    retired.close();
                } else if (task != null) {
                    task.run();
                } else if (pageToRender >= 0) {
                    runRenderJob(pageToRender, jobGen);
                }
            } catch (Throwable t) {
                // ⚠️ 1.14.12（C5）：这里原来是 `catch (Throwable ignored)` ——
                // 循环继续是对的（一页炸了不该拖垮整个渲染线程），但**毫无痕迹**
                // 就是说不过去：某一页反复抛异常时，画面表现为「这页永远灰块」，
                // 而日志里什么都没有。本机 logcat 被厂商禁用，Debug 是唯一出口。
                //
                // 只记日志，不改变任何控制流（仍继续循环）。
                renderErrorCount++;
                if (Debug.ON) {
                    Debug.log("renderLoop 任务异常（累计 " + renderErrorCount + "）: " + t);
                    // 反复炸说明不是偶发，落盘别等 buffer
                    if (renderErrorCount <= 5 || renderErrorCount % 50 == 0) Debug.flush();
                }
            }
        }
    }

    /** 在渲染线程内渲一页并放进缓存 */
    private void runRenderJob(int index, int gen) {
        if (!renderRunning) return;
        if (gen != renderGen) return;                     // 期间又跳转了，作废
        LruCache<Integer, Bitmap> currentCache = cache;
        if (currentCache != null && currentCache.get(index) != null) return;
        // 登记「正在渲」，避免在位图落地前的空窗期被重复排队。
        // ⚠️ 必须用 try/finally 兜底：下面任何一条提前 return（渲染失败、
        // 代际变了、线程要停了）都要把它摘掉，否则这一页会被永久卡住再也不渲。
        synchronized (taskLock) {
            if (!renderRunning || gen != renderGen) return;
            inFlight.add(index);
        }
        boolean handedOff = false;      // 是否已交给主线程（交给它之后由那个 post 负责摘）
        try {
            final boolean hadCrop = cropCache.containsKey(index);

            // ⚠️ 这里**别再想着加「先渲低清预览顶一下」**——实测过，是负优化：
            //    预览 1.49M 像素 = 333ms，全清 9.0M 像素 = 308ms，
            //    像素少 6 倍却不更快。hayro 的耗时由**内容流解释**决定，
            //    跟分辨率基本无关。加预览只会白花 333ms 把全清推迟到 641ms。
            //    真正的加速手段只有：不渲用不上的页、把要看的页排在队首。
            Bitmap bm = renderPageBitmap(index, gen);
            if (bm == null) return;
            if (!renderRunning) { bm.recycle(); return; }
            // 渲完了再复核一次代际：这期间用户可能已经划走了
            if (gen != renderGen) { bm.recycle(); return; }

            // ⚠️ 顺序至关重要：**先重排、再让位图进缓存**。
            //
            // 老代码反过来了——位图先 put 进缓存，重排却在另一个 post 里晚一帧。
            // 那一帧里：位图已经裁过（比例变小），而排版还是旧页高，
            // drawPage 会把它按宽度缩小、垂直居中，于是它比邻页窄一圈还偏了位置；
            // 下一帧排版跟上，它突然跳回去——**相邻那页看着就是在闪**。
            //
            // 现在合成一个 post：排版更新和位图入缓存发生在同一次主线程消息里，
            // 中间帧根本不存在。
            final Bitmap ready = bm;
            final boolean needRelayout = autoCrop && !hadCrop && cropCache.containsKey(index);
            // ⚠️ 把「交付时的代际」捕获进闭包（1.9.8 修的真 bug）。
            //
            // 上面 :1345 那次 `gen != renderGen` 复核发生在 **post 之前**，
            // 一旦进了主线程消息队列就无法撤销。而 post 执行时又只判
            // `engine != null && pageCount != 0` —— 换文档后这两个条件**依然成立**
            // （新书也是非空、页数非零），于是旧文档的位图被塞进新书的 cache[index]。
            //
            // 结合 open() 里新增的 beginJump()：换文档 → renderGen 自增 →
            // 这个迟到的 post 执行时 genAtPost != renderGen，位图被丢弃。
            final int genAtPost = gen;
            handedOff = true;
            // ⚠️ 用显式主线程 Handler，不用 View.post()。
            //
            // View.post() 在「视图未 attach」时会把 Runnable 塞进
            // HandlerActionQueue，等 attach 时才真正投递。而渲染线程调 post()
            // 的时机完全可能早于（或恰好卡片在）attach 边缘 —— 那种情况下
            // 位图会**一直卡在队列里**：既没进缓存，也没人摘 inFlight，
            // 于是 onDraw 每帧都认为「这页没渲」，无限重渲同一页。
            // 加密 PDF 解密慢、open 耗时多，正好容易卡进这个窗口（实测 261 次重渲）。
            // 用主线程 Handler 直接投递就没有 attach 依赖，行为确定。
            MAIN_HANDLER.post(() -> {
                try {
                    if (genAtPost != renderGen) {
                        // 期间换过文档（或又跳转了）：这张图属于旧状态，丢掉
                        ready.recycle();
                        return;
                    }
                    if (engine != null && pageCount != 0) {
                        if (needRelayout) recomputeLayoutKeepingPosition();   // ① 排版先跟上
                        if (cache != null) cache.put(index, ready);           // ② 位图再进缓存
                        invalidate();
                        // ③ 「屏幕上有真像素了」通知一次（1.11.3）。
                        //
                        // 必须排在这两步**之后**：位图进缓存并触发重绘，
                        // 这一次重绘就会把这页真的画上屏；宿主收到回调时，
                        // 屏幕上拿到的才是画面而不是黑底。
                        // （1.13.7 去毛玻璃后宿主不再拿它重采样，时序依旧成立。）
                        //
                        // 判 index == current：只有落在当前页上的位图才算
                        // 「用户看得见的那一页」。预渲染的邻页不算 —— 屏幕正中
                        // 还是占位块，这时候让宿主重采玻璃同样糊出黑条。
                        if (index == current) notifyFirstPageReady();
                    } else {
                        try { ready.recycle(); } catch (Throwable ignored) { }
                    }
                } finally {
                    synchronized (taskLock) { if (gen == renderGen) inFlight.remove(index); }
                }
            });
        } finally {
            // 没能交出去（上面提前 return 了）就地摘掉
            if (!handedOff) {
                synchronized (taskLock) { if (gen == renderGen) inFlight.remove(index); }
            }
        }
    }

    /** 比例属于整份文档。翻页只替换待定位位置，不能取消文档唯一的一次比例读取。 */
    private void submitRatioTask() {
        final int document = openSeq;
        final PdfEngine opened = engine;
        final int count = pageCount;
        submitTask(() -> {
            float[] ratios = new float[count];
            for (int i = 0; i < count; i++) {
                if (document != openSeq) return;
                try {
                    ratios[i] = opened.pageRatio(i);
                } catch (Throwable ignored) {
                    ratios[i] = DEFAULT_RATIO;
                }
            }
            MAIN_HANDLER.post(() -> {
                if (document != openSeq || engine != opened || count != pageCount) return;
                pageRatios = ratios;
                ratiosReady = true;
                if (cache != null) cache.evictAll();
                if (layoutReady) {
                    computeLayout();
                    applyPendingPosition();
                }
                invalidate();
            });
        });
    }

    /** 首次布局和比例回调可能按任意顺序到达。等两者就绪再消费最后一次跳转。 */
    private void applyPendingPosition() {
        if (!isPositionReady()) return;
        float[] pending = pendingRestore;
        pendingRestore = null;
        if (pending != null) current = Math.max(0, Math.min(pageCount - 1, (int) pending[0]));
        if (vertical) {
            float ratio = pending == null ? 0f : pending[1];
            scrollY = (pageTops[current] + Math.max(1f, pageHeights[current]) * ratio) * scale;
            clampScroll();
        }
        enqueueRender(current, true);
        if (listener != null) listener.onPageChanged(current, pageCount);
        dumpPosition("afterRestore");
    }

    /** 渲染循环里任务的异常累计次数（1.14.12 / C5，仅诊断用） */
    private volatile int renderErrorCount = 0;

    private void enqueueRender(int index, boolean priority) {
        if (index < 0 || index >= pageCount) return;
        if (!ratiosReady || !renderRunning) return;
        // 命中缓存立即返回：避免 onDraw 100% 命中时每帧抢 6-10 次 taskLock
        LruCache<Integer, Bitmap> c = cache;
        if (c != null && c.get(index) != null) return;
        // 拖动定位期间只放行「用户停下来的那一页」，其余过路页不排
        if (suppressRender && index != suppressAllowPage) return;
        synchronized (taskLock) {
            if (failedPages.contains(index) || inFlight.contains(index)) return;
            if (Debug.ON) Debug.log("enqueue 第 " + (index + 1) + " 页 pri=" + priority
                    + " gen=" + renderGen + " suppress=" + suppressRender);
            int dist = priority ? 0 : Math.abs(index - current);
            pageJobs.offer(index, renderGen, dist);
            taskLock.notifyAll();
        }
    }

    /**
     * 开始一次「跳转」：作废所有在途渲染任务，并让后续请求带上新代际。
     *
     * <p>调用时机：翻页、跳页、拖进度条、恢复位置。
     */
    private void beginJump() {
        synchronized (taskLock) {
            renderGen++;
            inFlight.clear();
            pageJobs.clear();
        }
    }

    /**
     * 拖动定位期间抑制渲染（拖进度条时开关）。
     *
     * <p>拖动时屏幕上是过路页，渲一张要一两百毫秒、渲完立刻被划走——
     * 纯属浪费，还占着渲染线程。抑制期间队列里的任务会被丢弃，
     * 松手后再统一渲当前可见页（{@link #endSuppressRender} 里触发）。
     */
    public void setSuppressRender(boolean on) {
        suppressRender = on;
        if (on) {
            // 抑制期间不保留任何待渲页——它们都是过路页
            synchronized (taskLock) {
                pageJobs.clear();
            }
            suppressAllowPage = -1;
            // ⚠️ lastDragTarget 必须一起复位（1.9.1 修）。
            // 原来只在 else 分支复位，而 else 分支实际是**死代码**
            // （PdfActivity 只调 setSuppressRender(true)/endSuppressRender()，
            // 从不调 setSuppressRender(false)）。
            // 后果：上一次拖到第 7 页留下的 lastDragTarget=6，这次再拖过第 7 页时
            // noteDragTarget 被 `if (page == lastDragTarget) return;` 挡掉，
            // 150ms 的「提前渲目标页」不再触发 → 松手后黑屏时间变长。
            lastDragTarget = -1;
        } else {
            // 松手：撤掉「只放行一页」的限制
            suppressAllowPage = -1;
            lastDragTarget = -1;
            if (pendingTargetJob != null) {
                removeCallbacks(pendingTargetJob);
                pendingTargetJob = null;
            }
        }
    }

    /**
     * 拖动定位过程中，手指停在某页上时调用（由进度条那边节流后触发）。
     *
     * <p>延迟 {@link #TARGET_SETTLE_MS} 毫秒后如果还停在这一页，
     * 就提前把它渲上——这样松手时往往已经准备好了，不用等。
     * 手指继续动就会重排这个任务。
     *
     * <p>⚠️ 这里做了「同一页不重复排」的判断：拖动时 `onProgressChanged`
     * 触发非常密（实测 1 秒内 95 次），每次都无条件 remove+postDelayed
     * 会造成大量主线程消息抖动。
     */
    public void noteDragTarget(final int page) {
        if (!suppressRender) return;
        if (page == lastDragTarget) return;      // 还是同一页，别折腾
        lastDragTarget = page;
        if (pendingTargetJob != null) removeCallbacks(pendingTargetJob);
        pendingTargetJob = () -> {
            pendingTargetJob = null;
            if (!suppressRender) return;
            suppressAllowPage = page;
            enqueueRender(page, true);
        };
        postDelayed(pendingTargetJob, TARGET_SETTLE_MS);
    }

    /** 上一次「拖动停顿」的页，避免同一页重复排任务 */
    private int lastDragTarget = -1;

    /**
     * 解除渲染抑制：作废旧的过路页任务，并立刻渲当前可见页。
     *
     * <p>这是「拖完黑屏等一会」的修复关键——松手后不等 onDraw 慢慢来，
     * 直接以新代际把当前页排到队首。
     */
    public void endSuppressRender() {
        suppressRender = false;
        beginJump();
        // 不指望 onDraw 来触发——直接点名渲当前页，最短路径。
        // 「拖完黑屏要等一会」就是这里修的：松手即刻排队，不等下一帧。
        final int p = Math.max(0, Math.min(pageCount - 1, current));
        if (Debug.ON) Debug.log("endSuppress: 解除抑制，直接请求第 " + (p + 1) + " 页");
        enqueueRender(p, true);
        if (getWidth() > 0) invalidate();
    }

    /** 在渲染线程内渲染一页位图 */
    private Bitmap renderPageBitmap(int index, int gen) {
        final PdfEngine e = engine;
        if (e == null) return null;

        float[] ratios = pageRatios;
        float ratio = ratios != null && index < ratios.length ? ratios[index] : DEFAULT_RATIO;
        if (!(ratio > 0.05f)) ratio = DEFAULT_RATIO;

        int vw = Math.max(getWidth(), 1);
        // ⚠️ 1.14.12（E1）：**不再按固定 2400 像素宽封顶**。
        //
        // 原来 `min(2400, vw*scale)`，而绘制宽是 `vw*scale`。1080 宽屏放大 3 倍
        // 要画 3240px，位图却只有 2400px → 像素被拉大 35%；放大到上限 6 倍
        // 时被拉大 170%，字糊成一片。这是本清单里最可量化的体验缺陷。
        //
        // 现在按「视口需求」取宽，再由下面两道闸（设备位图上限 / 像素预算）
        // 收敛。低缩放档位的行为与原来完全一致（vw*scale <= 2400 时两者同值）；
        // 只有超过 2400 的高缩放档才真正变清晰。
        // F7：质量档位给「位图宽相对视口」的倍数上限。
        //   省内存 1.5x / 标准 2.2x（= 1.14.11 的 2400 上限在 1080 屏上的等效值）/
        //   高清 4x（即 E1 后的按需策略）。真上限仍由下面两道闸收紧。
        int wantW = (int) Math.max(320, vw * scale);
        int capW = (int) Math.max(320, vw * qualityMaxScale());
        int bw = Math.min(wantW, capW);
        int bh = Math.max(1, (int) (bw * ratio));

        // 1.15.0：图片漫画按「源宽」封顶。
        // 图片是固定分辨率的，放大只是把同一批像素拉大，白烧内存与解码时间。
        // PDF 引擎的 sourceWidth() 返回 -1，这段对 PDF 完全不生效。
        int srcW = e.sourceWidth(index);
        if (srcW > 0 && bw > srcW) {
            bw = srcW;
            bh = Math.max(1, (int) (bw * ratio));
        }

        // 1.14.11 / L11：夹到设备实际的位图尺寸上限。
        //
        // 原来只按 2400 像素宽 + 9M 像素预算限制，**没问设备能画多大位图**。
        // 老 GPU 的 GL_MAX_TEXTURE_SIZE 常见是 4096，说明只保证到 4096×4096；
        // 超过时 Bitmap 能创建成功（在普通内存里），但上传纹理失败 →
        // 那一页永远画不出来（白块），且不会抛异常，很难查。
        //
        // 这里用 Canvas.getMaximumBitmapWidth/Height（API 14+）读取真实上限，
        // 取不到就退回 4096（保守值，覆盖绝大多数设备）。
        try {
            int maxW = canvasMaxBitmapWidth();
            int maxH = canvasMaxBitmapHeight();
            if (bw > maxW || bh > maxH) {
                float k = Math.min(maxW / (float) bw, maxH / (float) bh);
                bw = Math.max(1, (int) (bw * k));
                bh = Math.max(1, (int) (bh * k));
                if (Debug.ON) Debug.log("renderPage " + index + " 夹到位图上限 " + maxW + "x" + maxH
                        + " -> " + bw + "x" + bh);
            }
        } catch (Throwable ignored) {
            // 读不到就按原尺寸走，不因为「查不到限制」而拒绝渲染
        }

        // 长条页（漫画拼接，比例可达 1:13）：按像素预算等比收缩，保持宽高比
        long budget = Math.min(MAX_PAGE_PIXELS,
                Math.max(2_000_000L, Runtime.getRuntime().maxMemory() / 16));
        if ((long) bw * bh > budget) {
            float k = (float) Math.sqrt(budget / ((double) bw * bh));
            bw = Math.max(1, (int) (bw * k));
            bh = Math.max(1, (int) (bh * k));
        }

        if (Debug.ON) Debug.log("renderPage " + index + " bw=" + bw + " bh=" + bh + " ratio=" + ratio);

        Bitmap bm;
        try {
            // 两个引擎都要求 ARGB_8888
            bm = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError err) {
            if (Debug.ON) Debug.log("renderPage " + index + " OOM at " + bw + "x" + bh + ", shrinking");
            Debug.flush();          // OOM 之后随时可能被杀，这条必须落盘
            LruCache<Integer, Bitmap> currentCache = cache;
            if (currentCache != null) currentCache.evictAll();
            try {
                bm = Bitmap.createBitmap(Math.max(1, bw / 2), Math.max(1, bh / 2),
                        Bitmap.Config.ARGB_8888);
                bw = bm.getWidth();
                bh = bm.getHeight();
            } catch (OutOfMemoryError err2) {
                if (Debug.ON) Debug.log("renderPage " + index + " OOM again, give up");
                Debug.flush();
                // 连续两次 OOM：这一页在当前缩放档下就是渲不出来。
                // 记进失败名单，否则 onDraw 每帧都会再试一遍（见 failedPages）。
                markRenderFailed(index, gen);
                return null;
            }
        }

        boolean ok;
        try {
            ok = e.render(index, bm);
        } catch (Throwable t) {
            if (Debug.ON) Debug.log("renderPage " + index + " threw: " + t);
            Debug.flush();
            ok = false;
        }
        if (!ok) {
            // 1.14.11 / H3：区分「native panic」和「普通渲染失败」。
            // panic 说明 hayro 内部出问题了（已被 catch_unwind 拦住，进程还在），
            // 这条日志值得单独点名。
            if (Debug.ON) {
                Debug.log("renderPage " + index
                        + (e.lastRenderPanicked() ? " PANIC（native 内部异常，已拦下）" : " FAILED"));
            }
            Debug.flush();
            bm.recycle();
            // 引擎明确说这页渲不了（PDF 损坏 / 解码失败）：记进名单。
            // 不记的话，用户每一次滚动、每一次重绘都会让这页重跑一遍完整渲染
            // —— 而它注定失败。
            markRenderFailed(index, gen);
            return null;
        }

        // 自动裁白边：检测出内容边界就裁掉多余的空白（动图页跳过，避免后续帧被首帧裁边切掉）
        if (autoCrop && !(e instanceof ComicEngine
                && ((ComicEngine) e).animatedPageType(index) != ImageHeaderProbe.ANIM_NONE)) {
            AutoCrop.Rect r = AutoCrop.detect(bm);
            if (r != null) {
                // ⚠️ 只有「裁边结果真的变了」才值得更新缓存并触发重排。
                //
                // 之前这里无条件 put + 触发重排，形成死循环：
                //   renderPage → cropCache.put → 上层判定"有新裁边" → recomputeLayout
                //   → invalidate → 又 renderPage → 又 put → …
                // 同一页同一尺寸的裁边结果本来就不会变，比较一下就能掐断。
                AutoCrop.Rect old = cropCache.get(index);
                boolean changed = old == null
                        || old.left != r.left || old.top != r.top
                        || old.right != r.right || old.bottom != r.bottom;
                if (changed) {
                    synchronized (taskLock) {
                        if (gen == renderGen && autoCrop) cropCache.put(index, r);
                    }
                    if (Debug.ON) Debug.log("autoCrop page " + index + " -> " + r.width() + "x" + r.height());
                }
                // ⚠️⚠️ **不再复制位图**（1.14.11 / M3）。
                //
                // 原来这里（含 else 分支）每次都 createBitmap 复制一张裁过的、
                // 再 recycle 原图 —— 9MP 页面瞬间 68MB 峰值，正是 OOM 触发点，
                // 而且复制在渲染线程同步做，推迟这一页上屏。
                //
                // 现在位图保持整页，cropCache 的 Rect 由 drawPage 当 srcRect 用。
            }
        }

        if (Debug.ON) Debug.log("renderPage " + index + " ok " + bm.getWidth() + "x" + bm.getHeight());
        return bm;
    }

    // ==================== 绘制 ====================

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

        if (!layoutReady && engine != null && pageCount > 0
                && getWidth() > 0 && getHeight() > 0) {
            initCache();
            computeLayout();
            layoutReady = true;
            applyPendingPosition();
        }

        // ⚠️⚠️ 兜底：保证 cache 一定建过（1.9.2 修的严重 bug）。
        //
        // 原来只有上面那个分支会 initCache()，而它的前提是 !layoutReady。
        // 可是 layoutReady 也会被 onSizeChanged / open 里的 computeLayout 置 true
        // —— 而 onSizeChanged 在**窗口一布局就触发**，远早于 PDF 打开完成
        // （open 是异步的、加密 PDF 还要先弹密码框输密码）。
        // 于是出现：onSizeChanged → layoutReady=true（但那时 engine 还是 null，
        // initCache 没跑）→ 用户输完密码 open 成功 → onDraw 里 !layoutReady 已为假
        // → **cache 永远是 null** → runRenderJob 渲好的位图 `if (cache != null) put`
        // 直接跳过 → 一个像素都进不了缓存 → onDraw 每帧都认为「这页没渲」
        // → 无限重渲同一页（实测加密 PDF 几秒内 200+ 次），画面始终是占位黑块。
        //
        // 判据用 `cache == null`：幂等，建过就直接跳过，零成本。
        if (cache == null && engine != null && pageCount > 0
                && getWidth() > 0 && getHeight() > 0) {
            initCache();
        }
        if (!maxBitmapMeasured) {
            maxBitmapMeasured = true;
            int mw = canvas.getMaximumBitmapWidth();
            int mh = canvas.getMaximumBitmapHeight();
            if (mw > 0) maxBitmapW = mw;
            if (mh > 0) maxBitmapH = mh;
        }
        if (engine == null || pageCount == 0 || pageTops == null) {
            if (!warned) { warned = true; if (Debug.ON) Debug.log("onDraw skip: e=" + (engine!=null) + " n=" + pageCount + " tops=" + (pageTops!=null) + " ready=" + layoutReady + " " + getWidth() + "x" + getHeight()); }
            return;
        }
        if (!drewOnce) { drewOnce = true; if (Debug.ON) Debug.log("onDraw first draw: " + getWidth() + "x" + getHeight() + " pages=" + pageCount + " ready=" + layoutReady); }

        if (flinging) {
            if (scroller.computeScrollOffset()) {
                if (vertical) {
                    float previousY = scrollY;
                    scrollY = scroller.getCurrY();
                    clampScroll();
                    if (continueFromVerticalSwipe && scrollY > previousY && isAtVerticalEnd()) {
                        continueFromVerticalSwipe = false;
                        int finishedDocument = openSeq;
                        // 让当前帧完成绘制，再打开下一卷。
                        MAIN_HANDLER.post(() -> {
                            if (finishedDocument == openSeq && !autoReading && isAtVerticalEnd()) notifyReachEnd();
                        });
                    }
                } else {
                    panX = scroller.getCurrX();
                    clampPanX();
                }
                postInvalidateOnAnimation();
            } else {
                flinging = false;
            }
        }

        // 自动阅读（纵向）：每帧推进一点，再排下一帧（1.14.1）。
        // 放在 fling 之后、updateCurrentByScroll() 之前 —— 这一帧画的必须是
        // 推进后的位置，否则页码和画面会差一帧。
        if (autoReading && vertical) {
            if (advanceAutoScroll()) postInvalidateOnAnimation();
        }

        // ⚠️ 每帧同步页码（1.9.1 新增，这是「右下角页码更新不及时」的正解）。
        //
        // 原来 current 只在「抬手且手指完全没移动」时刷一次
        // （onTouchEvent 的 ACTION_UP 分支），于是滚动、惯性滑动、
        // 进度条拖动全程 current 都是**冻结的旧值**。
        // 表现就是：底栏（走 getPosition，准）显示 18 / 20，
        // 右下角角标（走 current）还停在 1 / 20，按「下一页」还会倒退。
        //
        // 放在 onDraw 里而不是 onScroll：惯性 fling 期间没有 onScroll，
        // 但每一帧都会重绘，这里是唯一能覆盖全部滚动路径的位置。
        // 代价是每帧一次二分（O(log n)），相比一帧的绘制开销可以忽略。
        if (vertical) updateCurrentByScroll();

        visibleAnimDist.clear();
        animatedFrameSeq++;
        if (vertical) drawVertical(canvas);
        else drawHorizontal(canvas);
        reconcileAnimatedAfterDraw();
        drawHud(canvas);
    }

    private void initCache() {
        if (cache != null) return;

        // ⚠️ 缓存预算必须装得下「同时需要的那几页」，否则会无限重渲。
        //
        // 踩过的坑（长条漫画页实测）：一张 825×10897 的位图 = 34MB，
        // 而预算只有 68MB → 只装得下 2 张。可程序同时要 4 张
        // （可见 2 页 + 上下各预取 1 页），于是：
        //   渲染第 6 页 → 放进缓存 → 渲染第 9 页 → 把第 6 页挤掉
        //   → onDraw 发现第 6 页没了 → 又请求渲染 → 又把第 9 页挤掉 → …
        // 实测 43 秒内第 6/9 页各渲染 46 次，永不停止（费电 + 位置漂）。
        //
        // 现在按「6 张长条页」定预算：4 张给当前需求，2 张余量防抖。
        // 上限仍是 maxMemory/3，避免小内存机器上把堆吃光。
        long perLongPage = MAX_PAGE_PIXELS * 4L;                 // 单张长条页字节数
        long want = Math.max(perLongPage * 6, 48L * 1024 * 1024);
        // ⚠️ 1.14.11 / M2：预算不再只看 maxMemory/3。
        //
        // 清单里开了 largeHeap，"maxMemory/3" 会被抬到 ~170MB 量级——
        // 位图缓存长期占着这么大一块，进程在后台时更容易被 LMK 挑中，
        // 用户回来就得重新解析整本书。
        //
        // 四条上限取最小：
        //   ① want            —— 按「6 张长条页」算出来的需求
        //   ② 物理内存 / 8     —— 低内存机别被 singleApp 吃太多
        //   ③ 128MB 硬上限     —— 高内存机也不无节制
        //   ④ maxMemory / 3   —— 硬约束（不能把 Java 堆吃光），必须最后夹一次
        final long physical = physicalMemoryBytes();
        final long HARD_CAP = 128L * 1024 * 1024;
        final long FLOOR = 48L * 1024 * 1024;
        final long heapCap = Runtime.getRuntime().maxMemory() / 3;
        long budget = Math.min(want, HARD_CAP);
        if (physical > 0) budget = Math.min(budget, physical / 8);
        budget = Math.max(budget, Math.min(FLOOR, heapCap));
        budget = Math.min(budget, heapCap);

        if (Debug.ON) Debug.log("initCache: maxMemory=" + (Runtime.getRuntime().maxMemory() / 1048576) + "MB"
                + " 单张长条页≈" + (perLongPage / 1048576) + "MB"
                + " budget=" + (budget / 1048576) + "MB"
                + " 可装≈" + (budget / Math.max(1, perLongPage)) + " 张");

        if (budget >= 8L * 1024 * 1024) {
            cache = new LruCache<Integer, Bitmap>((int) budget) {
                @Override protected int sizeOf(Integer k, Bitmap v) { return v.getByteCount(); }
            };
            return;
        }
        int w = Math.max(getWidth(), 720);
        long perPage = (long) w * (int) (w * DEFAULT_RATIO) * 4L;
        int pages = Math.max(4, Math.min(10, (int) (28_000_000L / Math.max(1, perPage))));
        int bytes = (int) Math.min(40L * 1024 * 1024,
                Math.max(12L * 1024 * 1024, perPage * pages));
        cache = new LruCache<Integer, Bitmap>(bytes) {
            @Override protected int sizeOf(Integer k, Bitmap v) { return v.getByteCount(); }
        };
    }

    /**
     * 设备物理内存字节数（1.14.11 / M2）。
     *
     * <p>用 {@code ActivityManager.MemoryInfo.totalMem}——「整机物理内存」，
     * 不受 largeHeap 影响，正是算缓存预算该看的口径。
     *
     * @return 取不到时返回 0（调用方按兜底逻辑处理）
     */
    private long physicalMemoryBytes() {
        Object svc = getContext().getSystemService(android.content.Context.ACTIVITY_SERVICE);
        if (!(svc instanceof android.app.ActivityManager)) return 0L;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) svc;
            android.app.ActivityManager.MemoryInfo info =
                    new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            return info.totalMem;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 系统内存紧张时释放位图缓存（1.14.11 / M2）。
     *
     * <p>为什么必须有：原来全工程 0 处 onTrimMemory，切后台后位图一直躺在
     * Java 堆里，被 LMK 杀掉后回来要重新解析整本书。主动交还缓存，
     * 进程更可能活下来，回来只需重渲可见页。
     *
     * @return true = 真的释放了东西（供宿主记日志/调试验证）
     */
    public boolean trimMemory(int level) {
        boolean clear = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
        if (!clear) return false;
        boolean freed = false;
        LruCache<Integer, Bitmap> c = cache;
        if (c != null) {
            int before = c.size();
            c.evictAll();
            freed = before > 0;
            if (Debug.ON) Debug.log("trimMemory level=" + level + " 释放位图缓存 " + before + " 字节");
        }
        if (!animatedPages.isEmpty()) {
            clearAnimatedPages();
            freed = true;
        }
        // 保留 cropCache（仅几 KB 小 Rect），避免切回阅读页时页面比例跳变导致滚位漂移
        return freed;
    }

    private int firstVisible(float minY) {
        int lo = 0, hi = pageCount - 1, ans = pageCount - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (pageTops[mid] + pageHeights[mid] >= minY) { ans = mid; hi = mid - 1; }
            else lo = mid + 1;
        }
        return ans;
    }

    private void drawVertical(Canvas canvas) {
        final int vw = getWidth(), vh = getHeight();
        final float sc = scale, sy = scrollY;

        float minY = sy / sc;
        float maxY = (sy + vh) / sc;

        int first = firstVisible(minY);
        int last = first;
        while (last < pageCount && pageTops[last] <= maxY) last++;
        last = Math.min(last, pageCount - 1);

        // 🔴 先请求**可见页**，再请求预取（1.10.0 修「滑快了加载不过来」）。
        //
        // 原来的顺序是反的：先塞 4 个预取任务（上下各 2 页），
        // 可见页的请求藏在下面 drawPage() 里、要等画到它才调。
        // 急速滑动时每帧都要先过一遍预取，可见页反而排在队尾 ——
        // 加上一页要渲一两百毫秒，就表现为「划快了当前页是空白的，等一会儿才出来」。
        //
        // 现在先点名请求可见页（priority=true 让 dist=0），
        // 预取仍然在后面，但已经不会抢占可见页的位置。
        for (int i = first; i <= last; i++) {
            enqueueRender(i, i == current);
        }

        // 预取：上下各 2 页。
        //
        // 原来是各 1 页，翻页时会「先看到灰色占位块、位图到了才弹出来」——
        // 长条页一张要渲一两百毫秒，滑快一点预取那页还没好，看着就是闪。
        // 加宽到 2 页，翻页时多半已经准备好了。
        //
        // ⚠️ 但**长条页要收回到 1 页**（1.14.2）：一张 9M 像素的位图就是 34MB，
        // 缓存预算 36MB×6 ≈ 5~6 张（见 initCache）。可见 2~3 页 + 上下各 2 页
        // = 7 张，装不下 → LRU 把**还在屏幕上**的那张挤掉 → 下一帧它变回占位块
        // → onDraw 又请求重渲 → 又挤掉别人，来回抖。
        // 这正是 initCache 注释里记过的那次「43 秒内第 6/9 页各渲 46 次」。
        // 判据用「当前页比屏幕还高」：那必然是长条页，一屏只看得下它自己，
        // 多预取就是纯浪费预算。
        final boolean longPage = pageHeights != null && current >= 0
                && current < pageHeights.length && pageHeights[current] > getHeight();
        final int prefetch = longPage ? 1 : 2;
        for (int k = prefetch; k >= 1; k--) {
            if (first - k >= 0) enqueueRender(first - k, false);
            if (last + k < pageCount) enqueueRender(last + k, false);
        }

        for (int i = first; i <= last; i++) {
            float top = pageTops[i] * sc - sy;
            float pw = vw * sc;
            float ph = pageHeights[i] * sc;
            float left = (vw - pw) / 2f;
            float x0 = Math.max(left, 0), x1 = Math.min(left + pw, vw);
            float y0 = Math.max(top, 0), y1 = Math.min(top + ph, vh);
            if (x1 <= x0 || y1 <= y0) continue;
            canvas.save();
            canvas.clipRect(x0, y0, x1, y1);
            drawPage(canvas, i, left, top, pw, ph);
            canvas.restore();
        }
    }

    private void drawHorizontal(Canvas canvas) {
        final int vw = getWidth(), vh = getHeight();
        // 翻页位移 + 放大后的页内平移（panX 只在 scale>1 时才非零，见 clampPanX）
        float off = pageScrollX + panX;
        // 日式漫画从右往左读：下一页排在左边，所以方向系数取 -1。
        // 差值乘上它，左右顺序就整体镜像了（滑动手势那边同步处理）。
        final int dir = rtlPage ? -1 : 1;

        // 🔴 先请求当前页，再预取相邻页（1.10.0，与纵向同一处修复）。
        // 原来只有预取、当前页要靠下面 drawPage() 才请求，
        // 快速翻页时当前页排在 4 个预取任务后面 → 空白等渲染。
        enqueueRender(current, true);

        // 预取：翻页方向的**前后各 2 页**。
        //
        // 横向模式原来完全没有预取——只有 onDraw 画到某页时才请求它。
        // 翻页时下一页必然还没渲好，先看到灰块、再弹出图，
        // 这就是「一屏两张图时相邻那张会闪」。
        //
        // 注意横向模式的「下一页」方向跟 rtl 有关：
        // 从左往右读（dir=1）时下一页在右边（index 增大）；
        // 从右往左读（dir=-1）时下一页在左边，但**逻辑 index 还是增大**，
        // 所以预取永远取 i±k 即可，dir 只影响画在哪边。
        for (int k = 2; k >= 1; k--) {
            if (current + k < pageCount) enqueueRender(current + k, false);
            if (current - k >= 0) enqueueRender(current - k, false);
        }

        // ⚠️ 页面尺寸必须「等比装进视口」，不能只按高度算。
        //
        // 老代码是 `ph = vh*0.96*scale; pw = ph / ratio` —— 宽度方向**毫无约束**。
        // 屏幕 1116×2480、页面 ratio=1.414 时：
        //     ph = 2480*0.96 = 2380
        //     pw = 2380/1.414 = 1683        ← 比屏幕宽 567px
        //     left = (1116-1683)/2 = -284   ← 左右各被切掉 284px
        // 这就是「一张图片没显示完」。
        //
        // 而且相邻页的间距是 `vw*1.04 = 1161`，比 1683 还小 ——
        // 于是下一页从 x=877 起就压在屏幕右半部分；又因为循环是
        // `i = current-1 → current+1` 升序绘制，**后画的盖在上面**，
        // 当前页的右侧直接被下一张的内容替换掉。同一根因的第二个症状：
        // 「还会有另一张图的内容」。
        //
        // 正解：宽高两个方向谁更紧就用谁（contain）——
        //   fitW = min(可用宽, 可用高 / ratio)
        // 长条页（ratio 13）仍然是高度吃紧，行为跟原来一致；
        // 普通页（ratio<2.13）改成宽度吃紧，整页才完整可见。
        // 先按 scale=1 算 fit 再乘 scale，这样双指放大依然有效
        // （否则宽度被 availW 钉死，横向缩放会失效）。
        final float availW = vw * 0.96f;
        final float availH = vh * 0.96f;
        final float stride = vw * 1.04f;      // 与 settleHorizontal 保持一致

        // ⚠️ 绘制顺序：**当前页必须最后画**。
        //
        // 老代码按 `i = current-1 → current+1` 升序画，`current+1` 排在最后
        // 就盖在当前页上面。scale=1 且尺寸算对时两张本不该重叠，
        // 但用户双指放大（scale>1）后 pw 会超过 stride，相邻页必然压过来——
        // 那时升序绘制就等于「当前页的右半边被下一页的内容顶掉」。
        // 改成「先两边、后中间」，无论怎么放大，当前页永远在最上层。
        //
        // ⚠️ 用静态常量数组而不是 `new int[]{-1,1,0}`（1.9.1）：
        // 这是 onDraw 里的代码，每帧一次分配，滑动时每秒 60 次。
        // 量不大但完全没必要，且会让 GC 在滚动时更活跃。
        for (int d : DRAW_ORDER) {
            int i = current + d;
            if (i < 0 || i >= pageCount) continue;
            // ⚠️ 这里不请求 current（上面第 1908 行已经请求过了，且在预取之前）。
            // 只补请求 current±1 这两个「会露出边缘」的相邻页 ——
            // drawPage() 里已不再统一请求（见其注释），所以谁画谁负责。
            if (i != current) enqueueRender(i, false);
            float ratio = Math.max(0.05f, effectiveRatio(i));
            float fitW = Math.min(availW, availH / ratio);
            float pw = fitW * scale;
            float ph = pw * ratio;
            float left = (vw - pw) / 2f + dir * (i - current) * stride + off;
            float top = (vh - ph) / 2f;
            if (left > vw || left + pw < 0) continue;
            drawPage(canvas, i, left, top, pw, ph);
        }
    }

    private void drawPage(Canvas canvas, int index, float left, float top, float w, float h) {
        if (!(engine instanceof ComicEngine)) {
            drawPageBitmap(canvas, index, left, top, w, h);
            return;
        }
        byte animType;
        int pos = comicAnimTypes.indexOfKey(index);
        if (pos < 0) {
            animType = ImageHeaderProbe.ANIM_NONE;
            if (pendingComicAnims.size() < 6 && pendingComicAnims.add(index)) {
                requestComicAnimType(index, type -> {
                    byte resolved = type == null ? ImageHeaderProbe.ANIM_NONE : type;
                    comicAnimTypes.put(index, resolved);
                    pendingComicAnims.remove(index);
                    if (resolved != ImageHeaderProbe.ANIM_NONE) invalidate();
                });
            }
        } else {
            animType = (byte) comicAnimTypes.valueAt(pos);
        }

        boolean drewAnimated = false;
        if (animType != ImageHeaderProbe.ANIM_NONE && comicAnimAutoPlay
                && android.os.Build.VERSION.SDK_INT >= 28) {
            int centerDist = Math.round(Math.abs((top + h * 0.5f) - getHeight() * 0.5f)
                    + Math.abs((left + w * 0.5f) - getWidth() * 0.5f));
            visibleAnimDist.put(index, centerDist);
            android.graphics.drawable.Drawable animDrawable = animatedPages.get(index);
            if (animDrawable instanceof android.graphics.drawable.Animatable
                    && animDrawable.getIntrinsicWidth() > 0 && animDrawable.getIntrinsicHeight() > 0) {
                int iw = animDrawable.getIntrinsicWidth(), ih = animDrawable.getIntrinsicHeight();
                float s = Math.min(w / iw, h / ih);
                float dw = iw * s, dh = ih * s;
                float dx = left + (w - dw) / 2f, dy = top + (h - dh) / 2f;
                animBgPaint.setColor(nightInvert ? 0xFF000000 : 0xFFFFFFFF);
                canvas.drawRect(dx, dy, dx + dw, dy + dh, animBgPaint);
                int save = canvas.save();
                canvas.translate(dx, dy);
                canvas.scale(s, s);
                animDrawable.draw(canvas);
                canvas.restoreToCount(save);
                animatedTouchSeq.put(index, animatedFrameSeq);
                drewAnimated = true;
            }
        }
        if (!drewAnimated) {
            drawPageBitmap(canvas, index, left, top, w, h);
        }
        if (animType != ImageHeaderProbe.ANIM_NONE) {
            String badge = ImageHeaderProbe.badgeText(animType);
            if (badge != null) {
                float density = getResources().getDisplayMetrics().density;
                float x = Math.max(0, left) + 7 * density, y = Math.max(0, top) + 7 * density;
                if (x + 36 * density < left + w && y + 19 * density < top + h) {
                    ReaderImageViewer.drawBadge(canvas, gifBadge, x, y, density, badge);
                }
            }
        }
    }

    private void drawPageBitmap(Canvas canvas, int index, float left, float top, float w, float h) {
        Bitmap bm = cache == null ? null : cache.get(index);
        if (bm != null) {
            // ⚠️ 1.14.11 / M3：裁边不再复制位图，改成**绘制时按矩形取源区域**。
            //
            // 原来 AutoCrop 检测完会 Bitmap.createBitmap(bm, ...) 复制一张裁过的，
            // 再 recycle 原图。9MP 页面（34MB）在裁边瞬间变成 68MB 峰值 ——
            // 有内存压力的机器上正是 OOM 的触发点，而且复制在渲染线程同步做。
            //
            // 排版那边 effectiveRatio() 早就在按裁过的比例算页高，所以位置不变。
            AutoCrop.Rect crop = autoCrop ? cropCache.get(index) : null;
            if (crop != null && crop.width() > 0 && crop.height() > 0
                    && crop.right <= bm.getWidth() && crop.bottom <= bm.getHeight()) {
                float cw = crop.width(), ch = crop.height();
                float cs = Math.min(w / cw, h / ch);
                float cdw = cw * cs, cdh = ch * cs;
                float cdx = left + (w - cdw) / 2f, cdy = top + (h - cdh) / 2f;
                srcRect.set(crop.left, crop.top, crop.right, crop.bottom);
                if (Math.abs(cs - 1f) < 0.001f && bmpPaint.getColorFilter() == null) {
                    float rdx = Math.round(cdx), rdy = Math.round(cdy);
                    dstRect.set(rdx, rdy, rdx + cdw, rdy + cdh);
                    canvas.drawBitmap(bm, srcRect, dstRect, null);
                    return;
                }
                dstRect.set(cdx, cdy, cdx + cdw, cdy + cdh);
                canvas.drawBitmap(bm, srcRect, dstRect, bmpPaint);
                return;
            }
            float s = Math.min(w / bm.getWidth(), h / bm.getHeight());
            float dw = bm.getWidth() * s, dh = bm.getHeight() * s;
            float dx = left + (w - dw) / 2f, dy = top + (h - dh) / 2f;

            // ⚠️ 1:1 且整数对齐时走「原样拷贝」快车道（1.14.4）。
            //
            // 位图是按当前视图宽度渲的（见 renderPageBitmap：bw = vw * scale），
            // 所以 scale == 1 时 s 恰好是 1.0，源和目标一样大 —— 本来只是一次
            // 内存拷贝。可 1.14.2 把滚动改成绝对时间轴之后 scrollY 变成
            // **带小数的**，于是 dy 也带小数，Skia 判定「需要重采样」，
            // 每一帧都拿双线性滤波器把整页 1116×N 过一遍。
            //
            // 真机 framestats 实证：慢帧（占 38.7%）的
            // IssueDrawCommandsStart→SwapBuffers 中位 13.57ms，快帧只有
            // 0.58ms（23 倍），而 onDraw 只有 0.31ms —— 卡的是 GPU 段，
            // 不是我们的 Java 绘制逻辑。
            //
            // 取整之后 1:1 的页可以完全不过采样器；位置量化到整像素在这个
            // 速度下（最快档 ~585px/s，即每帧 7~10px）肉眼看不出来。
            // 放大（s != 1）或开了夜间反色（色阵 filter）时不走这条路，
            // 那两种情况下重采样本来就是必须的。
            if (Math.abs(s - 1f) < 0.001f && bmpPaint.getColorFilter() == null) {
                float rdx = Math.round(dx), rdy = Math.round(dy);
                dstRect.set(rdx, rdy, rdx + bm.getWidth(), rdy + bm.getHeight());
                canvas.drawBitmap(bm, null, dstRect, null);
                return;
            }

            srcRect.set(0, 0, bm.getWidth(), bm.getHeight());
            dstRect.set(dx, dy, dx + dw, dy + dh);
            canvas.drawBitmap(bm, srcRect, dstRect, bmpPaint);
        } else {
            // ⚠️ 1.14.12（E4）：**区分「还没渲好」与「已确认渲不出来」**。
            //
            // 原来两者画得一模一样（同一个底色 + 同一个页号），用户分不清
            // 「等一下就好」和「这页永远好不了」。黑名单（failedPages）
            // 只在缩放变化 / 换文档时才放行重试，所以后者是真的要等到用户
            // 主动缩放才会变 —— 不给人任何提示是不对的。
            boolean failed;
            synchronized (taskLock) {
                failed = failedPages.contains(index);
            }
            phRect.set(left, top, left + w, top + h);
            // 失败页用更暗的底（比正常占位深一档），并保留页号
            phPaint2.set(failed ? phPaintFailed : phPaint);
            canvas.drawRect(phRect, phPaint2);
            hudPaint.setTextSize(Math.max(20f, w * 0.045f));
            hudPaint.setColor(failed ? COLOR_FAILED_TEXT : COLOR_PLACEHOLDER_TEXT);
            String s = failed ? (index + 1) + " ⚠" : String.valueOf(index + 1);
            float tw = hudPaint.measureText(s);
            canvas.drawText(s, left + (w - tw) / 2f, top + h / 2f, hudPaint);
            hudPaint.setColor(COLOR_HUD_BG);
            // ⚠️ 这里不再调 enqueueRender（1.10.0 去掉）。
            //
            // 调用方 drawVertical()/drawHorizontal() 已经在画之前**统一请求过**
            // 可见页/当前页了，这里再请求一次就是同一页每帧被排两遍 ——
            // enqueueRender 是幂等的（第二次走 remove+add），不会出错，
            // 但纯属白做一次 O(log n) 的队列操作。留着它只会在
            // 「以后有人改了调用方的请求逻辑」时形成第二个隐性入口。
        }
    }


    // measureText 缓存：页码字符串不变就别每帧量一遍
    private String hudText;
    private float hudTextSize = -1f;
    private float hudTextWidth;

    /**
     * 右下角的页码胶囊 + 自动阅读绿点。
     *
     * <p>两个尺寸分开算，别再搅在一起：
     * <ul>
     *   <li>{@code pad} 决定**胶囊本身多大**（字号、内边距、圆角半径都跟它走）</li>
     *   <li>{@code margin} 决定**胶囊离屏幕边缘多远**，固定值</li>
     * </ul>
     * 以前两件事共用一个 pad，所以 pad 一缩小，胶囊不但变小、还往里贴边 ——
     * 1.14.6 收到 10dp 时右边距只剩 18px（1.6% 屏宽），看着像要掉出去。
     * 拆开之后想要多大胶囊只调 pad，想挪位置只调 margin，互不牵连。
     *
     * <p>1.14.6 尺寸：pad 14dp → 10dp（高 29.4dp → 21dp，字号 14.7dp → 10.5dp），
     * margin 固定 16dp。原来那版在 1116px 宽的屏上占 3.5% 屏高，读正文时太抢眼；
     * 页码只是"偶尔确认一下"的信息，不该跟内容争视觉重心。
     */
    private int hudLastPage = -1;
    private int hudLastTotal = -1;

    private void drawHud(Canvas canvas) {
        final float density = getResources().getDisplayMetrics().density;
        final float pad = 10f * density;     // 胶囊内部的呼吸，决定整体大小
        final float margin = 16f * density;  // 离屏幕右/下边缘的固定距离
        final float textSize = pad * 1.05f;
        hudPaint.setTextSize(textSize);
        if (current != hudLastPage || pageCount != hudLastTotal || textSize != hudTextSize || hudText == null) {
            hudLastPage = current;
            hudLastTotal = pageCount;
            hudText = (current + 1) + " / " + pageCount;
            hudTextSize = textSize;
            hudTextWidth = hudPaint.measureText(hudText);
        }
        String s = hudText;
        float tw = hudTextWidth;
        float h = pad * 2.1f;
        float w = tw + pad * 1.6f;
        float x = getWidth() - w - margin;
        float y = getHeight() - h - margin;
        hudPaint.setColor(COLOR_HUD_BG);
        hudRect.set(x, y, x + w, y + h);
        canvas.drawRoundRect(hudRect, h / 2f, h / 2f, hudPaint);
        hudPaint.setColor(Color.WHITE);
        canvas.drawText(s, x + pad * 0.8f, y + h * 0.72f, hudPaint);

        // 自动阅读中：在页码胶囊左边点一个小圆点（1.14.0）。
        //
        // 不用文字「自动阅读中」的原因：底栏按钮已经写着状态，
        // HUD 每帧都在画，多一行字就得每帧多 measureText 一次；
        // 而且这一行只在"画面自己在动"时才有意义 —— 一个点足够表达
        // "它在走"，用户扫一眼就懂，不需要读字。
        if (autoReading) {
            float r = pad * 0.42f;
            float cx = x - pad * 1.1f;
            float cy = y + h / 2f;
            hudPaint.setColor(0xFF6FD08C);   // 跟 toast 的绿色系保持一路
            canvas.drawCircle(cx, cy, r, hudPaint);
        }
    }

    // ==================== 触摸 ====================

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaleDetector.onTouchEvent(e);
        gestureDetector.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // ⚠️ 用户手指一落下就**停**自动阅读（1.14.0；1.24.16 把措辞
                // 从"暂停"改准，因为确实没有暂停态可恢复）。
                //
                // 在这里停而不是等 UP：想翻回去看一眼、想放大某块图，
                // 都是临时动作，但停本身必须是确定的——半路停不下来
                // 比停下来再手动开更让人恼火。用 DOWN 而不是 MOVE/UP：
                // MOVE 要过 10px 才识别，那时画面已经自己滚了一段，
                // 用户会觉得"没听我的"。
                //
                // 宿主的定时停止不归这里管：{@link PdfActivity#onCenterTap}
                // 会再判一次并把 autoSleepStop 撤掉（PdfView 看不见 Activity 的
                // Handler），那边才是"停得彻底"的收口。
                if (autoReading) stopAutoRead(false);
                downY = e.getY();
                moved = false;
                continueFromVerticalSwipe = vertical && isPositionReady();
                armReachEndForNewGesture();
                getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                continueFromVerticalSwipe = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(e.getY() - downY) > 10) moved = true;
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                // ⚠️ **被系统取消的手势不算用户意图**（1.9.1 修）。
                // 原来 UP 和 CANCEL 共用一条分支，于是「正在横向拖一半被来电/别的
                // 控件抢走焦点」时，settleHorizontal() 会真的按 22% 阈值翻页。
                // 系统取消的正确语义是：撤销这次手势，画面弹回原页。
                if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    continueFromVerticalSwipe = false;
                    pageScrollX = 0f;
                    invalidate();
                    getParent().requestDisallowInterceptTouchEvent(false);
                    break;
                }
                // ⚠️ ACTION_UP 的 current 刷新已移到 onDraw（每帧同步），
                // 这里不再需要 updateCurrentByScroll()——留着反而会在抬手瞬间
                // 用过期排版算一次，与 onDraw 打架。
                // ⚠️ 横向模式：松手后必须把页面「吸附」回整页。
                //
                // pageScrollX 是横向拖动的偏移量，drawHorizontal 里
                // 所有页面都按它平移。老代码松手后**没人清零**，
                // 于是慢速拖动（不足以触发 onFling 的 700 速度阈值）结束时，
                // 画面就停在两页中间——左右各露一半，看着像卡住了。
                if (!vertical) {
                    settleHorizontal();
                } else {
                    int swipeThreshold = 2 * ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    continueFromVerticalSwipe &= downY - e.getY() > swipeThreshold;
                    if (continueFromVerticalSwipe && isAtVerticalEnd()) {
                        continueFromVerticalSwipe = false;
                        notifyReachEnd();
                    }
                }
                getParent().requestDisallowInterceptTouchEvent(false);
                break;
        }
        return true;
    }

    /**
     * 按当前滚动位置刷新 {@link #current}。
     *
     * <p>⚠️⚠️ **这里用的是「视口顶部」而不是「屏幕中心」**（1.9.1 改）。
     *
     * <p>原来按屏幕中心算。但 {@link #getPosition()}（底栏页码、阅读进度、书签
     * 位置全用它）算的是**视口顶部**那一页。两套基准并存，直接后果是
     * 「底栏显示 18 / 20，右下角角标还写着 1 / 20」——同一个界面上两个页码
     * 打架，用户根本不知道该信哪个。
     *
     * <p>现在统一成视口顶部：与 {@code getPosition()} 逐字相同的二分，
     * 保证两处永远同步。顺带解决了「跨页边界时角标来回跳」——
     * 屏幕中心在页缝附近会因一像素抖动而反复跳页，顶部则稳定得多。
     *
     * <p>⚠️ 性能：改成**二分**（原来是从头线扫，1904 页的文档每帧扫 1904 次）。
     * 这个方法现在由 onDraw 每帧调用，必须 O(log n)。
     */
    private void updateCurrentByScroll() {
        if (pageTops == null || pageCount == 0) return;
        float coords = scrollY / Math.max(scale, 0.01f);
        int best = pageIndexAt(coords);
        if (best != current) {
            current = best;
            // 离开末页/首页就把「到头」去重标记复位（1.9.7），
            // 否则读到末页、翻回去、再读到末页就不再通知了。
            if (current < pageCount - 1) endNotified = false;
            if (current > 0) startNotified = false;
            // 🔴 页码变了必须重排待渲队列（1.10.0 修「滑快了加载不过来」）。
            //
            // 原来只在入队那一瞬间算一次 dist = |index - current|，之后无论
            // 滑到哪里都不再更新。于是快速下翻时，队列里塞满的是「当初离得近、
            // 现在早滑过去了」的页 —— 它们的旧 dist 很小，在 PriorityQueue 里
            // 一直排在最前面，渲染线程按顺序一个个做完，才轮到用户正看着的那页。
            // 这就是「划快了要等一下才出来」的直接原因。
            reprioritizeJobs();
            if (listener != null) listener.onPageChanged(current, pageCount);
        }
    }

    /**
     * 按**当前页码**重算所有待渲任务的距离，让「用户正在看的那页」排到队首。
     *
     * <p>同时丢掉已经滑得太远的任务（距离超过当前丢弃半径）——
     * 那些页用户短时间内不会再回来看，渲了也是白发一两百毫秒。
     * 真回头看时会由 onDraw 的预取重新入队，不会漏。
     *
     * <p>⚠️ PriorityQueue 不会因为元素字段变化自动重排，必须 clear + 重新 add。
     * 队列长度通常个位数（预取上下各 2 页），代价可忽略。
     *
     * <p>⚠️ 正确性依赖「本方法与 {@code renderLoop} 的 {@code poll()} 用同一把
     * {@code taskLock}」：改 dist 的整个过程在锁内，消费端拿不到锁，
     * 所以不会出现「边改排序键边被取走」的脏读。别把这里改成锁外执行。
     */
    private void reprioritizeJobs() {
        final int radius = dropRadius();
        synchronized (taskLock) {
            // 1.14.11 / L3：距离重算与超距丢弃都在 RenderQueue 里，
            // 与 PC 侧测试共用同一份实现（原来照抄两份，改坏不会红）。
            pageJobs.reprioritize(current, radius);
            taskLock.notifyAll();
        }
    }

    /**
     * 当前允许保留的待渲半径（页）。
     *
     * <p>🔴 不能用固定值（1.10.1 修）。原先是写死的 {@code DROP_DIST = 6}，
     * 但**可见跨度是动态的**：
     *
     * <pre>
     * 纵向 1116×2480，横向比例页（ratio≈0.5）、缩到最小 0.5 倍时：
     *   页高 ≈ 1116 × 0.5 × 0.5 = 279px   → 一屏可见 ≈ 8.9 页
     *   于是 last = first + 8，预取最远到 last+2 = current+10
     *   而 DROP_DIST = 6 → 最外侧那几页的预取任务**每次页码变化都被丢掉**，
     *   又被 drawVertical 重新入队 → 预取等于白做，还每帧多做一次队列重排。
     * </pre>
     *
     * <p>所以半径要跟着「可见跨度 + 预取 2 页」走，并保留一个下限 6
     * （正常 1 倍缩放下可见 1~2 页，取 6 足够宽松）。
     */
    private int dropRadius() {
        int span = 0;
        if (pageTops != null && pageCount > 0 && getHeight() > 0) {
            float sc = Math.max(scale, 0.01f);
            float minY = scrollY / sc;
            float maxY = (scrollY + getHeight()) / sc;
            int first = firstVisible(minY);
            int last = first;
            while (last < pageCount && pageTops[last] <= maxY) last++;
            last = Math.min(last, pageCount - 1);
            span = Math.max(0, last - current);
        }
        // span + 预取页数，再给 1 页余量防边界抖动；下限 DROP_DIST。
        // 1.14.12 / F7：预取页数跟着质量档位走（省内存 -1 / 标准 0 / 高清 +2），
        // 默认档的 extra 是 0，所以数值与改动前完全相同。
        int prefetch = Math.max(0, PREFETCH_PAGES + qualityPrefetchExtra());
        return Math.max(DROP_DIST, span + prefetch + 1);
    }

    /** 预取页数（纵向「上下各 2」、横向「前后各 2」） */
    private static final int PREFETCH_PAGES = 2;

    /**
     * 待渲半径的**下限**（页）。
     *
     * <p>正常 1 倍缩放下可见 1~2 页，加上预取 2 页共 4 页，取 6 已经足够宽松。
     * 真正生效的是 {@link #dropRadius()} 算出的动态值（缩小阅读时会更大）。
     */
    private static final int DROP_DIST = 6;

    /**
     * 内容坐标 {@code y} 落在哪一页（二分，返回「最后一段 top <= y」的页号）。
     *
     * <p>{@link #getPosition()} 与 {@link #updateCurrentByScroll()} 共用，
     * 保证两处页码基准绝对一致——不再各写一份遍历逻辑。
     */
    private int pageIndexAt(float y) {
        int lo = 0, hi = pageCount - 1, p = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (mid < pageTops.length && pageTops[mid] <= y) { p = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return p;
    }

    /**
     * 横向模式松手后把页面吸附回整页。
     *
     * <p>为什么要这个：`pageScrollX` 是横向拖动的偏移量，`drawHorizontal` 里
     * 所有页面都按它平移。老代码松手后**没有任何人清零**——只有
     * `onFling` 里速度超过 700 时才会经 `goPage` 顺带清零。
     * 所以「慢慢拖一段再松手」（速度不够触发 fling）就会停在两页中间，
     * 左右各露一半，看着像卡死了。
     *
     * <p>判定与翻页方向都跟 {@link #onFling} 保持一致（都是「往左拉 = 下一页」）：
     * 注意 {@code onFling} 拿到的是**速度** `vx`（左滑为负），而这里是**位移**
     * {@code pageScrollX}——它由 `onScroll` 累加（`-= dx`，dx 是手指位移的反向），
     * 所以**往左拖时它是负的**。两者符号相反，
     * 照抄 {@code vx < 0} 会把方向判反（实测踩到）。
     *
     * <p>⚠️ 1.8.7 修了 onScroll 的跟手方向（原 LTR 分支是反的），
     * 这里 `leftDrag` 的判据必须跟着翻：原来写 {@code off > 0}，
     * 现在要写 {@code off < 0}。**两处是同一个符号约定，改一处必改另一处**，
     * 只改 onScroll 会让「左滑」变成翻到上一页。
     *
     * <p>没拉过阈值（或已在首/末页）就直接归零弹回——用即时归零而不是动画，
     * 是为了避免和纵向 fling 共用同一个 {@link #scroller} 打架。
     */
    void settleHorizontal() {
        final int vw = Math.max(getWidth(), 1);
        final float step = vw * 1.04f;          // 相邻页间距，与 drawHorizontal 里一致
        // 放大状态下滑动是「平移」而不是「翻页」：不吸附、不翻页，只夹一下范围
        if (zoomedPanning()) {
            pageScrollX = 0f;
            clampPanX();
            invalidate();
            return;
        }
        final float off = pageScrollX;
        if (Math.abs(off) < 1f) { pageScrollX = 0f; return; }
        final float threshold = step * 0.22f;   // 拉过 22% 才翻页

        // 往左拖 → off < 0 → LTR 下是「下一页」；RTL 方向相反
        final boolean leftDrag = off < 0;
        final boolean towardNext = rtlPage ? !leftDrag : leftDrag;
        if (Debug.ON) Debug.log("settleHorizontal: off=" + off + " threshold=" + threshold
                + " leftDrag=" + leftDrag + " towardNext=" + towardNext + " cur=" + current);
        if (Math.abs(off) > threshold && towardNext) {
            int next = current + 1;
            if (next >= 0 && next < pageCount) {
                goPage(next);                   // goPage 里会把 pageScrollX 归零
                return;
            }
            // 已经是末页还想往后翻 = 用户想继续读（1.9.7）
            notifyReachEnd();
        }
        if (Math.abs(off) > threshold && !towardNext) {
            int prev = current - 1;
            if (prev >= 0 && prev < pageCount) {
                goPage(prev);
                return;
            }
            // 已经是首页还想往前翻
            notifyReachStart();
        }
        // 没到阈值，或已经到头了：直接弹回
        pageScrollX = 0f;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        close();
    }
}
