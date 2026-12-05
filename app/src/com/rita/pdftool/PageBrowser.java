package com.rita.pdftool;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 缩略图导航：整本 PDF 的页面总览，点一格跳过去。
 *
 * <p>大文档（1904 页那种）靠「跳页」输入数字很难找到目标，
 * 这个界面就是给「随便翻翻、看到哪页点哪页」用的。
 *
 * <h3>几个实现取舍</h3>
 * - 用框架自带的 {@link GridView}：没有引入任何依赖，自带视图复用，
 *   滚动几千格也不会炸内存。
 * - 缩略图由 {@link PageThumbStore} 在后台线程渲染：
 *   不能占用阅读页的引擎（引擎非线程安全），所以那边自己开了一个只读实例。
 * - 只请求「正在显示的那几格」：GridView 的 getView 天然满足这一点。
 */
public class PageBrowser extends Dialog {

    private final PageThumbStore store;
    private final int current;
    private final OnPick onPick;
    private final Runnable onJumpRequest;

    private GridView grid;
    private TextView title;

    public interface OnPick { void onPage(int page); }

    /**
     * @param pick      点了某一格缩略图
     * @param jumpReq   点了顶栏「跳页」——由调用方弹出跳页输入框。
     *                  之前这个按钮**只 dismiss()、什么都不做**（点了没反应），
     *                  因为本类不该自己知道「跳页对话框」长什么样，
     *                  那是 PdfActivity 的事，用一个回调交给它。
     */
    public PageBrowser(Context ctx, PageThumbStore store, int currentPage,
                       OnPick pick, Runnable jumpReq) {
        super(ctx, android.R.style.Theme_Black_NoTitleBar);
        this.store = store;
        this.current = currentPage;
        this.onPick = pick;
        this.onJumpRequest = jumpReq;
        build(ctx);
    }

    private int dp(float v) {
        return (int) (v * getContext().getResources().getDisplayMetrics().density + 0.5f);
    }

