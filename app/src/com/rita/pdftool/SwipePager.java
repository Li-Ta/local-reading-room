package com.rita.pdftool;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Scroller;

import java.util.function.IntConsumer;

/**
 * 极简横向翻页容器（自己实现，不依赖 AndroidX 的 ViewPager）。
 *
 * 行为：
 *   - 手指横向拖动时页面跟着手指走
 *   - 松手后按「拖动距离 / 滑动速度」吸附到相邻页
 *   - 点击标签用 {@link #setCurrentItem} 带滑动动画切页
 *   - 纵向拖动一律不拦，交给子控件（列表上下滚照常）
 *
 * 页面懒加载：只在真正需要时创建，拖动开始时顺手把相邻页建好，
 * 免得拖到一半看到空白。
 */
public class SwipePager extends ViewGroup {

    /** 页面工厂：需要第 index 页时回调 */
    public interface PageFactory {
        View createPage(int index);
    }

    /** 页码变化回调（点标签、滑动、吸附都会触发） */
    public interface OnPageChanged {
        void onPageChanged(int index);
    }

    private static final int MAX_PAGES = 8;

    /**
     * 松手时的吸附门槛：拖过页宽的这个比例就去下一页，否则弹回。
     *
     * <p>0.33 与下面 {@code onTouchEvent} 里内部拖动用的值必须一致——
     * 两条路径（手指落在内容区 / 落在外部标签上）的判定要完全一样，
     * 否则同一个手法在两个位置会有两种结果。
     */
    private static final float SNAP_RATIO = 0.33f;

    private final View[] pages = new View[MAX_PAGES];
    private PageFactory factory;
    private OnPageChanged listener;
    private boolean shelfPages;
    private IntConsumer prepareShelfPage;
    private RecentShelfChrome recentChrome;

    private int pageCount = 0;
    private int current = 0;

    private final Scroller scroller;
    private final int touchSlop;
    private final int minFlingVelocity;
    private final int maxFlingVelocity;

    private VelocityTracker tracker;
    private boolean dragging = false;
    private float downX, downY;      // 判定方向用的起点
    private float grabX;             // 接手那一刻的手指位置
    private int grabScroll;          // 接手那一刻的滚动量

    /**
     * XML 布局专用构造器。
     *
     * <p>⚠️ 必须有：`activity_main.xml` 里这个容器是写成自定义标签
     * {@code <com.rita.pdftool.SwipePager/>} 的，LayoutInflater 用反射找的
     * 就是 {@code (Context, AttributeSet)}。缺它 → 启动直接
     * {@code InflateException: NoSuchMethodException: SwipePager.<init>[Context, AttributeSet]}。
     *
     * <p>⚠️⚠️ <b>必须把 attrs 传给 super，不能写成 {@code this(c)}。</b>
     * {@code android:id} 是 {@code View(Context, AttributeSet)} 在构造时读进去的，
     * 中途丢掉 attrs 的话 id 不会报错、不会抛异常，只是静默地留成
     * {@code NO_ID(-1)} —— 表现为 {@code findViewById(R.id.content)} 返回 null、
     * 页面一页都不建、界面只剩底栏。
     */
    public SwipePager(Context c, AttributeSet attrs) {
        this(c, attrs, 0);
    }

    public SwipePager(Context c) {
        this(c, null, 0);
    }

    public SwipePager(Context c, AttributeSet attrs, int defStyleAttr) {
        super(c, attrs, defStyleAttr);
        // 吸附动画的曲线走 iOS 那一套（1.11.1）：默认 Scroller 用 viscosity 减速，
        // 尾巴是一条均匀的长斜坡，松手后页面「匀速飘过去」。
        // 换成 cubic-bezier(0.32,0.72,0,1)：前段快速归位、末段轻轻贴住，
        // 手指松开那一刻的惯性感更像 iOS 的翻页。
        scroller = new Scroller(c, Glass.appear());
        ViewConfiguration vc = ViewConfiguration.get(c);
        touchSlop = vc.getScaledTouchSlop();
        // 门槛比系统默认高一点，避免手指轻微划一下就被判成翻页
        minFlingVelocity = vc.getScaledMinimumFlingVelocity() * 2;
        maxFlingVelocity = vc.getScaledMaximumFlingVelocity();
    }

    // ==================== 页面管理 ====================

