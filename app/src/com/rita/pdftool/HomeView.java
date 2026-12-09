package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PDF 书架：最近、收藏、全部。
 *
 * 三个子页放在 {@link SwipePager} 里：点标签可切，左右滑动也可切。
 * 页面按需创建，滑过之后一直留着，来回切不会丢浏览位置、也不会重扫。
 */
public class HomeView extends LinearLayout {

    /** 顶栏标签数（1.24.19 起三个：最近 / 收藏 / 全部） */
    private static final int TAB_COUNT = 3;
    /** 页内模式：与 ShelfSwipeOrder 的页序对应，不是「标签号」 */
    static final int MODE_RECENT = 0;
    static final int MODE_FAV = 1;
    static final int MODE_ALL = 2;

    private final Context ctx;
    private final SwipePager pager;
    private final TextView[] subs = new TextView[TAB_COUNT];
    private final FileListView[] pageCache = new FileListView[ShelfSwipeOrder.PAGE_COUNT];
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FileListView listView;
    private boolean checkMovedAfterScan;

    /**
     * 全局扫描缓存（内存；避免每次切 tab 都重扫）。
     *
     * <p>⚠️ 这里存的一律是**只读快照**（{@code Collections.unmodifiableList}），
     * 来自 {@code Util.scanPdf} 或 {@code ScanCache.Snapshot#files}。
     * 原因：它是静态字段，会被 UI 线程、「更多」页、后台扫描线程同时读；
     * 以前拿的是可变 ArrayList，任何一处顺手 add/sort 都能让别的线程
     * 抛 ConcurrentModificationException 或读到半排序状态（1.12.6 修）。
     * 要改内容就整份替换 cache，别就地改。
     */
    private static List<File> cache = null;
    /** 缓存产生时间（用于判断要不要后台核对） */
    private static long cacheTime = 0;
    private static boolean scanning = false;
    private static boolean scanAgain;
    private boolean refreshPending;
    /** 本次进程是否已尝试读过磁盘缓存（只读一次） */
    private static boolean diskLoaded = false;