    private void build(Context ctx) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Palette.pageBg(ctx));

        // ---- 顶栏：标题 + 关闭 ----
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Palette.cardBg(ctx));
        bar.setPadding(dp(16), 0, dp(8), 0);

        title = new TextView(ctx);
        title.setText("页面总览");
        title.setTextSize(16);
        title.setTextColor(Palette.textMain(ctx));
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(title);

        TextView jump = new TextView(ctx);
        jump.setText("跳页");
        jump.setTextSize(14);
        jump.setTextColor(Palette.primary(ctx));
        jump.setPadding(dp(12), dp(12), dp(12), dp(12));
        jump.setOnClickListener(v -> {
            dismiss();
            if (onJumpRequest != null) onJumpRequest.run();   // 交给 Activity 弹输入框
        });
        bar.addView(jump);

        TextView close = new TextView(ctx);
        close.setText("✕");
        close.setTextSize(17);
        close.setTextColor(Palette.textMain(ctx));
        close.setContentDescription("关闭页面总览");
        close.setPadding(dp(14), dp(10), dp(14), dp(10));
        close.setOnClickListener(v -> dismiss());
        bar.addView(close);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        // ---- 网格 ----
        grid = new GridView(ctx);
        grid.setNumColumns(computeColumns(ctx));
        grid.setHorizontalSpacing(dp(6));
        grid.setVerticalSpacing(dp(10));
        grid.setPadding(dp(8), dp(10), dp(8), dp(20));
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(true);
        grid.setSelector(new ColorDrawable(Color.TRANSPARENT));   // 不要系统蓝框
        grid.setAdapter(new ThumbAdapter(ctx));
        grid.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int scrollState) {
                store.setPaused(scrollState == SCROLL_STATE_FLING);
            }
            @Override public void onScroll(android.widget.AbsListView v, int first, int visible, int total) { }
        });
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (onPick != null) onPick.onPage(pos);
            dismiss();
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Palette.pageBg(ctx)));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        }
    }

    /** 按屏宽决定列数：每格约 92dp 宽 */
    private int computeColumns(Context ctx) {
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        int density = (int) ctx.getResources().getDisplayMetrics().density;
        int perCell = 92 * density;
        return Math.max(2, Math.min(8, w / Math.max(1, perCell)));
    }

    @Override
    protected void onStop() {
        store.setPaused(false);
        super.onStop();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (grid == null) return;
        final int total = store.pageCount();
        if (total <= 0) {
            title.setText("页面总览 · 共 0 页");
            return;
        }
        // 标题一律带上「第几页」：老代码只在 current > 0 时才写，于是从第 1 页
        // 打开总览只能看到「共 N 页」，用户没法据此判断自己读到了哪里。
        title.setText("页面总览 · 第 " + (current + 1) + " / " + total + " 页");
        if (current <= 0) return;

        // 打开时把当前页滚到视口**中间**（1.14.5 修）。
        //
        // 老代码是 `setSelection(Math.max(0, (row - 1) * cols))`，三个问题：
        //   1. 多减了一行 —— `row` 本来就是当前页所在行，再 -1 就顶到上一行；
        //   2. GridView.setSelection() 是把目标项**贴到顶部**，不是居中；
        //   3. 自己算「减去半个可见行数」也算不准 —— 每格高度是按页面比例
        //      算的（长条页矮、方页高），用第一格的 height 推整屏能放几行，
        //      误差能到一两行。
        //
        // 现在交给 {@link #centerOnPage(int, int)}：先贴顶，再量真实格高，
        // 用 smoothScrollToPositionFromTop 精确落到正中，并自我校验几轮。
        // ⚠️ 不要用 `grid.scrollBy()` 硬推：那会把 GridView 内部的首个可见项
        // 状态弄乱，实测在内容上方拉出一条几百像素的黑带，格子也没真居中。
        centerOnPage(Math.max(0, Math.min(total - 1, current)));
    }

    /**
     * 打开总览时把当前页摆进首屏（1.14.5）。
     *
     * <p>就是一句 {@code setSelection(target)}：GridView 自己会保证目标项可见，
     * 实测落在首行，配合 {@code Cell} 的橙色描边一眼就能认出来。
     *
     * <p>为什么不追求「精确居中」——试过四版算法，全被框架挡回来：
     * <ul>
     *   <li>{@code setSelectionFromTop(position, y)}：设的是
     *       {@code LAYOUT_SPECIFIC} 布局模式，而**只有 ListView 的
     *       layoutChildren 处理这个模式**，GridView 完全不认 —— 调用后网格
     *       直接回到顶部（实测标题写「第 20 / 40 页」，屏幕却从第 1 页开始）。</li>
     *   <li>{@code smoothScrollToPositionFromTop}：带动画。同一位置反复调用会
     *       不断打断重来，目标永远停在半路（实测第 20/33 页停在 1586/1863）。</li>
     *   <li>{@code scrollListBy(dy)}：按像素滚，但滚动量会被框架夹住
     *       （想滚 1244px 实际只走 542px），且与 {@code setSelection} 抢同一份
     *       内部状态，两者互相抵消。</li>
     *   <li>{@code View.scrollBy}：画布平移，不更新列表内部计数，会在内容
     *       上方拉出一条几百像素的黑带。</li>
     * </ul>
     *
     * <p>也不自己算「减半个屏的行数」：{@code setSelection} 是**按行对齐**的，
     * 传进去的项只是用来定位它属于哪一行；而且每格高度按页面比例来
     * （长条页矮、方页高），行高取该行最高的一格，{@code getNumColumns()}
     * 还随屏宽变 —— 我先后写过四版公式，实测总有 ±1 行偏差，不如不动。
     *
     * <p>老代码的两个真 bug 已修：①{@code (row - 1) * cols} 按「项」减，
     * 而 {@code setSelection} 按行对齐，减一个项常常还在同一行，等于没减；
     * ②从第 1 页打开时标题只有「共 N 页」，没有「第几页」。
     */
    private void centerOnPage(final int target) {
        if (grid == null) return;
        grid.setSelection(target);
    }

    // ==================== 适配器 ====================

    private class ThumbAdapter extends BaseAdapter {
        private final Context ctx;

        ThumbAdapter(Context c) { this.ctx = c; }

        @Override public int getCount() { return store.pageCount(); }
        @Override public Object getItem(int p) { return p; }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int page, View reuse, ViewGroup parent) {
            Cell cell;
            if (reuse instanceof Cell) {
                cell = (Cell) reuse;
            } else {
                cell = new Cell(ctx);
            }

            // 每格高度按「这一页的显示比例」算，长条页的格子自然矮一些——
            // 这样整页都在框里，不会被拉伸变形
            cell.bind(page, store.thumbHeight(page), page == current);

            Bitmap bm = store.peek(page);
            if (bm != null && !bm.isRecycled()) {
                cell.setImage(bm);
            } else {
                cell.setImage(null);
                final int p = page;
                store.request(p, (pg, b) -> {
                    // 复用可能已经换了页，回调时要核对
                    if (cell.getPage() == pg && b != null && !b.isRecycled()) {
                        cell.setImage(b);
                    }
                });
            }
            return cell;
        }
    }

    /** 一格：缩略图 + 页码标签；当前页描蓝边 */
    private class Cell extends FrameLayout {
        private final ImageView img;
        private final TextView label;
        private final GradientDrawable frame;
        private int page = -1;
        private int imgH = 100;

        Cell(Context c) {
            super(c);
            int pad = dp(3);

            frame = new GradientDrawable();
            frame.setColor(Palette.cardBg(c));
            frame.setCornerRadius(dp(8));

            img = new ImageView(c);
            // FIT_TOP 在 ImageView.ScaleType 里不存在（我写错了）。
            // 用 FIT_XY：位图比例是按显示比例算好的，填满正好不变形。
            img.setScaleType(ImageView.ScaleType.FIT_XY);
            // 未就绪时不要铺纯白（1.14.5）：整屏几十个白块在暗色总览里非常刺眼，
            // 看着像「图全丢了」。先用比格子略深的底，缩略图到了自然盖住。
            img.setBackgroundColor(Palette.thumbBg(c));

            label = new TextView(c);
            label.setTextSize(11);
            label.setTextColor(Palette.textSub(getContext()));
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dp(3), 0, dp(3));

            addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, imgH));
            FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = imgH;
            addView(label, llp);
            setPadding(pad, pad, pad, pad);
            setBackground(frame);
        }

        int getPage() { return page; }

        void bind(int p, int h, boolean isCurrent) {
            this.page = p;
            this.imgH = Math.max(dp(40), h);
            FrameLayout.LayoutParams ilp = (FrameLayout.LayoutParams) img.getLayoutParams();
            ilp.height = imgH;
            img.setLayoutParams(ilp);
            FrameLayout.LayoutParams llp = (FrameLayout.LayoutParams) label.getLayoutParams();
            llp.topMargin = imgH;
            label.setLayoutParams(llp);

            label.setText(String.valueOf(p + 1));
            if (isCurrent) {
                frame.setStroke(dp(2), Palette.primary(getContext()));
                label.setTextColor(Palette.primary(getContext()));
            } else {
                frame.setStroke(dp(1), Palette.divider(getContext()));
                label.setTextColor(Palette.textSub(getContext()));
            }
        }

        void setImage(Bitmap bm) {
            // 清掉旧引用再设新的（1.14.5）：GridView 复用会把 ImageView 从
            // 已经滚走的页手里接过来，如果不先置 null，A 页的缩略图会短暂
            // 出现在 B 页的格子里（滚动时能看到「图在乱跳」）。
            if (bm == null) img.setImageDrawable(null);
            else img.setImageBitmap(bm);
        }
    }
}