    /**
     * @param f       页面工厂
     * @param count   页数
     * @param initial 初始页
     */
    public void setAdapter(PageFactory f, int count, int initial) {
        factory = f;
        pageCount = Math.max(0, Math.min(MAX_PAGES, count));
        current = clampPage(initial);
        ensurePage(current);
        requestLayout();
    }

    public void setOnPageChanged(OnPageChanged l) {
        listener = l;
    }

    /** 书架使用五个独立内容页。端点仍拦住横拖，避免误打开列表条目。 */
    void setShelfPages(IntConsumer preparePage) {
        setShelfPages(preparePage, "在读", "读完");
    }

    void setShelfPages(IntConsumer preparePage, String inProgress, String finished) {
        shelfPages = true;
        prepareShelfPage = preparePage;
        recentChrome = new RecentShelfChrome(getContext(), filter -> setCurrentItem(filter, true), inProgress, finished);
        addView(recentChrome, new LayoutParams(LayoutParams.MATCH_PARENT, RecentShelfChrome.heightPx(getContext())));
        post(this::warmShelfNeighbors);
    }

    void refreshShelfChrome() {
        if (recentChrome == null) return;
        // 1.24.19：收藏页不是「最近」的一页，别拿最近页去绑它 ——
        // 原来这里 Math.min(current, RECENT_ALL) 会把收藏页折回第 2 页，
        // 于是停在收藏页时共用筛选条显示的是「最近·全部」的那份计数。
        if (!ShelfSwipeOrder.isRecent(current)) {
            updateShelfChromePosition();
            return;
        }
        View page = pages[current];
        if (page instanceof RecentShelfChrome.Source) recentChrome.bind((RecentShelfChrome.Source) page, current);
        updateShelfChromePosition();
    }

    private void updateShelfChromePosition() {
        if (recentChrome == null || getWidth() == 0) return;
        int width = getWidth();
        float position = getScrollX() / (float) width;
        // 共用筛选条只在「最近」的三页上有效，滑到收藏页就该整条收走。
        // https://developer.android.com/reference/android/view/View#setTranslationX(float)
        recentChrome.setTranslationX(Math.min(getScrollX(), ShelfSwipeOrder.RECENT_ALL * width));
        recentChrome.setPosition(position);
        int visibility = position < ShelfSwipeOrder.FAVORITES ? View.VISIBLE : View.INVISIBLE;
        if (recentChrome.getVisibility() != visibility) recentChrome.setVisibility(visibility);
    }