    public HomeView(Context c) {
        super(c);
        this.ctx = c;
        setOrientation(VERTICAL);

        LibraryToolbar.addShelfTabs(this, new String[]{"最近", "收藏", "书库"}, subs, this::select);

        pager = new SwipePager(c);
        int initial = ShelfSwipeOrder.pageForTab(0, Prefs.getRecentFilter());
        pager.setAdapter(this::createPage, ShelfSwipeOrder.PAGE_COUNT, initial);
        pager.setOnPageChanged(this::onPageChanged);
        pager.setShelfPages(this::preparePage);
        pager.refreshShelfChrome();
        addView(pager, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 1.12.2：顶部标签的「按住左右拖」已撤除（TabSwipeDrag 随之删除）。
        // 标签只响应点击，点一下由 selectTab() 把 pager 平移到目标页。


        onPageChanged(initial);
    }

        /** 页面工厂：第一次滑到/点到某一页时才创建 */
    private View createPage(int index) {
        FileListView v = new FileListView(ctx, index);
        pageCache[index] = v;
        return v;
    }

    /** 点标签：带滑动动画切页 */
    private void select(int tab) {
        pager.setCurrentItem(ShelfSwipeOrder.pageForTab(tab, Prefs.getRecentFilter()), true);
    }

    private void preparePage(int index) {
        FileListView v = pageCache[index];
        if (v != null && v.mode == MODE_RECENT) v.refreshRecent();
        // 收藏页切过去时也重画一次：可能在别的页面里刚被加了/取消了收藏
        if (v != null && v.mode == MODE_FAV) v.reloadFavorites();
    }

    /** 当前页变化（点标签、滑动、吸附都会走到这里） */
    private void onPageChanged(int idx) {
        // 先记下「离开的那一页」滚到哪儿了（1.13.1），再切。
        FileListView prev = listView;
        if (prev != null && prev != pageCache[idx]) {
            prev.exitSelecting();
            if (prev.browserRef != null) {
                prev.browserRef.finishSearchEditing();
                prev.browserRef.exitSelection();
            }
        }
        if (ShelfSwipeOrder.isRecent(idx)) Prefs.setRecentFilter(idx);
        FileListView v = pageCache[idx];
        if (v != null) {
            listView = v;
            // 首次加载统一交给 onAttachedToWindow（页面被 addView 时触发一次）；
            // 这里只负责「切回来」的情况：记录页刷新，「全部」保留浏览位置不重载
            if (v.mode == MODE_FAV) v.reloadFavorites();
            if (v.mode == MODE_ALL && refreshPending) rescanNow();
        }

        paintTabs(ShelfSwipeOrder.tab(idx));
    }

    void refreshWorkspaceShelf() {
        refreshRecent();
        checkMovedAfterScan = true;
        rescanNow();
    }

    private void paintTabs(int selected) {
        for (int i = 0; i < TAB_COUNT; i++) {
            boolean on = i == selected;
            Ui.pill(ctx, subs[i], on);
        }
    }

    /** 外部（更多页）可调用：清内存缓存。磁盘缓存请配合 ScanCache.clear 一起清 */
    public static void clearCache() {
        cache = null;
        cacheTime = 0;
        diskLoaded = true;      // 用户明确要求重扫，别再回头读旧缓存
        FileStatCache.clear();
    }

    /** 批量删除成功后立即更新 PDF 快照，不影响另外两个书架。 */
    static void updatePdfCache(Context ctx, List<File> files) {
        cache = java.util.Collections.unmodifiableList(new ArrayList<>(files));
        cacheTime = System.currentTimeMillis();
        ScanCache.saveAsync(ctx.getApplicationContext(), null, cache);
    }

    /** 重新进入 PDF 板块时核对当前「最近」页的文件是否还在。 */
    void refreshRecent() {
        if (listView != null && listView.mode == MODE_RECENT) listView.refreshRecent();
    }

    /** 从阅读器返回时刷新当前列表（最近记录、阅读进度都可能变了） */
    public void refresh() {
        if (listView == null) return;
        if (listView.mode == MODE_ALL) {
            // ⚠️ browserRef 为 null 时必须整页重载（1.9.1 修）。
            //
            // 「全部」页在没有权限时走 showPermission()，那时 browserRef 还是 null。
            // 用户去系统设置里把「所有文件访问」打开、返回 App，
            // MainActivity.onResume → 这里 → 只调 browserRef.refreshView()
            // 而 browserRef == null 直接跳过 → **界面继续停在
            // 「需要所有文件访问权限」那一屏**，用户以为权限没生效，
            // 必须切一次底部 tab 才会刷新（refreshView 也不负责这种情况）。
            if (listView.browserRef == null) {
                listView.load();
                return;
            }
            // 「全部」页：只重画当前层级，保住浏览位置；
            // 格子上的「读至 xx%」/「✓ 已读」需要跟着更新
            listView.browserRef.refreshView();
            listView.browserRef.restoreAfterReading();
            listView.refreshIndexedFiles();
        } else {
            listView.load();
        }
    }

    /**
     * 清掉扫描缓存并**立刻重扫一次**（1.14.18）。
     *
     * <p>给「排除目录 / 恢复排除」用。原来这两处只清缓存 + 弹一句
     * 「重新扫描后生效」，而真正重扫要等用户切走再回来、或者手动点
     * 「重新扫描」——中间这段，列表还是旧的：被排除的目录照样显示，
     * 用户自然以为没生效（1.14.17 验收时就是这么被骗的）。
     *
     * <p>为什么能直接调 {@code listView.load()}：它在 cache 被清空后
     * 会走「真·首次」那条路，showLoading + startScan(false)，
     * 扫完自己替换列表——和冷启动是同一条路径，不另开一套。
     */
    public void rescanNow() {
        FileListView allPage = pageCache[ShelfSwipeOrder.LIBRARY];
        if (allPage == null) {
            refreshPending = true;
            cacheTime = 0;
            diskLoaded = true;
            ScanCache.clear(ctx, null);
            return;
        }
        refreshPending = false;
        if (!Util.hasAllFiles(ctx)) { allPage.showPermission(); return; }
        if (scanning) { scanAgain = true; return; }
        if (allPage.browserRef == null) allPage.showLoading();
        allPage.startScan(allPage.browserRef != null);
    }

    void finishSearchEditing() {
        FolderBrowser browser = currentBrowser();
        if (browser != null) browser.finishSearchEditing();
    }

    /** 当前「全部」页的文件夹浏览器（用于返回键拦截） */
    public FolderBrowser currentBrowser() {
        if (listView == null) return null;
        return listView.browserRef;
    }

    /** 返回键：先退出多选模式 */
    public boolean exitSelection() {
        return listView != null && listView.exitSelecting();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ============================================================
    //  文件列表视图
    // ============================================================
    class FileListView extends FrameLayout implements RecentShelfChrome.Source {
        private final int recentFilter;
        private String renderedRecent;
        private int renderedProgress = -1;
        private ShelfAnchor returnAnchor;

        /**
         * 0=最近 1=收藏 2=全部（1.24.19 起多了「收藏」这一档）。
         *
         * ⚠️ 千万别再按 0/1 判「是不是最近」——收藏页既不是最近也不是全部，
         * 它有自己的一套口径（按 {@link Prefs#isFav} 筛，排序/排布跟「最近」走，
         * 但**不带**在读/已读筛选条、也不参与最近记录）。
         */
        private final int mode;
        private final ListView list;
        private final MissingShelfGroup missingGroup;
        private View emptyView;
        private View loadingView;
        /** 加载态里的进度明细（「已找到 N 个 · 已看 M 个目录」） */
        private TextView progressText;
        private FolderBrowser browserRef;
        /** 是否已经加载过（避免重复加载、也用于切回时判断要不要刷新） */
        private boolean loadedOnce = false;

        // ---- 滚动位置记忆（1.13.1）----
        // 存「第一条可见项的 path」而不是下标：列表内容会变（删除、筛选切换），
        // 下标会错指向别的书。详见 saveScrollAnchor() 的注释。
        private String scrollAnchorPath = null;
        private int scrollAnchorPos = -1;
        private int scrollAnchorTop = 0;

        // ---- 多选状态 ----
        private boolean selecting = false;
        private final LinkedHashSet<String> selected = new LinkedHashSet<>();
        private List<Item> currentData = new ArrayList<>();
        private Adapter adapter;

        private LinearLayout headerBar;
        /** 「最近」页的在读 / 已读 筛选条（1.13.0；mode==0 才有） */
        private final int[] filterCounts = new int[3];
        /**
         * 完整数据；{@link #currentData} 是「最近」筛选后的视图。
         *
         * <p>⚠️ 两个必须分开存：{@code render()} 还会被「切网格 / 列表」再调一次
         * （传的是 currentData），拿筛选后的列表当数据源会越切越少。
         */
        private List<Item> allData = new ArrayList<>();
        private TextView headerLeft, headerRight, btnSelectAll, btnDelete;
        private ResumeCard resumeCard;
        /** 多选时的「⋯」批量菜单按钮（1.9.2） */
        private TextView btnMore;
        /** 网格 / 列表 切换按钮（1.9.0） */
        private TextView btnLayout;
        /** 九宫格视图。「最近」切到网格时用它，切回列表时移除 */
        private android.widget.GridView gridView;
        /** 网格适配器 */
        private GridAdapter gridAdapter;

        FileListView(Context c, int index) {
            super(c);
            this.mode = ShelfSwipeOrder.tab(index);
            this.recentFilter = index;

            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            col.setBackgroundColor(Palette.canvasBg(ctx));
            addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            if (mode == MODE_RECENT) {
                headerBar = buildHeader();
                col.setPadding(0, RecentShelfChrome.heightPx(ctx), 0, 0);
            } else if (mode == MODE_FAV) {
                // 收藏页没有共用筛选条，但也要一条「收藏 N 本 / 多选」的顶栏。
                // ⚠️ 必须自己 addView：mode==RECENT 那条的 headerBar 是由
                // SwipePager 的 RecentShelfChrome 借用后挂上去的（见
                // RecentShelfChrome.bind 的 header.addView(next)），收藏页没有那层，
                // 忘了 addView 就是「顶栏对象存在、界面上什么都没有」。
                headerBar = buildHeader();
                // 高度对齐「最近」页那条共用顶栏的可视高度（HEADER_DP = 48，
                // 里面 44dp 内容 + 4dp 上边距），这样三个页面的列表起始线一致。
                LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, dp(48));
                hp.topMargin = dp(4);
                hp.leftMargin = dp(16);
                hp.rightMargin = dp(16);
                col.addView(headerBar, hp);
            }

            missingGroup = mode == MODE_FAV ? new MissingShelfGroup(ctx, this::filterAndRender) : null;
            if (missingGroup != null) col.addView(missingGroup, new LinearLayout.LayoutParams(-1, -2));

            // 固定头部由书架分页器承载，列表只占其下方区域。
            list = new ListView(c);
            list.setDivider(null);
            list.setDividerHeight(0);
            // 底部额外让出玻璃导航条的高度（1.11.0）：内容区现在满屏铺，
            // 导航条浮在它上面，不 reserve 这一段的话最后一条永远被压住、滚不出来。
            // 必须配 setClipToPadding(false)，否则 padding 区会把滚出去的内容裁掉，
            // 视觉上就是「列表滚到一半被切了一条」。
            list.setPadding(dp(20), dp(8), dp(20), dp(10) + Glass.navInsetPx(ctx));
            list.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            // 1.24.18：行变成圆角卡片后，分隔线跟「全部」页对齐到 1dp
            list.setDividerHeight(dp(10));
            list.setClipToPadding(false);
            list.setBackgroundColor(Palette.canvasBg(ctx));
            // ⚠️ 1.14.12（E5）：快速滑动时**暂停投递缩略图任务**。
            //
            // 原来 getView 里无条件 ThumbLoader.load(...)，而 3 线程池没有取消机制
            // （waiting 表按 key 合并，滑走了也照渲）。300 本书的目录快速滑一遍，
            // 等于排 300 个「渲首页 + 写磁盘」的任务，绝大部分渲出来立刻被复用掉。
            //
            // 这里只做「甩动期间不投递」，停下后 getView 会重新请求缺的——
            // getView 里的 tag 核对逻辑原样保留，不做任何改动。
            ThumbLoader.attachScrollPause(list);
            col.addView(list, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            load();
        }

        // ================= 顶部操作栏 =================

        @Override public View recentHeader() { return headerBar; }
        @Override public int[] recentCounts() { return filterCounts; }

        private void refreshRecent() {
            if (!isAttachedToWindow()) return;
            // 文件可能在应用外被移动，即使偏好和进度未变也要重读列表。
            if (loadedOnce && returnAnchor == null) saveScrollAnchor();
            load();
        }

        /**
         * 按「在读 / 已读 / 全部」筛一遍，顺便统计三个档的条数。
         *
         * <p>判据只用 {@link Prefs.Progress#finished()}：末页（含末页前一页的余量）
         * 就算读完。没有进度记录的书算「在读」——用户点开过、还没读，
         * 归到「读完」显然不对。
         */
        private List<Item> applyRecentFilter(List<Item> all) {
            int reading = 0, finished = 0;
            List<Item> out = new ArrayList<>();
            int sel = recentFilter;
            for (Item it : all) {
                Prefs.Progress pr = Prefs.getProgress(it.path);
                boolean done = pr != null && pr.finished();
                if (done) finished++; else reading++;
                if (sel == Prefs.RECENT_ALL
                        || (sel == Prefs.RECENT_FINISHED) == done) {
                    out.add(it);
                }
            }
            filterCounts[Prefs.RECENT_READING] = reading;
            filterCounts[Prefs.RECENT_FINISHED] = finished;
            filterCounts[Prefs.RECENT_ALL] = all.size();
            if (pager != null) pager.refreshShelfChrome();
            return out;
        }

        private LinearLayout buildHeader() {
            LinearLayout h = new LinearLayout(ctx);
            h.setOrientation(HORIZONTAL);
            h.setGravity(Gravity.CENTER_VERTICAL);
            h.setBackgroundColor(Color.TRANSPARENT);
            h.setPadding(0, 0, dp(0), 0);

            headerLeft = new TextView(ctx);
            headerLeft.setTextSize(14);
            headerLeft.setTypeface(Typeface.DEFAULT_BOLD);
            headerLeft.setTextColor(Palette.textSub(ctx));
            headerLeft.setSingleLine(true);
            headerLeft.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            h.addView(headerLeft);
            if (mode == MODE_RECENT) {
                resumeCard = ResumeCard.addTo(h, Prefs.SCOPE_PDF, f -> {
                    returnAnchor = ShelfAnchor.capture(Prefs.getHomeLayout() == Prefs.LAYOUT_GRID
                            ? gridView : list, f.getAbsolutePath());
                    openRecent(f.getAbsolutePath());
                });
            }

            btnSelectAll = headerBtn(getResources().getString(R.string.multi_all), v -> {
                if (!currentData.isEmpty() && selected.size() == currentData.size()) {
                    selected.clear();
                } else {
                    selected.clear();
                    for (Item it : currentData) selected.add(it.path);
                }
                refreshSelectionUi();
            });
            btnSelectAll.setVisibility(GONE);
            h.addView(btnSelectAll);

            btnDelete = headerBtn(getResources().getString(R.string.multi_delete),
                    v -> confirmDelete());
            btnDelete.setTextColor(Palette.accent(ctx));
            btnDelete.setVisibility(GONE);
            h.addView(btnDelete);

            // 「批量」更多操作：收藏、复制路径。
            // 多选栏横向空间紧张，收进一个菜单里，不占额外宽度。
            btnMore = headerBtn("⋯", v -> showBatchMenu());
            btnMore.setContentDescription("批量操作");
            btnMore.setTextColor(Palette.primary(ctx));
            btnMore.setVisibility(GONE);
            h.addView(btnMore);

            headerRight = headerBtn(getResources().getString(R.string.multi_select),
                    v -> setSelecting(!selecting));
            headerRight.setTextColor(Palette.primary(ctx));
            h.addView(headerRight);

            // 网格 / 列表 切换按钮（1.9.0 加的，主人要「两种排布都要」）
            // 放最右边（多选按钮之后），因为它是「视图设置」而不是「操作」
            btnLayout = headerBtn("", v -> toggleLayout());
            btnLayout.setTextColor(Palette.primary(ctx));
            h.addView(btnLayout);

            return h;
        }

        /**
         * 切换「九宫格 / 列表」。
         *
         * <p>「最近」的排布记在 {@link Prefs#getHomeLayout()}。
         */
        private void toggleLayout() {
            int now = Prefs.getHomeLayout();
            int next = now == Prefs.LAYOUT_GRID ? Prefs.LAYOUT_LIST : Prefs.LAYOUT_GRID;
            Prefs.setHomeLayout(next);
            updateLayoutBtn();
            filterAndRender();          // 保留折叠组的完整数据源
        }

        private void updateLayoutBtn() {
            if (btnLayout == null) return;
            boolean grid = Prefs.getHomeLayout() == Prefs.LAYOUT_GRID;
            // 用图标字符而不是文字：文字（"网格"/"列表"）太占横向空间，
            // 会把「多选」挤走。这两个符号在系统字体里都有。
            btnLayout.setText(grid ? "▦" : "☰");
        }

        private TextView headerBtn(String text, View.OnClickListener l) {
            TextView t = new TextView(ctx);
            t.setText(text);
            t.setTextSize(14);
            t.setTextColor(Palette.primary(ctx));
            t.setPadding(dp(10), dp(8), dp(10), dp(8));
            t.setGravity(Gravity.CENTER);
            t.setClickable(true);
            t.setBackground(Ui.touch(ctx, Color.TRANSPARENT, Palette.press(ctx), 12));
            t.setOnClickListener(l);
            return t;
        }

        private void updateHeader() {
            if (headerBar == null) return;
            if (selecting) {
                headerLeft.setText(getResources().getString(
                        R.string.multi_selected, selected.size()));
            } else if (mode == MODE_FAV) {
                // 收藏页计数直接数集合本身：filterCounts 是「最近」专用的三档统计
                headerLeft.setText("收藏 " + allData.size() + " 本");
            } else {
                headerLeft.setText("最近 " + filterCounts[Prefs.RECENT_ALL] + " 条");
            }
            if (resumeCard != null) {
                String pin = Prefs.resumePin(Prefs.SCOPE_PDF);
                boolean redundant = currentData.size() <= 1
                        && (pin.isEmpty() || (currentData.size() == 1 && pin.equals(currentData.get(0).path)));
                resumeCard.bind(headerLeft, renderedRecent, selecting, redundant);
            }
            boolean hasItems = !currentData.isEmpty();
            headerRight.setVisibility(hasItems || selecting ? VISIBLE : GONE);
            headerRight.setEnabled(hasItems || selecting);
            if (btnLayout != null) btnLayout.setVisibility(hasItems && !selecting ? VISIBLE : GONE);
            btnSelectAll.setVisibility(selecting ? VISIBLE : GONE);
            btnDelete.setVisibility(selecting && mode != MODE_FAV ? VISIBLE : GONE);
            if (btnMore != null) btnMore.setVisibility(selecting ? VISIBLE : GONE);
            headerRight.setText(selecting
                    ? getResources().getString(R.string.multi_done)
                    : getResources().getString(R.string.multi_select));

            boolean allOn = !currentData.isEmpty() && selected.size() == currentData.size();
            btnSelectAll.setText(allOn
                    ? getResources().getString(R.string.multi_none)
                    : getResources().getString(R.string.multi_all));
            btnDelete.setEnabled(!selected.isEmpty());
            btnDelete.setAlpha(selected.isEmpty() ? 0.35f : 1f);
        }

        private void refreshSelectionUi() {
            updateHeader();
            // ⚠️ 两个 adapter 都要通知（1.9.1 修的真 bug）。
            // 原来只 notify 了 ListView 的 adapter；九宫格用的是另一个
            // gridAdapter，**全文件从未调用过它的 notifyDataSetChanged**。
            // 后果：网格模式下点击/长按选中后，顶部「已选 N 项」变了，
            // 但格子本身的背景色和勾选图标纹丝不动（真机实测该格像素 0 变化），
            // 用户以为没选中，实际 selected 已经变了 —— 很容易误删。
            if (adapter != null) adapter.notifyDataSetChanged();
            if (gridAdapter != null) gridAdapter.notifyDataSetChanged();
        }

        private void setSelecting(boolean on) {
            selecting = on;
            if (!on) selected.clear();
            refreshSelectionUi();
        }

        /** 返回键：优先退出多选，返回 true 表示已消费 */
        boolean exitSelecting() {
            if (!selecting) return false;
            setSelecting(false);
            return true;
        }

        /**
         * 收藏页的刷新入口（1.24.19）。
         *
         * <p>收藏仍保留缺失路径。只在收藏或进度变化时重画，免得每次切页都重建列表。
         * 判据是原始串 + 进度版本 ——
         * 后者是因为行上的「读至 xx%」也要跟着更新（收藏页只标进度、不筛进度）。
         */
        void reloadFavorites() {
            if (mode != MODE_FAV) return;
            String raw = Prefs.getFavRaw(Prefs.FAV_SCOPE_PDF);
            if (raw.equals(renderedFavRaw) && renderedProgress == Prefs.progressVersion()) return;
            allData = parse(raw);
            filterAndRender();
        }

        /** 上次重画收藏页时的原始串（判「有没有变」用） */
        private String renderedFavRaw;

        // ================= 删除（只删记录） =================

        /**
         * 多选时的批量操作菜单（1.9.2）。
         *
         * <p>批量收藏或复制路径。
         */
        private void showBatchMenu() {
            if (selected.isEmpty()) return;
            final int n = selected.size();
            boolean removing = mode == MODE_FAV;
            String[] items = {removing ? "取消收藏" : "加入收藏", "复制 " + n + " 个路径"};
            AppDialogs.builder(ctx)
                    .setTitle("批量操作")
                    .setItems(items, (d, w) -> {
                        if (w == 0) batchFavorite(removing);
                        else batchCopyPaths();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }

        private void batchFavorite(boolean removing) {
            int count = Prefs.updateFavorites(Prefs.FAV_SCOPE_PDF, selected, !removing);
            setSelecting(false);
            notifyFavChanged();
            ((MainActivity) ctx).toast((removing ? "已取消收藏 " : "已加入收藏 ") + count + " 项");
        }

        /** 批量复制路径到剪贴板 */
        private void batchCopyPaths() {
            StringBuilder sb = new StringBuilder();
            for (String p : selected) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(p);
            }
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(
                            "PDF 路径", sb.toString()));
                    ((MainActivity) ctx).toast("已复制 " + selected.size() + " 个路径");
                    setSelecting(false);
                    return;
                }
            } catch (Throwable ignored) { }
            ((MainActivity) ctx).toast("复制失败");
        }

        private void confirmDelete() {
            if (selected.isEmpty()) return;
            final int n = selected.size();
            AppDialogs.builder(ctx)
                    .setTitle(R.string.multi_delete_title)
                    .setMessage(getResources().getString(R.string.multi_delete_msg, n))
                    .setNegativeButton(R.string.action_cancel, null)
                    .setPositiveButton(R.string.action_del, (d, w) -> doDelete())
                    .show();
        }

        private void doDelete() {
            List<String> paths = new ArrayList<>(selected);
            removeRecentRecords(paths);
            selected.clear();
            selecting = false;
            load();
            android.widget.Toast.makeText(ctx,
                    getResources().getString(R.string.multi_deleted, paths.size()),
                    android.widget.Toast.LENGTH_SHORT).show();
        }

        // ================= 数据加载 =================

        void load() {
            loadedOnce = true;
            // ⚠️ 视图已经脱离窗口就别再干活（1.9.1 修）。
            //
            // 下面「扫描中」分支会 `ui.postDelayed(this::load, 400)`，
            // 而 ui 是主线程 Handler、Runnable 强引用着这个 FileListView。
            // MainActivity.switchTo() 会 content.removeAllViews() 把整个
            // HomeView 扔掉，但队列里的 load() 照样会跑：mode==1 且 cache 非空时
            // 每次都 showBrowser() → removeAllViews() + new FolderBrowser(...)，
            // 在**已经不在窗口上的视图树**里每 400ms 重建一整套列表，
            // 直到扫描线程 finally 把 scanning 复位。纯属白烧 CPU 和内存。
            if (!isAttachedToWindow()) return;
            if (mode == MODE_ALL) {
                // 全部：文件夹分组 → 九宫格
                if (!Util.hasAllFiles(ctx)) {
                    showPermission();
                    return;
                }
                // 1) 内存里有，直接用
                if (cache != null) {
                    showBrowser(cache);
                    maybeRevalidate();
                    return;
                }
                // 2) 磁盘缓存（冷启动不再等扫描）
                //
                // ⚠️ 1.12.7 修：这里原来只调一次 ScanCache.load()，且**没判空**。
                // 磁盘缓存不存在（= 扫过一次但没落盘成功、或被「清缓存」清掉）时，
                // 整个 mode==1 分支会一路掉到底 —— 既没 showBrowser、也没 showLoading、
                // 更没有错误提示，只留一个空容器；`scanning` 也没打开，
                // 所以连自愈的重投都不会触发。表现为「点『全部』没反应」，
                // 真机实测就是这样，切到别的标签再切回来也不会好。
                // 现在：读不到快照就直接当成「首次」走扫描那条路。
                if (!diskLoaded) {
                    diskLoaded = true;
                    showLoading();
                    final int epoch = ScanCache.rootEpoch(Prefs.SCOPE_PDF);
                    final Context app = ctx.getApplicationContext();
                    new Thread(() -> {
                        ScanCache.Snapshot loaded = null;
                        try { loaded = ScanCache.load(app); } catch (Throwable ignored) { }
                        if (loaded != null) FileStatCache.warm(loaded.files);
                        final ScanCache.Snapshot snap = loaded;
                        ui.post(() -> {
                            if (!isAttachedToWindow() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_PDF)) return;
                            if (snap != null && !snap.files.isEmpty()) {
                                cache = snap.files;
                                cacheTime = snap.stale ? 0L : snap.scanTime;
                                showBrowser(cache);
                                maybeRevalidate();
                            } else if (!scanning) {
                                showLoading();
                                startScan(false);
                            }
                        });
                    }, "pdf-cache").start();
                    return;
                }
                // 3) 真·首次：必须扫
                if (scanning) {
                    showLoading();
                    return;
                }
                showLoading();
                startScan(false);
                return;
            }

            if (mode == MODE_FAV) {
                // 收藏（1.24.19）：数据源是 Prefs 里的收藏路径集合，
                // 与「最近」列表互不相干 —— 一本书被移出最近，收藏还在。
                allData = parse(Prefs.getFavRaw(Prefs.FAV_SCOPE_PDF));
                filterAndRender();
                return;
            }

            // 最近
            String raw = Prefs.getRecentRaw();
            allData = parse(raw);
            filterAndRender();
        }

        /**
         * 后台核对：缓存过期就静默重扫一遍，扫完直接换掉列表。
         * 只在用户还停在根层时替换视图，避免打断已经点进文件夹的操作。
         */
        private void maybeRevalidate() {
            if (cacheTime > 0 && System.currentTimeMillis() - cacheTime < ScanCache.FRESH_MS) return;
            startScan(true);
        }

        void refreshIndexedFiles() {
            if (!Util.hasAllFiles(ctx)) return;
            List<File> snapshot = cache;
            ScanCache.checkExistingFiles(Prefs.SCOPE_PDF, snapshot, ui, remaining -> {
                if (!isAttachedToWindow() || cache != snapshot) return;
                cache = remaining;
                if (browserRef != null && browserRef.getParent() == this) browserRef.replaceFiles(remaining);
            });
            maybeRevalidate();
        }

        /**
         * 扫描本地 PDF。
         * @param silent true = 后台静默核对（不显示加载动画，扫完直接刷新）
         */
        private void startScan(boolean silent) {
            if (scanning) return;
            scanning = true;
            final int epoch = ScanCache.rootEpoch(Prefs.SCOPE_PDF);
            new Thread(() -> {
                // ⚠️⚠️ **整个线程体必须包 try/finally**，且 `scanning = false`
                // 要放在 finally 里。踩过的坑：
                // 原来 `scanning = false` 只写在 `ui.post` 的 lambda 里，
                // 线程体没有 try —— 一旦 `scanPdf` / `ScanCache.save` 抛任何
                // RuntimeException 或 OOM，线程直接死掉，`scanning` **永远为 true**。
                // 于是：
                //   · `load()` 每 400ms 把自己重投一次（见本方法上方的重投逻辑），
                //     界面永久停在「正在扫描本地 PDF…」；
                //   · `startScan` 开头的 `if (scanning) return;` 挡住一切重扫，
                //     连"重新扫描"按钮都救不回来 —— 只能重启 App。
                // 这不是假想：历史上 `naturalCompare` 的传递性缺陷就会让
                // `sortByFolderAndName` 抛 IllegalArgumentException，正是这条链。
                boolean interrupted = false;
                boolean failed = false;
                // 初值也得是只读的：异常路径下它会被当 result 用（虽然此时
                // wasFailed=true 走另一支），保持类型约定一致更安全。
                List<File> found = java.util.Collections.emptyList();
                try {
                    // ⚠️ 即使静默模式也要传 ScanProgress —— 目的不是报进度，
                    // 而是让扫描**能被打断**：cancelled() 会在视图分离后返回 true，
                    // scanPdf 立刻停下来。之前 silent 传 null，于是「进首页后马上
                    // 点开一个 PDF」会让这条线程继续扫完 6 层/2000 个文件，
                    // 白耗 IO 和电，扫完还 post 一个持有已销毁视图的回调。
                    final Util.ScanProgress cb = new Util.ScanProgress() {
                        @Override public void onProgress(int files, int dirs, String dir) {
                            if (!silent) onScanProgress(files, dirs, dir);   // 静默时不刷 UI
                        }
                        @Override public boolean cancelled() {
                            return !isAttachedToWindow() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_PDF);
                        }
                    };
                    found = Util.scanPdf(Util.SCAN_MAX_DEPTH, Util.SCAN_MAX_COUNT, cb);

                    // ⚠️ 被中断时**必须丢弃结果**（1.8.3 引入可中断后漏了这一步）。
                    //
                    // scanPdf 遇到 cancelled() 会立刻返回，此时 found 只是
                    // 「扫到一半」的列表。如果照旧落盘 + 赋值，会出两件事：
                    //   ① ScanCache.save 用 tmp→rename 直接盖掉旧缓存，
                    //      半截列表把完整缓存**永久写坏**；
                    //   ② 静态 cache 被赋成半截列表后非 null，load() 走
                    //      「内存里有，直接用」，而 cacheTime 刚刷新过，
                    //      ScanCache.FRESH_MS（60 秒）内不再核对 ——
                    //      用户会看到一份**少了一堆 PDF** 的列表，且 60 秒不自愈。
                    //      极端情况 found 为空 → 首页直接显示「没有找到 PDF 文件」。
                    // 触发场景很日常：冷启动后立刻点「更多」，或扫描中打开一个 PDF。
                    interrupted = Util.wasCancelled(cb);
                    if (interrupted) {
                        if (Debug.ON) Debug.log("startScan: 扫描被中断（视图已分离），丢弃 "
                                + found.size() + " 条半截结果");
                    } else {
                        FileStatCache.warm(found);
                        ScanCache.savePdfScan(ctx.getApplicationContext(), epoch, found);
                    }
                } catch (Throwable t) {
                    // 扫描/落盘失败：别让线程带着 scanning=true 死掉
                    failed = true;
                    if (Debug.ON) Debug.log("startScan 异常: " + t);
                } finally {
                    // 复位点放在 finally —— 无论成功、中断还是异常，都必须复
                    final List<File> result = found;
                    final boolean wasInterrupted = interrupted;
                    final boolean wasFailed = failed;
                    ui.post(() -> {
                        scanning = false;
                        if (scanAgain) {
                            scanAgain = false;
                            if (isAttachedToWindow()) { startScan(silent); return; }
                        }
                        if (epoch != ScanCache.rootEpoch(Prefs.SCOPE_PDF)) return;
                        if (wasFailed) {
                            // ⚠️ 失败必须**真的把加载态摘掉**（1.9.1 修）。
                            //
                            // 原来这里只 `progressText = null; invalidate();` ——
                            // invalidate() 只是重绘，**从不移除 loadingView**。
                            // 而正常路径靠 showBrowser() 里的 hideAll() 清理。
                            // 于是扫描/落盘一旦抛异常（历史上 naturalCompare
                            // 的传递性缺陷就会让 sortByFolderAndName 抛
                            // IllegalArgumentException），用户就永久卡在
                            // 「正在扫描本地 PDF…」转圈，只能切 tab 才能脱身。
                            progressText = null;
                            if (!isAttachedToWindow()) return;
                            // 有旧列表就继续用旧列表；没有就给个带重试的错误态
                            if (cache != null && !cache.isEmpty()) {
                                showBrowser(cache);
                            } else {
                                showEmpty("扫描出错了",
                                        "点这里重试", v -> {
                                            ScanCache.clear(ctx.getApplicationContext());
                                            load();
                                        });
                            }
                            return;
                        }
                        progressText = null;      // 加载视图马上会被替换掉
                        if (wasInterrupted) return;  // 半截结果既不进内存也不刷 UI
                        cache = result;
                        cacheTime = System.currentTimeMillis();
                        if (!isAttachedToWindow()) return;
                        if (browserRef == null || browserRef.getParent() != this) showBrowser(result);
                        else {
                            hideAll();
                            browserRef.replaceFiles(result);
                        }
                        if (checkMovedAfterScan) {
                            checkMovedAfterScan = false;
                            if (ctx instanceof MainActivity) ((MainActivity) ctx).offerMovedBooks(Prefs.SCOPE_PDF, result);
                        }
                        // 1.14.18：扫出 0 本、且排除列表非空 —— 大概率是刚把整个
                        // 书库排掉了（真机踩过：110 本瞬间全没，屏幕上只剩一句
                        // 「没有找到 PDF 文件」）。
                        //
                        // 排除前的确认框只能拦住「当场算得出会空」的情形：
                        // 如果这中间状态变过（比如扫描还没回来就点了下一刀），
                        // 就算不准。所以这里兜一道底 —— 给一条能一键恢复的提示，
                        // 比让用户自己去设置里翻要强得多。
                        // 静默扫描也要提示：书库是「持久状态」，用户切回来
                        // 看到的是一片空白，跟这次扫描是不是静默无关。
                        if (result.isEmpty()) {
                            int excl = Prefs.excludedDirs(Prefs.SCOPE_PDF).size();
                            if (excl > 0 && ctx instanceof MainActivity) {
                                final MainActivity act = (MainActivity) ctx;
                                act.showUndo("书库是空的：已排除 " + excl + " 个目录",
                                        () -> {
                                            Prefs.setExcludedRaw(Prefs.SCOPE_PDF, "");
                                            rescanNow();
                                            act.toast("已取消全部排除，正在重新扫描…");
                                        });
                            }
                        }
                    });
                }
            }, "pdf-scan").start();
        }

        /** 「全部」使用独立的文件夹浏览器，排布与「最近」分开。 */
        private void showBrowser(List<File> items) {
            hideAll();
            removeAllViews();
            FolderBrowser fb = new FolderBrowser(ctx, items);
            browserRef = fb;
            addView(fb, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        /** 数据变了就重画（搜索框 1.17.4 已撤，不再过滤） */
        private void filterAndRender() {
            render(allData);
        }

        private void render(List<Item> items) {
            renderedRecent = Prefs.getRecentRaw();
            renderedFavRaw = Prefs.getFavRaw(Prefs.FAV_SCOPE_PDF);
            renderedProgress = Prefs.progressVersion();
            hideAll();
            if (missingGroup != null) items = missingGroup.arrange(items, item -> item.path);
            currentData = items;
            // 已删除的记录要从选中集合里剔除，避免"已选 N 项"虚高
            if (!selected.isEmpty()) {
                Set<String> alive = new HashSet<>();
                for (Item it : items) alive.add(it.path);
                selected.retainAll(alive);
            }
            if (items.isEmpty()) {
                selecting = false;
                selected.clear();
                updateHeader();
                updateLayoutBtn();
                adapter = null;
                list.setAdapter(null);
                if (missingGroup != null && missingGroup.getVisibility() == VISIBLE) {
                    showAsList(items);  // Keep the expandable group reachable, even without available books.
                } else if (mode == MODE_FAV) {
                    showEmpty("还没有收藏", "阅读时点右上角星标，即可收藏。");
                } else if (mode == MODE_RECENT && recentFilter != Prefs.RECENT_ALL && filterCounts[Prefs.RECENT_ALL] > 0) {
                    // 「最近」页的空态要区分「筛掉了」和「真没有」（1.13.0）：
                    // 选了「已读」但一本都没读完时，提示「还没有阅读记录」是错的，
                    // 用户会以为自己的书丢了 —— 实际只是筛选里没有。
                    showEmpty(recentFilter == Prefs.RECENT_FINISHED
                                    ? "还没有读完的书" : "没有在读的书",
                            "点上方「全部记录」查看全部阅读记录");
                } else {
                    showEmpty("还没有阅读记录", "打开过的 PDF 会出现在这里。", v -> select(MODE_ALL), "去书库");
                }
                // 列表空了，锚点也失效：留着它下次会去找一本已经不在的书
                scrollAnchorPath = null;
                scrollAnchorPos = -1;
                scrollAnchorTop = 0;
                return;
            }
            updateLayoutBtn();

            // 按当前排布方式决定显示 ListView 还是 GridView（1.9.0）
            boolean grid = Prefs.getHomeLayout() == Prefs.LAYOUT_GRID;
            if (grid) {
                showAsGrid(items);
            } else {
                showAsList(items);
            }
            // 切回这一页时把滚动位置还原（1.13.1）。
            // 必须放在 setAdapter 之后、而且是 post 到下一帧——
            // 详见 restoreScrollAnchor() 的注释。
            restoreScrollAnchor();
            if (returnAnchor != null) {
                returnAnchor.restore(grid ? gridView : list);
                returnAnchor = null;
            }
            updateHeader();
        }

        /** 列表排布：一行一本，左边封面缩略图 + 标题 + 副标题 */
        private void showAsList(List<Item> items) {
            // 把网格撤掉（它在 col 里，和 list 同一个父容器）
            detachGrid();
            list.setVisibility(VISIBLE);

            adapter = new Adapter(items);
            list.setAdapter(adapter);
            list.setOnItemClickListener((p, v, pos, id) -> {
                Item it = (Item) p.getAdapter().getItem(pos);
                if (selecting) {
                    if (!selected.remove(it.path)) selected.add(it.path);
                    refreshSelectionUi();
                } else {
                    returnAnchor = ShelfAnchor.capture((android.widget.AbsListView) p, it.path);
                    openRecent(it.path);
                }
            });
            list.setOnItemLongClickListener((p, v, pos, id) -> {
                Item it = (Item) p.getAdapter().getItem(pos);
                if (selecting) {
                    selected.add(it.path);
                    refreshSelectionUi();
                } else {
                    showMenu(it.path);
                }
                return true;
            });
        }

        /**
         * 九宫格排布：三列封面墙（主人要的 C 方案）。
         *
         * <p>与列表共用同一份 {@code items} 和同一套多选逻辑，
         * 只是换了 View 载体。网格里长按 = 进入多选并选中该项，
         * 再长按别的项继续加选 —— 和列表一致。
         */
        private void showAsGrid(List<Item> items) {
            // ⚠️ 1.12.7 修的真 bug：这里原来只 setVisibility(GONE)，**没摘 adapter**。
            //
            // 「最近」页的数据变化时会走 render() → showAsGrid()，
            // 而 GONE 只是不绘制，ListView 里上一次的 adapter 和它的 ItemView
            // 全都还在父容器里。两个后果都被真机验到了：
            //   ① render() 早退的空态分支（空数据 → showEmpty）不碰 list，
            //      于是「空列表」叠在旧的「最近 N 条」上，用户看着数据没变；
            //   ② 列表与网格是**同一个父容器**里的兄弟视图，只要网格那一刻还没
            //      填内容（或只有一两条），下面的旧列表就从缝里透出来，
            //      一屏上同时出现「行式」和「宫格式」两种排布。
            // 容器满屏 + 只有叠错了才会让用户看到「点标签没反应」——
            // 底下一层其实早就换页了。
            list.setAdapter(null);
            detachGrid();
            list.setVisibility(GONE);
            if (gridView == null) {
                gridView = new android.widget.GridView(ctx);
                gridView.setNumColumns(3);
                // E5：网格同样在甩动期间暂停缩略图投递
                ThumbLoader.attachScrollPause(gridView);
                gridView.setHorizontalSpacing(dp(12));
                gridView.setVerticalSpacing(dp(16));
                // 同样要给浮在下面的玻璃导航条让位（见上面 ListView 那处注释）
                gridView.setPadding(dp(16), dp(12), dp(16), dp(12) + Glass.navInsetPx(ctx));
                gridView.setClipToPadding(false);
                gridView.setStretchMode(android.widget.GridView.STRETCH_COLUMN_WIDTH);
                gridView.setBackgroundColor(Palette.canvasBg(ctx));
                gridView.setVerticalScrollBarEnabled(false);
                gridView.setSelector(new android.graphics.drawable.ColorDrawable(0));

                gridView.setOnItemClickListener((p, v, pos, id) -> {
                    Item it = (Item) p.getAdapter().getItem(pos);
                    if (selecting) {
                        if (!selected.remove(it.path)) selected.add(it.path);
                        refreshSelectionUi();
                    } else {
                        returnAnchor = ShelfAnchor.capture((android.widget.AbsListView) p, it.path);
                        openRecent(it.path);
                    }
                });
                gridView.setOnItemLongClickListener((p, v, pos, id) -> {
                    Item it = (Item) p.getAdapter().getItem(pos);
                    if (selecting) {
                        selected.add(it.path);
                        refreshSelectionUi();
                    } else {
                        showMenu(it.path);
                    }
                    return true;
                });
            }
            gridAdapter = new GridAdapter(items);
            gridView.setAdapter(gridAdapter);
            if (gridView.getParent() == null) {
                // 挂在 headerBar 之后、和 list 同一个父容器
                android.view.ViewGroup parent = (android.view.ViewGroup) list.getParent();
                parent.addView(gridView, parent.indexOfChild(list),
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            }
            gridView.setVisibility(VISIBLE);
        }

        /**
         * 记住「这一页滚到哪儿了」（1.13.1）。
         *
         * <p>为什么不能只存 {@code getFirstVisiblePosition()}：
         * 列表内容是「路径字符串」拆出来的，用户删一条记录、或筛选从「全部」
         * 切到「在读」，就少了几项，同一个下标指向的是**另一本书**。
         * 按位置存，切回来会跳到一本完全无关的书上，比不恢复更糟。
         * 所以存的是「第一条可见项的 path」+ 当时的像素偏移（{@code top}）。
         * 恢复时先按 path 找下标，找不到就退回按位置、再不行就回顶。
         *
         * <p>只在「切页时」写，不在滚动回调里实时写：滚动回调每帧都来，
         * 每帧存一次纯属浪费；切页那一刻的值本来就等于用户看到的最后一帧。
         */
        private void saveScrollAnchor() {
            if (list.getVisibility() == VISIBLE) {
                int pos = list.getFirstVisiblePosition();
                Item it = adapter == null || pos >= adapter.getCount()
                        ? null : (Item) adapter.getItem(pos);
                scrollAnchorPath = it == null ? null : it.path;
                scrollAnchorPos = pos;
                scrollAnchorTop = list.getChildAt(0) == null ? 0 : list.getChildAt(0).getTop();
            } else if (gridView != null && gridView.getVisibility() == VISIBLE) {
                int pos = gridView.getFirstVisiblePosition();
                Item it = gridAdapter == null || pos >= gridAdapter.getCount()
                        ? null : (Item) gridAdapter.getItem(pos);
                scrollAnchorPath = it == null ? null : it.path;
                scrollAnchorPos = pos;
                scrollAnchorTop = gridView.getChildAt(0) == null ? 0 : gridView.getChildAt(0).getTop();
            }
        }

        /**
         * 把 {@link #saveScrollAnchor()} 存下的位置还原回去，再清空。
         *
         * <p>必须 post 到下一帧：{@code setAdapter} 之后马上调
         * {@code setSelectionFromTop} 时，列表还没完成测量，
         * Android 会把这次定位丢掉或算错（尤其 GridView 的列宽要等测量）。
         *
         * <p>匹配顺序：path 命中 → 位置兜底 → 什么都不做（回顶）。
         */
        private void restoreScrollAnchor() {
            if (scrollAnchorPath == null && scrollAnchorPos < 0) return;
            final String path = scrollAnchorPath;
            final int posHint = scrollAnchorPos;
            final int top = scrollAnchorTop;
            scrollAnchorPath = null;
            scrollAnchorPos = -1;
            scrollAnchorTop = 0;

            final Runnable apply = () -> {
                if (path != null) {
                    int idx = indexOfPath(path);
                    if (idx < 0) return;   // 这本书已经不在列表里了，不硬猜位置
                    if (list.getVisibility() == VISIBLE) {
                        list.setSelectionFromTop(idx, top);
                    } else if (gridView != null) {
                        gridView.setSelectionFromTop(idx, top);
                    }
                    return;
                }
                if (posHint > 0) {
                    if (list.getVisibility() == VISIBLE) {
                        list.setSelectionFromTop(posHint, top);
                    } else if (gridView != null) {
                        gridView.setSelectionFromTop(posHint, top);
                    }
                }
            };
            if (list.getVisibility() == VISIBLE) {
                list.post(apply);
            } else if (gridView != null) {
                gridView.post(apply);
            }
        }

        private int indexOfPath(String path) {
            if (adapter != null) {
                for (int i = 0, n = adapter.getCount(); i < n; i++) {
                    Item it = (Item) adapter.getItem(i);
                    if (it != null && path.equals(it.path)) return i;
                }
            }
            if (gridAdapter != null) {
                for (int i = 0, n = gridAdapter.getCount(); i < n; i++) {
                    Item it = (Item) gridAdapter.getItem(i);
                    if (it != null && path.equals(it.path)) return i;
                }
            }
            return -1;
        }

        private void detachGrid() {
            if (gridView != null && gridView.getParent() != null) {
                ((android.view.ViewGroup) gridView.getParent()).removeView(gridView);
            }
        }

        private String subTitle(Item it) {
            File f = new File(it.path);
            if (!f.exists()) return ShelfText.MISSING;
            String progress = ShelfText.pageProgress(it.path);
            switch (Prefs.getSubInfo()) {
                case Prefs.SUB_SIZE_TIME:
                    return Util.size(f.length()) + " · " + Util.time(f.lastModified());
                case Prefs.SUB_READ_TIME:
                    long seconds = Prefs.getReadSeconds(it.path);
                    if (seconds > 0) return ShelfText.withSize(f, "阅读 " + Prefs.formatDuration(seconds));
                    break;
                case Prefs.SUB_FOLDER:
                    return ShelfText.withSize(f, ShelfText.location(f, "PDF"));
            }
            return ShelfText.recent(f, "PDF", progress);
        }

        private List<Item> parse(String raw) {
            List<Item> out = new ArrayList<>();
            // ⚠️ 必须走 Prefs.splitPathList 而不是自己 split：
            // 存进去的路径做过 U+0001 / 反斜杠转义，直接 split 会漏掉还原，
            // 含这些字符的路径会被劈成两半或变成不存在的路径。
            for (String p : Prefs.splitPathList(raw)) {
                if (p.isEmpty() || Prefs.isTransientPath(p)) continue;
                // 旧版本把漫画（压缩包 / 图片文件夹）写进最近的历史记录，读时一并滤掉
                if (!Util.isPdfName(p)) continue;
                // 「最近」只显示仍在原位置的文件；重新定位留给收藏和备份入口。
                if (mode == MODE_RECENT && !new File(p).isFile()) continue;
                out.add(new Item(p));
            }
            // 「最近」页拆「在读 / 已读」（1.13.0）。
            //
            // 返回的是新列表，currentData 拿到的就是筛选后的视图 ——
            // 多选「全选」「批量删除」自然只作用于看得见的这些，符合直觉。
            // ⚠️ 只有「最近」有在读/已读筛选。收藏页不筛（主人 2026-11-21 明确要求
            // 「收藏也不需要在读/已读」），它只标出读到哪里。
            if (mode == MODE_RECENT) return applyRecentFilter(out);
            return out;
        }

        /**
         * 长按一行的菜单（1.24.19 起有「收藏」）。
         *
         * <p>收藏是**按路径存的标记**，所以「最近」和「全部」里同一本书
         * 看到的是同一个状态；这里改完不需要重扫，只需通知收藏页刷新。
         *
         * <p>「移出最近」只在「最近」页有意义（收藏页/全部页的行不在最近列表里，
         * 对它们说「移出最近」是句空话），所以那一项按 mode 隐藏。
         */
        private void openRecent(String path) {
            MainActivity main = (MainActivity) ctx;
            if (!new File(path).exists()) main.offerRelocate(path, Prefs.SCOPE_PDF);
            else main.openPdf(path);
        }

        private void showMenu(String path) {
            boolean fav = Prefs.isFav(Prefs.FAV_SCOPE_PDF, path);
            java.util.List<String> items = new java.util.ArrayList<>();
            items.add(fav ? "取消收藏" : "加入收藏");
            items.add("文件信息");
            if (mode == MODE_RECENT) {
                // 「删除」二字容易被理解成删文件；这里只动最近记录（1.20.0）
                items.add(getResources().getString(R.string.action_remove_recent));
            }
            AppDialogs.builder(ctx)
                    .setTitle(Util.displayName(path))
                    .setItems(items.toArray(new String[0]), (d, w) -> {
                        if (w == 0) {
                            boolean now = Prefs.toggleFav(Prefs.FAV_SCOPE_PDF, path);
                            android.widget.Toast.makeText(ctx, now ? "已加入收藏" : "已取消收藏",
                                    android.widget.Toast.LENGTH_SHORT).show();
                            // 收藏页可能在别处挂着，通知它重画；
                            // 本页若本身就是收藏页，取消收藏要让这一行消失
                            notifyFavChanged();
                            if (mode == MODE_FAV) load();
                        } else if (w == 1) {
                            ShelfText.fileDetails(ctx, new File(path));
                        } else {
                            removeRecord(path);
                            load();
                        }
                    })
                    .show();
        }

        /** 收藏状态变了：让收藏页（如果已经建出来）重新读一遍集合 */
        private void notifyFavChanged() {
            FileListView fav = pageCache[ShelfSwipeOrder.FAVORITES];
            if (fav != null) fav.reloadFavorites();
        }

        // ---- 空态 / 加载态 ----

        private void showLoading() {
            hideAll();
            // ⚠️ 加载态同样要摘掉 GridView 并吃掉触摸（1.9.1）：
            // 否则转圈浮层下面还躺着上一批数据的网格，触摸能穿透命中旧条目。
            detachGrid();
            if (gridAdapter != null) { gridAdapter = null; gridView.setAdapter(null); }
            list.setVisibility(GONE);
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(Palette.pageBg(ctx));   // 不透明，别让下层透上来
            box.setClickable(true);

            android.widget.ProgressBar pb = new android.widget.ProgressBar(ctx);
            box.addView(pb);

            TextView tv = new TextView(ctx);
            tv.setText("正在扫描本地 PDF…");
            tv.setTextSize(14);
            tv.setTextColor(Palette.textSub(ctx));
            tv.setPadding(0, dp(14), 0, 0);
            box.addView(tv);

            // 进度明细：让用户看到「真的在动」，而不是以为卡住了
            progressText = new TextView(ctx);
            progressText.setTextSize(12.5f);
            progressText.setTextColor(Palette.textSub(ctx));
            progressText.setGravity(Gravity.CENTER);
            progressText.setPadding(dp(30), dp(8), dp(30), 0);
            progressText.setVisibility(GONE);
            box.addView(progressText);

            loadingView = box;
            // 同样要让出顶部固定条，否则扫描期间筛选条被不透明的加载浮层盖住
            // （理由见 overlayParams() 的注释：这是 1.13.0 修的那个「筛选条看不见」bug）。
            addView(box, overlayParams());
        }

        /**
         * 刷新扫描进度文字。
         *
         * <p>回调来自后台线程，这里只做字段赋值 + post 到主线程更新文本，
         * 不做任何视图重建（扫描期间每秒可能来好几条）。
         */
        private void onScanProgress(int files, int dirs, String dir) {
            final String shortDir = shortenPath(dir);
            ui.post(() -> {
                if (progressText == null || !isAttachedToWindow()) return;
                progressText.setVisibility(VISIBLE);
                progressText.setText("已找到 " + files + " 个 · 已看 " + dirs + " 个目录\n" + shortDir);
            });
        }

        /** 把长路径压成「…/父目录/当前目录」，避免文字撑爆一行 */
        private String shortenPath(String p) {
            if (p == null) return "";
            String[] parts = p.split("/");
            int n = parts.length;
            if (n <= 2) return p;
            return "…/" + parts[n - 2] + "/" + parts[n - 1];
        }

        private void showPermission() {
            hideAll();
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(VERTICAL);
            box.setGravity(Gravity.CENTER);

            TextView tv = new TextView(ctx);
            // 文案按系统版本分开写：API 30+ 是「所有文件访问」，API 24~29 只是普通的
            // 「存储权限」。统一说「所有文件访问」会让老系统的用户在设置里找不到那一项。
            tv.setText(Util.needsAllFilesSettingsPage()
                    ? "需要「所有文件访问」权限\n才能扫描本机 PDF"
                    : "需要「存储」权限\n才能扫描本机 PDF");
            tv.setTextSize(14);
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(Palette.textSub(ctx));
            tv.setPadding(dp(34), 0, dp(34), 0);
            box.addView(tv);

            TextView btn = new TextView(ctx);
            btn.setText(R.string.action_grant);
            btn.setTextSize(15.5f);
            btn.setTextColor(Palette.onPrimary(ctx));
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(30), dp(13), dp(30), dp(13));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(20);
            btn.setMinHeight(dp(48));
            btn.setBackground(Ui.touch(ctx, Palette.primary(ctx), Palette.press(ctx), 10));
            btn.setClickable(true);
            // ⚠️ 这里曾经绑的是 Util.requestAllFiles —— 那个方法整个函数体被
            // SDK >= R 包住，在 API 24~29 上是空操作，按钮点了没反应（1.9.6 修）。
            // 现在走 requestScanPermission，内部按版本分流：30+ 跳设置页、24~29 弹权限框。
            btn.setOnClickListener(v -> {
                if (!Util.requestScanPermission(ctx)) {
                    // 连兜底的应用详情页都打不开（极罕见），至少给句人话
                    android.widget.Toast.makeText(ctx,
                            "请到 系统设置 → 应用 → " + ctx.getString(R.string.app_name) + " → 权限 里手动开启存储权限",
                            android.widget.Toast.LENGTH_LONG).show();
                }
            });
            box.addView(btn, blp);

            TextView alt = new TextView(ctx);
            alt.setText("或用系统选择器打开单个文件");
            alt.setTextSize(14);
            alt.setTextColor(Palette.primary(ctx));
            alt.setGravity(Gravity.CENTER);
            alt.setPadding(dp(20), dp(16), dp(20), dp(16));
            alt.setClickable(true);
            alt.setOnClickListener(v -> ((MainActivity) ctx).pickShelfFile(0));
            box.addView(alt);

            emptyView = box;
            addView(box, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        private void showEmpty(String msg, String hint) {
            showEmpty(msg, hint, null);
        }

        /**
         * 空态。
         *
         * <p>{@code retry} 非空时显示一个自定义重试按钮（扫描失败用）。
         *
         * <p>⚠️ 必须顺手把 GridView 摘掉（1.9.1 修的真 bug）：
         * {@link #showAsGrid} 把 gridView 挂在同一层并 VISIBLE，而
         * {@code render()} 遇到空列表时只清了 list、**没动 gridView**。
         * gridView 上还挂着上一批数据的 adapter，这个 box 又没设 clickable，
         * 触摸会穿透下去命中**已经删掉的条目** → 打开一个不存在的文件。
         * 触发场景：网格模式下把「最近」全部删光。
         */
        private void showEmpty(String msg, String hint, View.OnClickListener retry) {
            showEmpty(msg, hint, retry, retry != null ? "重试" : null);
        }

        private void showEmpty(String msg, String hint, View.OnClickListener action, String actionLabel) {
            hideAll();
            list.setVisibility(GONE);
            detachGrid();
            if (gridAdapter != null) { gridAdapter = null; gridView.setAdapter(null); }
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(VERTICAL);
            box.setGravity(Gravity.CENTER);
            // 浮层必须不透明：否则底下的 ListView 会透过来看见（已删记录残留的元凶之一）
            box.setBackgroundColor(Palette.pageBg(ctx));
            // 并且要吃掉触摸，别让它漏到下层已失效的列表上
            box.setClickable(true);

            TextView tv = new TextView(ctx);
            tv.setText(msg);
            tv.setTextSize(15f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(Palette.textMain(ctx));
            box.addView(tv);

            if (hint != null) {
                TextView h = new TextView(ctx);
                h.setText(hint);
                h.setTextSize(13);
                h.setGravity(Gravity.CENTER);
                h.setTextColor(Palette.textSub(ctx));
                h.setPadding(dp(24), dp(8), dp(24), 0);
                box.addView(h);
            }

            if (action != null || mode == MODE_FAV) {
                // 收藏/最近空页提供直达入口，不用先找到顶部标签。
                TextView btn = new TextView(ctx);
                btn.setText(actionLabel != null ? actionLabel : "去书库");
                btn.setTextSize(14);
                btn.setTypeface(Typeface.DEFAULT_BOLD);
                btn.setTextColor(Palette.onPrimary(ctx));
                btn.setGravity(Gravity.CENTER);
                btn.setPadding(dp(22), dp(11), dp(22), dp(11));
                btn.setMinHeight(dp(44));
                btn.setBackground(Ui.touch(ctx, Palette.primary(ctx), Palette.press(ctx), 22));
                btn.setClickable(true);
                btn.setOnClickListener(action != null ? action : v -> select(MODE_ALL));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.topMargin = dp(18);
                box.addView(btn, blp);
            } else if (mode == MODE_ALL) {
                TextView btn = new TextView(ctx);
                btn.setText("重新扫描");
                btn.setTextSize(14);
                btn.setTypeface(Typeface.DEFAULT_BOLD);
                btn.setTextColor(Palette.onPrimary(ctx));
                btn.setGravity(Gravity.CENTER);
                btn.setPadding(dp(22), dp(11), dp(22), dp(11));
                btn.setMinHeight(dp(44));
                btn.setBackground(Ui.touch(ctx, Palette.primary(ctx), Palette.press(ctx), 22));
                btn.setClickable(true);
                btn.setOnClickListener(v -> {
                    HomeView.clearCache();
                    ScanCache.clear(ctx.getApplicationContext());
                    load();
                });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.topMargin = dp(18);
                box.addView(btn, blp);
            }

            emptyView = box;
            addView(box, overlayParams());
        }

        /** 空态或加载态同样留出固定头部，和网格、列表对齐。 */
        private FrameLayout.LayoutParams overlayParams() {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            // 「最近」页的头部由 SwipePager 里的共用筛选条（RecentShelfChrome）顶掉，
            // 空态/加载态也得让出同样的高度；收藏页的头部是自己的，
            // 不再额外让位 —— 它没有那条浮动的筛选条。
            lp.topMargin = mode == MODE_RECENT ? RecentShelfChrome.heightPx(ctx) : 0;
            return lp;
        }

        private void hideAll() {
            if (emptyView != null) { removeView(emptyView); emptyView = null; }
            if (loadingView != null) { removeView(loadingView); loadingView = null; }
        }
        private int dp(float v) {
            return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
        }

        // ================= Adapter =================

        class Adapter extends BaseAdapter {
            private final List<Item> data;
            Adapter(List<Item> d) { data = d; }
            @Override public int getCount() { return data.size(); }
            @Override public Object getItem(int i) { return data.get(i); }
            @Override public long getItemId(int i) { return i; }

            @Override
            public View getView(int i, View cv, ViewGroup parent) {
                LinearLayout row;
                if (cv instanceof LinearLayout) {
                    row = (LinearLayout) cv;
                } else {
                    row = new LinearLayout(ctx);
                    row.setOrientation(HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    // 1.24.18：主人要求「最近」也走圆角卡片，和「全部」那套一致。
                    // 底色改由 Ui.touch 在绑定时给（带按压水波纹），这里不再铺通栏白底
                    // ——setBackgroundColor 会顶掉 RippleDrawable，见 Adapter 末尾那段。
                    row.setPadding(dp(13), dp(10), dp(13), dp(10));

                    // 勾选框（多选时才显示，位置固定在最左，避免行高跳动）
                    ImageView2 chk = new ImageView2(ctx);
                    chk.setId(R.id.sel_check);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(22), dp(22));
                    clp.rightMargin = dp(11);
                    row.addView(chk, clp);

                    // 封面容器：封面 + 左上角「新」角标（1.22.0）。
                    // 角标要叠在封面左上角，作 row 的兄弟会各占一格，
                    // 所以包一层 FrameLayout；绑定时用 findViewById 找回，
                    // 不依赖 getChildAt 下标。
                    android.widget.FrameLayout coverBox = new android.widget.FrameLayout(ctx);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(38), dp(50));
                    ilp.rightMargin = dp(12);
                    row.addView(coverBox, ilp);

                    ImageView2 ic = new ImageView2(ctx);
                    ic.setId(android.R.id.icon);
                    coverBox.addView(ic, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                    TextView badge = Ui.newBadge(ctx);
                    badge.setId(R.id.badge_new);
                    android.widget.FrameLayout.LayoutParams blp =
                            new android.widget.FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    Gravity.TOP | Gravity.START);
                    blp.leftMargin = dp(2);
                    blp.topMargin = dp(2);
                    coverBox.addView(badge, blp);

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(VERTICAL);
                    col.setLayoutParams(new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView t1 = new TextView(ctx);
                    t1.setId(android.R.id.text1);
                    // 1.24.18：跟「全部」卡片行同一套字号（14/11、标题最多两行）
                    t1.setTextSize(14.5f);
                    t1.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    t1.setIncludeFontPadding(false);
                    t1.setTextColor(Palette.textMain(ctx));
                    t1.setMaxLines(2);
                    t1.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    col.addView(t1);

                    TextView t2 = new TextView(ctx);
                    t2.setId(android.R.id.text2);
                    t2.setTextSize(11f);
                    t2.setTextColor(Palette.textSub(ctx));
                    t2.setIncludeFontPadding(false);
                    t2.setPadding(0, dp(4), 0, 0);
                    col.addView(t2);
                    Ui.addShelfProgress(col);

                    row.addView(col);
                }

                Item it = data.get(i);
                TextView t1 = row.findViewById(android.R.id.text1);
                TextView t2 = row.findViewById(android.R.id.text2);
                ImageView2 ic = row.findViewById(android.R.id.icon);
                ImageView2 chk = row.findViewById(R.id.sel_check);

                t1.setText(Util.displayName(it.path));
                t2.setText(subTitle(it));
                Prefs.Progress reading = Prefs.isShowProgress() ? Prefs.getProgress(it.path) : null;
                Ui.bindShelfProgress(row, reading == null ? -1 : reading.percent());
                // 「新」角标（1.22.0）：复用条目必须每次重绑，见 Ui.bindNewBadge
                Ui.bindNewBadge(row.findViewById(R.id.badge_new), new File(it.path));

                // ⚠️ 缩略图（1.8.9 加的）。
                //
                // 原来这里只有一行 `ic.setImageResource(R.drawable.ic_doc)` ——
                // 一个写死的文档图标，**从来没加载过缩略图**。
                // 而「全部」页的九宫格走的是 ThumbLoader（内存→磁盘→渲染三级），
                // 明明有能力，首页「最近」却没用上，看着就像没做。
                //
                // 复用同一套 ThumbLoader：一本书只渲首页、带磁盘缓存，
                // 不会因为列表滚动就反复渲染。
                // 尺寸取 dp(120)（比 36dp 的显示框大 3 倍多，够清晰又不浪费内存）；
                // 回调里必须核对 tag —— ListView 会复用行，滚动时旧回调可能晚到，
                // 不核对就会把 A 书的封面画到 B 书那一行上。
                final String thumbPath = it.path;
                final ImageView2 iconView = ic;
                iconView.setTag(thumbPath);
                iconView.setBackground(Ui.rect(Palette.surface(ctx), dp(7)));
                iconView.setClipToOutline(true);
                iconView.setColorFilter(null);
                iconView.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);

                Bitmap hit = ThumbLoader.peek(thumbPath, dp(120));
                if (hit != null) {
                    iconView.setImageResource(0);
                    iconView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    iconView.setImageBitmap(hit);
                } else {
                    // 先放占位图标（渲染失败时至少能看出这里有个文件）
                    iconView.setImageResource(R.drawable.ic_media_pdf);
                    iconView.setColorFilter(Palette.mediaText(ctx, Prefs.SCOPE_PDF));
                    if (FileStatCache.of(thumbPath).isFile) ThumbLoader.load(thumbPath, dp(120), (path, bm) -> {
                        // ⚠️ 核对 tag：这一行可能已经被复用给别的文件了
                        if (bm == null || !thumbPath.equals(iconView.getTag())) return;
                        iconView.clearColorFilter();
                        iconView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                        iconView.setImageBitmap(bm);
                    });
                }

                // 1.24.18：圆角卡片 + 按压水波纹，与「全部」页那套一致。
                // ⚠️ 必须用 setBackground 挂 RippleDrawable；setBackgroundColor 会把它
                // 整个换掉，按下去就没有涟漪了（漫画、小说两个书架踩过这个坑）。
                boolean on = selecting && selected.contains(it.path);
                Ui.shelfCard(row, on, 16);
                row.setActivated(on);
                row.setAlpha(selecting && !on ? 0.76f : 1f);
                if (selecting) {
                    chk.setVisibility(VISIBLE);
                    chk.setImageResource(on ? R.drawable.ic_check_on : R.drawable.ic_check_off);
                } else {
                    chk.setVisibility(GONE);
                }
                // 1.24.18：无障碍描述（架构文档 §9 承认「只有最小集」）。
                // 逐个子控件拼出来的整行语义：书名 + 类型/大小 + 进度 + 选中态。
                // ⚠️ 子控件一律标 NO，否则 TalkBack 会把封面、两个 TextView
                // 逐个念一遍，读成一个毫无结构的碎片列表。
                row.setContentDescription(rtsRowDesc(it, t2.getText(), on, selecting));
                row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
                t1.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                t2.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                chk.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                return row;
            }
        }

        /**
         * 九宫格单元（1.9.0 C 方案）。
         *
         * <p>布局：封面（3:4 竖版，圆角）+ 两行书名 + 一行阅读进度。
         * 封面用 {@link ThumbLoader} 加载，尺寸取实际宽度的 1.5 倍保证清晰。
         *
         * <p>⚠️ 复用必须核对 tag：GridView 和 ListView 一样会回收复用单元格，
         * 旧回调晚到就会把 A 书的封面画到 B 书那一格上。
         */
        class GridAdapter extends BaseAdapter {
            private final List<Item> data;
            GridAdapter(List<Item> d) { data = d; }

            @Override public int getCount() { return data.size(); }
            @Override public Object getItem(int i) { return data.get(i); }
            @Override public long getItemId(int i) { return i; }

            @Override
            public View getView(int i, View cv, ViewGroup parent) {
                LinearLayout cell;
                if (cv instanceof LinearLayout) {
                    cell = (LinearLayout) cv;
                } else {
                    cell = new LinearLayout(ctx);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER_HORIZONTAL);
                    cell.setPadding(dp(6), dp(6), dp(6), dp(8));
                    if (Palette.isLiquid(ctx)) Ui.shelfCard(cell, false, 14);
                else cell.setBackground(Ui.touch(ctx, Palette.cardBg(ctx), Palette.press(ctx), 12));

                    // 封面容器：封面 + 左上角「新」角标（1.22.0）
                    android.widget.FrameLayout coverBox = new android.widget.FrameLayout(ctx);
                    cell.addView(coverBox, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0) {{
                        weight = 1f;
                    }});

                    ImageView2 cover = new ImageView2(ctx);
                    cover.setId(android.R.id.icon);
                    cover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    // 圆角：Android 原生没有简单的圆角 ImageView，
                    // 用 outlineProvider + clipToOutline 实现（API 21+，本项目 minSdk 24）
                    cover.setBackgroundColor(Palette.thumbBg(ctx));
                    cover.setClipToOutline(true);
                    cover.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override public void getOutline(View v, android.graphics.Outline o) {
                            o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(10));
                        }
                    });
                    coverBox.addView(cover, new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                    TextView badge = Ui.newBadge(ctx);
                    badge.setId(R.id.badge_new);
                    android.widget.FrameLayout.LayoutParams blp =
                            new android.widget.FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    Gravity.TOP | Gravity.START);
                    blp.leftMargin = dp(3);
                    blp.topMargin = dp(3);
                    coverBox.addView(badge, blp);

                    TextView name = new TextView(ctx);
                    name.setId(android.R.id.text1);
                    name.setTextSize(12.5f);
                    name.setTextColor(Palette.textMain(ctx));
                    name.setGravity(Gravity.CENTER_HORIZONTAL);
                    name.setMaxLines(2);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    name.setLineSpacing(0, 0.95f);
                    name.setPadding(dp(1), dp(5), dp(1), 0);
                    cell.addView(name);

                    TextView prog = new TextView(ctx);
                    prog.setId(R.id.grid_progress);
                    prog.setTextSize(11f);
                    prog.setTextColor(Palette.textSub(ctx));
                    prog.setGravity(Gravity.CENTER_HORIZONTAL);
                    prog.setSingleLine(true);
                    prog.setPadding(dp(1), dp(1), dp(1), 0);
                    cell.addView(prog);
                }

                Item it = data.get(i);
                ImageView2 cover = cell.findViewById(android.R.id.icon);
                TextView name = cell.findViewById(android.R.id.text1);
                TextView prog = cell.findViewById(R.id.grid_progress);

                name.setText(Util.displayName(it.path));
                // 进度：和列表副标题同一套文案（已经读 / 读至 xx% / 未读）
                FolderBrowser.renderProgress(prog, it.path);
                File file = new File(it.path);
                if (!FileStatCache.of(file).exists) { prog.setText("待定位"); prog.setVisibility(VISIBLE); }
                else ShelfText.bindGridSize(prog, file);
                // 「新」角标（1.22.0）
                Ui.bindNewBadge(cell.findViewById(R.id.badge_new), file);

                // 多选态：描边 + 勾
                boolean on = selecting && selected.contains(it.path);
                if (Palette.isLiquid(ctx)) Ui.shelfCard(cell, on, 14);
                else cell.setBackground(Ui.touch(ctx, on ? Palette.selRowBg(ctx) : Palette.cardBg(ctx),
                        Palette.press(ctx), 12));

                final String path = it.path;
                final ImageView2 coverView = cover;
                coverView.setTag(path);

                // 封面宽度：三列 = (屏宽 - 左右 padding - 两个间隔) / 3
                int vw = ctx.getResources().getDisplayMetrics().widthPixels;
                int cw = (vw - dp(20) - dp(16)) / 3;

                Bitmap hit = ThumbLoader.peek(path, (int) (cw * 1.5f));
                if (hit != null) {
                    coverView.setImageBitmap(hit);
                } else {
                    coverView.setImageResource(R.drawable.ic_doc);
                    coverView.setColorFilter(Palette.iconPlaceholder(ctx));
                    coverView.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
                    if (FileStatCache.of(path).isFile) ThumbLoader.load(path, (int) (cw * 1.5f), (p, bm) -> {
                        if (bm == null || !path.equals(coverView.getTag())) return;
                        coverView.clearColorFilter();
                        coverView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                        coverView.setImageBitmap(bm);
                    });
                }
                return cell;
            }
        }
    }

    /** 小包装：直接用 ImageView 但保留引用方便 setId */
    static class ImageView2 extends android.widget.ImageView {
        ImageView2(Context c) { super(c); }
    }

    static class Item {
        final String path;
        Item(String p) { path = p; }
    }

    /**
     * 一行书架的整行无障碍描述（1.24.18）。
     *
     * <p>为什么需要：列表行是三个子控件拼的（封面 + 书名 + 副标题），
     * 不设 contentDescription 时 TalkBack 会逐个念，读成「图片、书名、53.6 KB、
     * 2026-11-20、已读」这种没有结构的碎片。给它一个整句，读起来是
     * 「01-阅读器入门.pdf，53.6 KB，已读，已选中」。
     *
     * <p>多选态下要把「已选中 / 未选中」念出来，否则盲操作完全不知道自己选了什么。
     *
     * @param sub 已经渲染好的副标题文本（直接取 TextView 的文本，
     *            免得把 subTitle() 那套「按设置取不同副信息」的逻辑复制一份）
     */
    static String rtsRowDesc(Item it, CharSequence sub, boolean checked, boolean selecting) {
        // 实现挪进 Util.rowDesc（1.24.18）：三个书架共用一套口径，
        // 且那段是纯字符串逻辑，放 Util 里才能在 PC 上直接测。
        return Util.rowDesc(Util.displayName(it.path), sub, checked, selecting);
    }

    // ================= 记录维护（静态，供外部调用）=================
    //
    // ⚠️ 这些方法一律走 Prefs.splitPathList / joinPathList，不要自己
    // raw.split("\u0001") + 手拼：存进去的路径做过转义（U+0001 / 反斜杠），
    // 自己拆会漏还原，含这些字符的路径会被劈坏或匹配不上
    // （见 Prefs.escSep 的注释——实测 Android 允许文件名含 U+0001）。

    static void removeRecord(String path) {
        List<String> list = Prefs.splitPathList(Prefs.getRecentRaw());
        list.remove(path);
        Prefs.setRecentRaw(Prefs.joinPathList(list));
    }

    /** 批量删除「最近」记录（只动记录，不碰本地文件） */
    static int removeRecentRecords(Collection<String> paths) {
        Set<String> del = new HashSet<>(paths);
        List<String> list = Prefs.splitPathList(Prefs.getRecentRaw());
        int removed = 0;
        java.util.Iterator<String> it = list.iterator();
        while (it.hasNext()) {
            if (del.contains(it.next())) { it.remove(); removed++; }
        }
        Prefs.setRecentRaw(Prefs.joinPathList(list));
        return removed;
    }

    static void pushRecent(String path) {
        // 书架只收 PDF（1.16.0 起漫画分栏；1.21.2 起图片文件夹也不能混进来）
        if (path == null || !Util.isPdfName(path)) return;
        List<String> list = Prefs.splitPathList(Prefs.getRecentRaw());
        list.remove(path);                     // 已存在就提到最前
        list.add(0, path);
        int max = Prefs.getRecentCount();
        // ⚠️ 保留 max 条（原来是 `if (n++ >= max) break;`，后置自增导致
        // 实际留 max+1 条，设「50 条」会显示 51）
        while (list.size() > max) list.remove(list.size() - 1);
        Prefs.setRecentRaw(Prefs.joinPathList(list));
        Prefs.setOpenTime(path, System.currentTimeMillis());   // 供「按最近阅读」排序
    }
    int workspaceTab() { return ShelfSwipeOrder.tab(pager.getCurrentItem()); }
    void selectWorkspaceTab(int tab) { select(tab); }

}