    @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        updateShelfChromePosition();
    }

    private void warmShelfNeighbors() {
        if (!isAttachedToWindow()) return;
        ensurePage(current - 1);
        ensurePage(current + 1);
    }

    private void prepareShelfTarget(int index) {
        ensurePage(index);
        if (prepareShelfPage != null && index >= 0 && index < pageCount) prepareShelfPage.accept(index);
    }

    // ==================== 触摸 + 吸附 ====================
    //
    // 1.12.2：原先给「按住底栏 / 顶部标签拖动」用的外部驱动接口
    // （beginDrag / dragBy / endDrag / cancelDrag / setExternalWidth）已随
    // SwipeGlassBar、TabSwipeDrag 一并删除 —— 那些是长按后横拖另一处的控件。
    //
    // ⚠️ 但「手指直接在本容器上横滑」必须留着（1.12.3 恢复）：
    //   · 首页 HomeView 内部就是这个容器，最近/全部 两页在它里面，
    //     横滑是切这三个标签的**唯一手势**；删掉等于首页划不动。
    //   · 主界面那个 content 也用它，横滑=首页↔更多。用户抱怨的是
    //     「按住底栏/标签拖」和「点一下像重载」，不是这个。

        public int getCurrentItem() {
        return current;
    }

    public int getPageCount() {
        return pageCount;
    }

    /**
     * 取第 index 页的视图（可能还没创建 → 返回 null）。
     *
     * <p>为什么需要它：宿主要问「当前显示的是哪一页」时，
     * 不能靠 {@code getChildAt(0)} —— 子视图按页号顺序排，
     * 先创建的未必是第 0 页（拖动时先建的是相邻页）。
     */
    public View getPageAt(int index) {
        if (index < 0 || index >= pageCount) return null;
        return pages[index];
    }

    /** 切到某一页；animate = 是否带滑动动画（点标签用 true） */
    public void setCurrentItem(int index, boolean animate) {
        index = clampPage(index);
        ensurePage(index);
        int w = getWidth();
        if (w <= 0) {                    // 还没布局，onLayout 里会定位到 current
            setCurrentIndex(index);
            return;
        }
        if (animate) {
            if (shelfPages) {
                // 点顶栏可直达。补齐动画经过的页面，不能从未创建的空白页中穿过去。
                int first = Math.min(current, index), last = Math.max(current, index);
                for (int i = first; i <= last; i++) if (i != current) prepareShelfTarget(i);
            }
            snapTo(index);
        } else {
            scroller.abortAnimation();
            scrollTo(index * w, 0);
            setCurrentIndex(index);
        }
    }

    private int clampPage(int i) {
        if (pageCount <= 0) return 0;
        return Math.max(0, Math.min(pageCount - 1, i));
    }

    private void setCurrentIndex(int index) {
        if (index == current) return;
        current = index;
        if (listener != null) listener.onPageChanged(current);
        if (shelfPages) {
            refreshShelfChrome();
            post(this::warmShelfNeighbors);
        }
    }

    /** 确保第 index 页已创建；创建后立刻测量+摆位，拖动时不必等下一帧 */
    private void ensurePage(int index) {
        if (index < 0 || index >= pageCount) return;
        if (pages[index] != null || factory == null) return;

        View v = factory.createPage(index);
        if (v == null) return;
        pages[index] = v;
        if (recentChrome == null) addView(v);
        else addView(v, indexOfChild(recentChrome));

        int w = getWidth(), h = pageHeight(getHeight());
        if (w > 0 && h > 0) {
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            v.layout(index * w, 0, (index + 1) * w, h);
        }
    }

    // The floating navigation bar can grow with font scale and system insets.
    private int pageHeight(int height) {
        return Math.max(0, height - getPaddingBottom());
    }

    // ==================== 布局 ====================

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = pageHeight(MeasureSpec.getSize(heightSpec));
        for (int i = 0; i < pageCount; i++) {
            View v = pages[i];
            if (v == null) continue;
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        }
        if (recentChrome != null) {
            recentChrome.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(RecentShelfChrome.heightPx(getContext()), MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(w, MeasureSpec.getSize(heightSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = getWidth(), h = pageHeight(getHeight());
        // 按页号摆位，不依赖 addView 的先后顺序
        for (int i = 0; i < pageCount; i++) {
            View v = pages[i];
            if (v == null) continue;
            v.layout(i * w, 0, (i + 1) * w, h);
        }
        // 正在拖动或动画中就不要纠正滚动位置，否则会把手指/动画顶回去
        if (!dragging && scroller.isFinished()) {
            scrollTo(current * w, 0);
        }
        if (recentChrome != null) {
            recentChrome.layout(0, 0, w, recentChrome.getMeasuredHeight());
            updateShelfChromePosition();
        }
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), scroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    // ==================== 触摸 ====================
    //
    // 手指直接在本容器上横滑：页面跟手、松手按位移/速度吸附。
    // 这是点标签之外的另一条切页途径（1.12.3 从 1.12.0 恢复），
    // 首页「最近 / 全部」靠它切换。
    //
    // ⚠️ 判定必须带纵向比：列表本身要能上下滚，只有横向意图明显
    // （|dx| 过 slop 且明显大于 |dy|）才接手，否则一律放过。
    //
    // ⚠️⚠️ 嵌套问题（1.12.3 踩过，别再犯）：首页 HomeView 内部又放了一个
    // SwipePager（最近/全部）。外层的 onInterceptTouchEvent 比内层先被问，
    // 它一接手，内层就再也拿不到事件 —— 表现为「首页划不动，直接翻到更多」。
    // 解法是 setTimeoutDragPassThrough：手指按在子 SwipePager 上时外层不抢，
    // 让最内层先吃，内层滑到头（第一页再往右 / 最后一页再往左）才由外层接。

    /**
     * 记录本次手势是否已决定「让给子 pager」。
     *
     * <p>1.12.3 修正：早期版本在这里只要按到子 pager 就整手跳过，
     * 结果**在更多页右滑、手指落在任何位置都切不动页**——
     * 因为更多页里也嵌着一个页数 > 1 的容器（见 {@link #isYieldableChild}），
     * 外层一直被劝退。现在改成「先让内层滑，内层到顶了外层才接着滑」，
     * 见 {@link #onInterceptTouchEvent} 的 MOVE 分支。
     */
    private boolean yieldedToChild = false;

    /** 手势起点落在哪个子 pager 上（没有则为 null） */
    private SwipePager nestedAtDown = null;

    /**
     * 彻底关闭本容器的**横滑翻页**（点击切页不受影响）。
     *
     * <p>主界面用它把手势从「首页 ↔ 更多」这条链路整个摘掉：
     * 用户要求更多页横滑什么都不发生，只能点底栏。
     * 首页内部那个子 SwipePager 是另一个实例，不受此开关影响。
     */
    public void setSwipeLocked(boolean locked) {
        this.swipeLocked = locked;
        if (locked) {
            dragging = false;
            nestedAtDown = null;
            recycleTracker();
        }
    }

    private void recycleTracker() {
        if (tracker != null) {
            tracker.recycle();
            tracker = null;
        }
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        dragging = false;
        nestedAtDown = null;
        recycleTracker();
    }

    private boolean swipeLocked = false;

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (pageCount <= 1) return false;

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getRawX();
                downY = ev.getRawY();
                dragging = false;
                nestedAtDown = findNestedPagerAt(ev.getX(), ev.getY());
                yieldedToChild = false;
                settleInterruptedAnimation();
                break;

            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getRawX() - downX;
                float dy = ev.getRawY() - downY;

                // ★ 锁死模式：本容器任何方向都不接横滑（1.12.5）。
                // 必须放在 touchSlop 判断**之前** —— 早期版本把解锁判断放在
                // 「位移已经够大」之后，手指一抖过了阈值就直接进 startDrag，
                // 于是「更多页右滑回首页」屡禁不止。这里是唯一入口，先拦死。
                if (swipeLocked) return false;

                if (Math.abs(dx) <= touchSlop || Math.abs(dx) <= Math.abs(dy) * 1.5f) break;

                // 手指往左 = 想看下一页，往右 = 想回上一页
                boolean forward = dx < 0;

                // ① 按下点在子 pager 上：先让它滑到自己的边界。
                //    子容器还在本方向上有余量就完全放手；到顶了才轮到外层。
                //
                //    ⚠️ 到顶之后**只**放行「退回外层上一页」；
                //    「更多页右滑回首页」由外层的 swipeLocked 切断（1.12.5）。
                if (nestedAtDown != null) {
                    if (nestedAtDown.canScrollFurther(forward)) {
                        yieldedToChild = true;
                        return false;
                    }
                    // 子容器已到边界：往左（下一个外层页）一律不接；
                    // 往右（上一个外层页）只在它自己不在第一页时放行
                    if (forward || nestedAtDown.getCurrentItem() > 0) {
                        yieldedToChild = true;
                        return false;
                    }
                }
                // ② 书架端点仍消费横滑，但不换页；否则 GridView 可能把横拖当成点书。
                // 其他分页容器仍按原来的边界让行规则。
                if (!shelfPages && !canScrollFurther(forward)) {
                    yieldedToChild = true;
                    return false;
                }

                yieldedToChild = false;
                startDrag(ev);
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                yieldedToChild = false;
                nestedAtDown = null;
                break;
        }
        return false;
    }

    /**
     * 本容器在指定方向上还能不能继续翻页。
     *
     * @param forward true = 往下一页（手指往左滑），false = 往上一页
     */
    public boolean canScrollFurther(boolean forward) {
        return forward ? current < pageCount - 1 : current > 0;
    }

    /**
     * 屏幕坐标 (x, y) 落点下压着的「可让行」子 pager，没有则返回 null。
     *
     * <p>坐标是相对本容器的。
     */
    private SwipePager findNestedPagerAt(float x, float y) {
        return hitNested(this, x, y);
    }

    private SwipePager hitNested(View parent, float x, float y) {
        if (parent instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) parent;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View ch = g.getChildAt(i);
                if (ch.getVisibility() != View.VISIBLE) continue;
                float cx = x - ch.getLeft() + g.getScrollX();
                float cy = y - ch.getTop() + g.getScrollY();
                if (cx < 0 || cy < 0 || cx >= ch.getWidth() || cy >= ch.getHeight()) continue;
                if (ch instanceof SwipePager && ch != this
                        && ((SwipePager) ch).isYieldableChild()) {
                    return (SwipePager) ch;
                }
                SwipePager deep = hitNested(ch, cx, cy);
                if (deep != null) return deep;
            }
        }
        return null;
    }

    /**
     * 这个子容器值不值得让行。
     *
     * <p>⚠️ 只认「真的横向可分页」的容器：页数 > 1 且适配器已装上。
     * 早期版本只判 {@code getPageCount() > 1}，但更多页里那些装饰性
     * 容器（按钮条、设置块）在被当成页容器时会连自己都判成可让行对象，
     * 造成外层永远被劝退、右滑回不了首页（1.12.3 修）。
     *
     * @return true 表示这是一个「手指压在它上面时，先把横滑交给它」的容器
     */
    boolean isYieldableChild() {
        return pageCount > 1 && factory != null;
    }

    private void startDrag(MotionEvent ev) {
        dragging = true;
        // 必须用 RawX：容器自己一滚动，ev.getX() 就会跟着变，基准会错乱
        grabX = ev.getRawX();
        grabScroll = getScrollX();
        // 相邻页提前建好，拖过去时不是空白
        prepareShelfTarget(current - 1);
        prepareShelfTarget(current + 1);

        if (tracker == null) tracker = VelocityTracker.obtain();
        tracker.clear();
        tracker.addMovement(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (pageCount <= 1) return false;
        // 锁死模式：连「本容器自己消费事件」都不做，
        // 让事件如实往上冒，不留下任何能拖出位移的缝隙（1.12.5）
        if (swipeLocked) return false;

        if (tracker == null) tracker = VelocityTracker.obtain();
        tracker.addMovement(ev);

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getRawX();
                downY = ev.getRawY();
                settleInterruptedAnimation();
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        startDrag(ev);
                    } else {
                        break;
                    }
                }
                int x = (int) (grabScroll + (grabX - ev.getRawX()));
                if (shelfPages) {
                    // 一次手势只走一站，拖远时也不会露出未准备的隔页。
                    x = Math.max(clampPage(current - 1) * getWidth(),
                            Math.min(clampPage(current + 1) * getWidth(), x));
                }
                scrollTo(clampScroll(x), 0);
                break;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragging) {
                    // ACTION_CANCEL 只回原页。判断手指的横向位移，而不是被端点夹紧的画布。
                    // https://developer.android.com/develop/ui/views/touch-and-input/gestures/viewgroup
                    float dx = ev.getRawX() - downX;
                    tracker.computeCurrentVelocity(1000, maxFlingVelocity);
                    float vx = tracker.getXVelocity();
                    boolean fling = Math.abs(vx) > minFlingVelocity && dx * vx > 0;
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP && getWidth() > 0
                            && Math.abs(dx) > touchSlop && (fling || Math.abs(dx) > SNAP_RATIO * getWidth())) {
                        snapTo(current + (dx < 0 ? 1 : -1));
                    } else snapTo(current);
                }
                dragging = false;
                if (tracker != null) {
                    tracker.recycle();
                    tracker = null;
                }
                break;
            }
        }
        return true;
    }

    private void settleInterruptedAnimation() {
        if (scroller.isFinished()) return;
        scroller.abortAnimation();
        if (shelfPages) scrollTo(current * getWidth(), 0);
    }

    private int clampScroll(int x) {
        int max = Math.max(0, (pageCount - 1) * getWidth());
        return Math.max(0, Math.min(max, x));
    }

    /** 平滑滚到某一页 */
    private void snapTo(int target) {
        target = clampPage(target);
        ensurePage(target);

        int w = getWidth();
        if (w <= 0) {
            setCurrentIndex(target);
            return;
        }
        int to = target * w;
        int from = getScrollX();
        if (to == from) {
            setCurrentIndex(target);
            return;
        }
        int dist = Math.abs(to - from);
        int duration = Math.max(150, Math.min(360, dist / 2));
        // https://developer.android.com/reference/android/widget/Scroller#startScroll(int,int,int,int,int)
        scroller.startScroll(from, 0, to - from, 0, duration);
        invalidate();
        setCurrentIndex(target);
    }
}
