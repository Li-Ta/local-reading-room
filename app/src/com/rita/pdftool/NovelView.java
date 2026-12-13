package com.rita.pdftool;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 小说页：浏览、打开、管理本地 txt / epub，不掺 PDF 与漫画。
 *
 * <p>「最近」按阅读状态筛选；「全部」按文件夹浏览，也可跨目录搜索书名。
 * 「全部」支持列表与三列网格，小说封面使用文字标记。
 */
public class NovelView extends NovelBase implements RecentShelfChrome.Source {

    private static final String CACHE_KIND = "novel";
    static final int MODE_RECENT = 0;
    /** 收藏（1.24.19）：扁平列表，数据源为收藏记录。 */
    static final int MODE_FAV = 1;
    static final int MODE_ALL = 2;
    private static final String[] MODE_LABEL = {"最近", "收藏", "书库"};

    /** 进程内缓存（与漫画页一样：只读快照，换列表就整份替换） */
    private static List<File> cache = null;
    private static long cacheTime = 0;

    static void dropRootCache() {
        cache = null;
        cacheTime = 0;
    }

    static void invalidateScan(Context context) {
        cacheTime = 0;
        ScanCache.clear(context, CACHE_KIND);
    }

    private static boolean scanning = false;
    private boolean deleting;
    private static boolean scanAgain;
    /**
     * 正在跑的这次扫描是不是「后台核对」（1.24.19，与 ComicView 同一套做法）。
     *
     * <p>静态：{@code scanning} 本来静态（两页共用一次扫描），静默与否必须跟着走。
     * 见 {@link #startScan(boolean, boolean)} 的注释。
     */
    private static boolean scanSilent = false;
    /** 常驻的页面实例（两页各一份视图），扫描结束要互相通知 */
    private static final List<java.lang.ref.WeakReference<NovelView>> LIVE = new ArrayList<>();

    // 下标与 Prefs.NOVEL_SORT_* 的持久化编号一致。
    private static final String[] SORT_LABEL = {"名称", "时间", "格式"};

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TextView headerLeft;
    private final ResumeCard resumeCard;
    private final TextView sortBtn;
    private final TextView selBtn;
    private final LinearLayout recentHeader;
    private final Runnable refreshChrome;
    private final int[] filterCounts = new int[3];
    private final LinearLayout normalBar;
    private final LibraryToolbar toolbar;
    private final GridView grid;
    private boolean gridMode;
    private final LinearLayout selBar;
    private final TextView selCount;
    private final TextView selDel;
    /** 多选栏的「收藏 / 取消收藏」（1.24.19） */
    private final TextView selFav;
    private final ShelfFolderBar backBar;
    private final TextView stateTitle;
    private final TextView stateSub;
    private final TextView stateAction;
    private final View stateBox;
    private final MissingShelfGroup missingGroup;
    private final ListView list;
    private final NovelAdapter adapter = new NovelAdapter(false);
    private final NovelAdapter gridAdapter = new NovelAdapter(true);
    private final List<File> data = new ArrayList<>();
    /** 「全部」当前层的文件夹（与 PDF / 漫画同一套 {@link PdfGrouping}） */
    private final List<PdfGrouping.Group> folders = new ArrayList<>();
    /** 依次进入的层级（空 = 库根这一层） */
    private final List<PdfGrouping.Group> path = new ArrayList<>();
    private List<PdfGrouping.Group> entries = new ArrayList<>();
    private File libRoot;
    private String searchQuery = "";
    private int statusFilter = LibraryToolbar.STATUS_ALL;
    private ShelfAnchor returnAnchor;
    private ShelfAnchor pendingScroll;
    private final LibrarySearch searchIndex = new LibrarySearch();

    private int sortMode;
    private final int mode;
    private final int recentFilter;
    private boolean selecting = false;
    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private String lastProgress = "";
    /** 上次重建时 {@link Prefs#progressVersion()} 的值 */
    private int seenProgressSeq = -1;
    /** 上次重建「最近」时用的原始串 */
    private String renderedRecentRaw;
    /** 上次重画收藏页时的原始串（1.24.19，与 renderedRecentRaw 同一套判据） */
    private String renderedFavRaw;

    private final Runnable openLibrary;

    NovelView(Context c, int fixedMode, int recentFilter, Runnable refreshChrome, Runnable openLibrary) {
        super(c);
        this.openLibrary = openLibrary;
        this.ctx = c;
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.canvasBg(c));
        sortMode = Prefs.getNovelSort();
        mode = fixedMode;
        this.recentFilter = recentFilter;
        this.refreshChrome = refreshChrome;
        LIVE.add(new java.lang.ref.WeakReference<>(this));

        boolean all = mode == MODE_ALL;
        gridMode = all && Prefs.isNovelAllGrid();
        headerLeft = Ui.text(c, "正在准备…", 14, Palette.textSub(c));
        sortBtn = Ui.text(c, "", 14, Palette.primary(c));
        LibraryToolbar.bindSort(sortBtn, SORT_LABEL, () -> sortMode, which -> {
            sortMode = which;
            Prefs.setNovelSort(which);
            rebuild();
        });
        selBtn = Ui.text(c, "多选", 14, Palette.primary(c));
        selBtn.setPadding(Ui.dp(c, 9), Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6));
        selBtn.setOnClickListener(v -> { if (!selecting) enterSelection(null); });
        if (all) {
            TextView layout = Ui.text(c, "", 18, Palette.primary(c));
            LibraryToolbar.updateLayoutButton(layout, gridMode);
            PageMotion.click(layout, v -> toggleLayout(layout));
            toolbar = new LibraryToolbar(c, this, headerLeft, sortBtn, layout, selBtn, this::search);
            toolbar.addStatusFilter(() -> statusFilter, s -> {
                statusFilter = s;
                rebuild();
            });
            normalBar = toolbar;
            resumeCard = null;
        } else {
            toolbar = null;
            normalBar = new LinearLayout(c);
            normalBar.setGravity(Gravity.CENTER_VERTICAL);
            normalBar.setPadding(mode == MODE_RECENT ? 0 : Ui.dp(c, 18), 0, Ui.dp(c, 14), 0);
            headerLeft.setSingleLine(true);
            if (mode == MODE_RECENT) headerLeft.setPaddingRelative(Ui.dp(c, 18), 0, 0, 0);
            headerLeft.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            normalBar.addView(headerLeft, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            if (mode == MODE_RECENT) {
                resumeCard = ResumeCard.addTo(normalBar, Prefs.SCOPE_NOVEL, this::open);
            } else resumeCard = null;
            normalBar.addView(selBtn);
            sortBtn.setVisibility(View.GONE);
        }
        // ⚠️ 只有「最近」用共用筛选条；收藏页自己挂顶栏，否则页首会留一条空白（1.24.19）
        recentHeader = mode == MODE_RECENT ? new LinearLayout(c) : null;
        if (recentHeader != null) {
            recentHeader.setOrientation(VERTICAL);
            recentHeader.addView(normalBar, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 44)));
            setPadding(0, RecentShelfChrome.heightPx(c), 0, 0);
        } else addView(normalBar, LibraryToolbar.rowParams(c));

        // ---- 多选栏 ----
        selBar = new LinearLayout(c);
        selBar.setOrientation(HORIZONTAL);
        selBar.setGravity(Gravity.CENTER_VERTICAL);
        selBar.setPadding(Ui.dp(c, 18), 0, Ui.dp(c, 8), 0);
        selBar.setVisibility(View.GONE);
        selCount = Ui.text(c, "已选 0", 13.5f, Palette.textMain(c));
        selBar.addView(selCount, new LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        selBar.addView(selAction("全选", v -> {
            selected.clear();
            for (File f : data) selected.add(f.getAbsolutePath());
            for (PdfGrouping.Group folder : folders) {
                for (File f : folder.files) selected.add(f.getAbsolutePath());
            }
            updateSelectionUi();
        }));
        selFav = selAction("收藏", v -> onFavAction());
        selBar.addView(selFav);
        selDel = selAction("删除", v -> onDeleteAction());
        selBar.addView(selDel);
        selBar.addView(selAction("取消", v -> exitSelection()));
        if (recentHeader != null) recentHeader.addView(selBar, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 44)));
        else addView(selBar, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 40)));

        backBar = new ShelfFolderBar(c, this::onBack);
        addView(backBar, new LayoutParams(-1, -2));

        // ---- 列表 / 状态 ----
        FrameLayout body = new FrameLayout(c);
        list = new ListView(c);
        // 底部让出玻璃导航条，否则最后一条滚不出来
        list.setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20),
                Ui.dp(c, 10) + Glass.navInsetPx(c));
        list.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        // 分隔线 1dp（1.24.18）：两页都是卡片行了，跟 PDF 用同一条
        list.setDividerHeight(Ui.dp(c, 10));
        list.setClipToPadding(false);
        list.setBackgroundColor(Palette.canvasBg(c));
        list.setAdapter(adapter);
        ThumbLoader.attachScrollPause(list);
        body.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        grid = all ? new GridView(c) : null;
        if (grid != null) {
            grid.setNumColumns(3);
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(Ui.dp(c, 10));
            grid.setVerticalSpacing(Ui.dp(c, 12));
            grid.setPadding(Ui.dp(c, 16), Ui.dp(c, 8), Ui.dp(c, 16), Ui.dp(c, 14) + Glass.navInsetPx(c));
            grid.setClipToPadding(false);
            grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
            grid.setAdapter(gridAdapter);
            ThumbLoader.attachScrollPause(grid);
            body.addView(grid, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(Ui.dp(c, 32), Ui.dp(c, 24), Ui.dp(c, 32), Ui.dp(c, 48));
        stateTitle = Ui.text(c, "", 17, Palette.textMain(c));
        stateTitle.setGravity(Gravity.CENTER);
        stateSub = Ui.text(c, "", 13, Palette.textSub(c));
        stateSub.setGravity(Gravity.CENTER);
        stateSub.setPadding(0, Ui.dp(c, 8), 0, 0);
        stateSub.setLineSpacing(0, 1.25f);
        stateAction = Ui.text(c, "", 14, Palette.onPrimary(c));
        stateAction.setGravity(Gravity.CENTER);
        stateAction.setPadding(Ui.dp(c, 20), Ui.dp(c, 9), Ui.dp(c, 20), Ui.dp(c, 9));
        stateAction.setMinHeight(Ui.dp(c, 48));
        stateAction.setBackground(Ui.touch(c, Palette.primary(c), Palette.press(c), 22));
        stateAction.setClickable(true);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.topMargin = Ui.dp(c, 18);
        box.addView(stateTitle);
        box.addView(stateSub);
        box.addView(stateAction, ap);
        stateBox = box;
        body.addView(stateBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        missingGroup = mode == MODE_FAV ? new MissingShelfGroup(c, () -> {
            exitSelection();
            rebuild();
        }) : null;
        if (missingGroup != null) addView(missingGroup, new LayoutParams(-1, -2));
        addView(body, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        showLoading("正在准备…", "");
    }

    private TextView selAction(String label, View.OnClickListener l) {
        TextView tv = Ui.text(ctx, label, 12.5f, Palette.accent(ctx));
        tv.setPadding(Ui.dp(ctx, 9), Ui.dp(ctx, 8), Ui.dp(ctx, 9), Ui.dp(ctx, 8));
        tv.setClickable(true);
        tv.setOnClickListener(l);
        return tv;
    }

    // ============================================================
    //  生命周期
    // ============================================================

    private boolean favoritesChanged() {
        if (mode == MODE_FAV) {
            // 收藏页在集合或进度变化时重画：在别处收藏/取消后切过来不能还停着旧列表
            return seenProgressSeq != Prefs.progressVersion()
                    || !Prefs.getFavRaw(Prefs.FAV_SCOPE_NOVEL).equals(renderedFavRaw);
        }
        return false;
    }

    @Override
    public void refreshIfStale() {
        if (mode == MODE_RECENT || mode == MODE_FAV) { reloadViewPrefs(); return; }
        if (cache != null && seenProgressSeq != Prefs.progressVersion()) apply();
        if (scanning) return;
        if (!hasPermission()) {
            showState("需要存储权限", "小说页需要读取本地文件才能扫描。", "去授权",
                    () -> Util.requestScanPermission(ctx));
            return;
        }
        if (cache == null) {
            // 真的没有任何数据：该显示扫描态，不然是空白页。
            startScan(false, false);
            return;
        }
        List<File> snapshot = cache;
        ScanCache.checkExistingFiles(Prefs.SCOPE_NOVEL, snapshot, ui, remaining -> {
            if (!isAttachedToWindow() || cache != snapshot) return;
            if (pendingScroll == null) pendingScroll = ShelfAnchor.capture(shelfList(), null);
            cache = remaining;
            apply();
        });
        boolean old = System.currentTimeMillis() - cacheTime > ScanCache.FRESH_MS;
        // ⚠️ 这条就是「切回本页」的路径（1.24.19）：列表已经显示着，必须静默。
        if (old || cache.isEmpty()) startScan(false, true);
    }

    @Override
    public void onPermissionResult() {
        if (mode == MODE_RECENT || mode == MODE_FAV) { rebuild(); return; }
        if (hasPermission()) startScan(true, false);
        else showState("需要存储权限", "小说页需要读取本地文件才能扫描。", "去授权",
                () -> Util.requestScanPermission(ctx));
    }

    private boolean checkMovedAfterScan;

    void refreshAndFindMoved() {
        checkMovedAfterScan = true;
        rescanNow();
    }

    @Override
    public void rescanNow() {
        // 用户主动点「刷新」：可以接受一屏「正在扫描」。
        startScan(true, false);
    }

    /** 返回键：选择态先退出；文件夹页先回上级。 */
    @Override
    public boolean onBack() {
        if (selecting) {
            exitSelection();
            return true;
        }
        if (mode == MODE_ALL && !path.isEmpty()) {
            goUp();
            return true;
        }
        if (toolbar != null && toolbar.hasInput()) {
            toolbar.clearSearch();
            return true;
        }
        if (toolbar != null && statusFilter != LibraryToolbar.STATUS_ALL) {
            toolbar.resetStatusFilter();
            return true;
        }
        return false;
    }

    public boolean exitSelection() {
        if (!selecting) return false;
        selecting = false;
        selected.clear();
        normalBar.setVisibility(View.VISIBLE);
        selBar.setVisibility(View.GONE);
        if (mode == MODE_RECENT) refreshChrome.run();
        notifyBooks();
        return true;
    }

    /** 另一页改过排序之后，切过来同步一次（两页共用 Prefs） */
    void reloadViewPrefs() {
        int sort = Prefs.getNovelSort();
        // 「最近」也要核对文件在系统文件管理器中被移动或还原的情况。
        if (mode != MODE_RECENT && sort == sortMode && !favoritesChanged()) return;
        sortMode = sort;
        sortBtn.setText("排序：" + SORT_LABEL[sortMode]);
        rebuild();
    }

    // ============================================================
    //  数据
    // ============================================================

    private List<File> sourceList() {
        List<File> out = new ArrayList<>();
        if (mode == MODE_ALL) {
            if (cache != null) out.addAll(cache);
            return out;
        }
        // 收藏页的数据源是收藏集合（1.24.19），不是最近列表：
        // 一本书被移出最近，收藏还在；反过来收藏也不把书塞进最近。
        List<String> raw = Prefs.splitPathList(mode == MODE_FAV
                ? Prefs.getFavRaw(Prefs.FAV_SCOPE_NOVEL)
                : Prefs.getNovelRecentRaw());
        for (String p : raw) {
            if (p == null || p.isEmpty() || Prefs.isTransientPath(p) || Prefs.isExcluded(p, Prefs.SCOPE_NOVEL)) continue;
            File f = new File(p);
            if (Util.isNovelName(p) && (f.isFile() || (mode == MODE_FAV && !f.exists()))) out.add(f);
        }
        return out;
    }

    @Override public View recentHeader() { return recentHeader; }
    @Override public int[] recentCounts() { return filterCounts; }
    @Override public boolean showRecentFilters() { return !selecting; }

    private List<File> applyRecentFilter(List<File> all) {
        int reading = 0, finished = 0;
        List<File> out = new ArrayList<>();
        int sel = recentFilter;
        for (File f : all) {
            Prefs.NovelPosition progress = Prefs.getNovelPosition(f.getAbsolutePath());
            boolean done = progress != null && progress.finished;
            if (done) finished++; else reading++;
            if (sel == Prefs.RECENT_ALL || (sel == Prefs.RECENT_FINISHED) == done) out.add(f);
        }
        filterCounts[Prefs.RECENT_READING] = reading;
        filterCounts[Prefs.RECENT_FINISHED] = finished;
        filterCounts[Prefs.RECENT_ALL] = all.size();
        refreshChrome.run();
        return out;
    }

    void restoreAfterReading() {
        if (returnAnchor == null) return;
        pendingScroll = returnAnchor;
        returnAnchor = null;
        restoreShelfScroll();
    }

    private android.widget.AbsListView shelfList() { return gridMode ? grid : list; }

    private void restoreShelfScroll() {
        if (pendingScroll != null && pendingScroll.restore(shelfList())) pendingScroll = null;
    }

    private void rebuild() {
        if (cache == null && mode == MODE_ALL) return;
        seenProgressSeq = Prefs.progressVersion();
        if (mode == MODE_RECENT) renderedRecentRaw = Prefs.getNovelRecentRaw();
        if (mode == MODE_FAV) renderedFavRaw = Prefs.getFavRaw(Prefs.FAV_SCOPE_NOVEL);
        boolean folderMode = mode == MODE_ALL;
        boolean searching = folderMode && !searchQuery.isEmpty();
        boolean filtering = folderMode && statusFilter != LibraryToolbar.STATUS_ALL;
        List<File> src = (searching || filtering) ? cache : sourceList();
        if (mode == MODE_RECENT) src = applyRecentFilter(src);
        data.clear();
        folders.clear();
        if (searching || filtering) {
            if (searching) {
                data.addAll(searchIndex.find(cache, sortMode, src,
                        files -> files.sort(NovelSort.comparator(sortMode)), searchQuery));
            } else {
                data.addAll(src);
                data.sort(NovelSort.comparator(sortMode));
            }
            if (!path.isEmpty()) {
                String directory = path.get(path.size() - 1).path;
                data.removeIf(file -> !LibrarySearch.isWithin(file, directory));
            }
            if (filtering) {
                data.removeIf(file -> !LibraryToolbar.matchesNovel(
                        Prefs.getNovelPosition(file.getAbsolutePath()), statusFilter));
            }
        } else if (folderMode) {
            buildFolderLevel(src);
        } else {
            data.addAll(src);
            // 「最近」保留打开顺序，「格式」仅用于书库（收藏仍可按名称或时间排序）。
            if (mode == MODE_FAV) {
                int favoriteSort = sortMode == Prefs.NOVEL_SORT_FORMAT ? Prefs.NOVEL_SORT_NAME : sortMode;
                data.sort(NovelSort.comparator(favoriteSort));
                List<File> displayed = missingGroup.arrange(data, File::getAbsolutePath);
                data.clear();
                data.addAll(displayed);
            }
        }

        backBar.show(folderMode && !path.isEmpty() ? crumb() : null);

        if ((searching || filtering) && data.isEmpty()) {
            headerLeft.setText((searching ? "找到 " : "筛选 ") + "0 本");
            sortBtn.setVisibility(View.VISIBLE);
            showState("没有匹配的小说", searching ? "换个书名关键词试试。" : "该阅读状态下没有小说。", "清除筛选", () -> {
                if (toolbar != null) {
                    toolbar.clearSearch();
                    toolbar.resetStatusFilter();
                }
            });
            notifyBooks();
            return;
        }
        if (src.isEmpty()) {
            headerLeft.setText(mode == MODE_ALL ? MODE_LABEL[mode] + " 0 本"
                    : mode == MODE_FAV ? "收藏 0 本"
                    : "最近 " + filterCounts[Prefs.RECENT_ALL] + " 条");
            if (resumeCard != null) resumeCard.bind(headerLeft, renderedRecentRaw, false, true);
            sortBtn.setVisibility(folderMode ? View.VISIBLE : View.GONE);
            selBtn.setVisibility(View.GONE);
            selBtn.setEnabled(false);
            if (mode == MODE_FAV) {
                showState("还没有收藏的小说", "阅读时点右上角星标，即可收藏。",
                        "去书库", openLibrary);
            } else if (mode == MODE_ALL) {
                showState("没有找到小说",
                        Util.scanEmptyHint(Prefs.SCOPE_NOVEL, "把 .txt 或 .epub 放到手机里，这里就会列出来。"),
                        "重新扫描", () -> startScan(true, false));
            } else if (filterCounts[Prefs.RECENT_ALL] > 0 && recentFilter != Prefs.RECENT_ALL) {
                // 筛到「已读」或「在读」而结果为空，但总记录非空时引导切回「全部记录」
                String who = recentFilter == Prefs.RECENT_FINISHED ? "读完的" : "在读的";
                showState("没有" + who + "小说",
                        "点上方「全部记录」查看全部最近记录。", null, null);
            } else {
                showState("还没有最近阅读", "打开过的小说会出现在这里。", "去书库", openLibrary);
            }
            notifyBooks();
            return;
        }

        stateBox.setVisibility(View.GONE);
        syncViewMode();
        selBtn.setEnabled(!data.isEmpty() || !folders.isEmpty());
        selBtn.setVisibility(mode == MODE_RECENT || selBtn.isEnabled() ? View.VISIBLE : View.GONE);
        sortBtn.setVisibility(folderMode ? View.VISIBLE : View.GONE);
        int books = data.size();
        for (PdfGrouping.Group folder : folders) books += folder.files.size();
        headerLeft.setText(searching ? "找到 " + books + " 本"
                : folderMode ? MODE_LABEL[mode] + " " + books + " 本"
                : mode == MODE_FAV ? "收藏 " + src.size() + " 本"
                : "最近 " + filterCounts[Prefs.RECENT_ALL] + " 条");
        if (resumeCard != null) {
            String pin = Prefs.resumePin(Prefs.SCOPE_NOVEL);
            boolean redundant = data.size() <= 1
                    && (pin.isEmpty() || (data.size() == 1 && pin.equals(data.get(0).getAbsolutePath())));
            resumeCard.bind(headerLeft, renderedRecentRaw, false, redundant);
        }
        notifyBooks();
        restoreShelfScroll();
    }

    private boolean autoEnteredRoot;

    private void buildFolderLevel(List<File> src) {
        libRoot = PdfGrouping.scanDisplayRoot(src, Prefs.scanRoot(Prefs.SCOPE_NOVEL),
                new File(Util.canonicalPath(android.os.Environment.getExternalStorageDirectory().getAbsolutePath())));
        entries = PdfGrouping.build(src, libRoot, true);
        sanitizePath();
        if (path.isEmpty()) {
            folders.addAll(PdfGrouping.rootFolders(entries, libRoot));
            if (folders.isEmpty() && entries.size() == 1) {
                data.addAll(entries.get(0).files);
            }
            liftLoose(libRoot, data);
            if (!autoEnteredRoot && folders.size() == 1 && data.isEmpty()) {
                autoEnteredRoot = true;
                while (folders.size() == 1 && data.isEmpty()) {
                    PdfGrouping.Group only = folders.get(0);
                    path.add(only);
                    folders.clear();
                    folders.addAll(PdfGrouping.foldersInside(only));
                    liftLoose(new File(only.path), data);
                    if (folders.isEmpty() && data.isEmpty()) data.addAll(only.files);
                }
            }
        } else {
            PdfGrouping.Group cur = path.get(path.size() - 1);
            folders.addAll(PdfGrouping.foldersInside(cur));
            liftLoose(new File(cur.path), data);
            if (folders.isEmpty() && data.isEmpty()) data.addAll(cur.files);
        }
        data.sort(NovelSort.comparator(sortMode));
    }

    /** 把「本目录文件」那张卡拆掉，文件直接铺到列表里（与漫画页同一做法） */
    private void liftLoose(File dir, List<File> into) {
        if (dir == null) return;
        String p = dir.getAbsolutePath();
        for (java.util.Iterator<PdfGrouping.Group> it = folders.iterator(); it.hasNext(); ) {
            PdfGrouping.Group g = it.next();
            if (p.equals(g.path)) {
                into.addAll(g.files);
                it.remove();
            }
        }
    }

    /** 用刚扫出来的树对齐 {@link #path}（Group 是快照，删过书就会过期） */
    private void sanitizePath() {
        if (path.isEmpty()) return;
        List<PdfGrouping.Group> level = PdfGrouping.rootFolders(entries, libRoot);
        List<PdfGrouping.Group> keep = new ArrayList<>();
        for (PdfGrouping.Group want : path) {
            PdfGrouping.Group found = null;
            for (PdfGrouping.Group g : level) {
                if (g.path != null && g.path.equals(want.path)) { found = g; break; }
            }
            if (found == null) break;
            keep.add(found);
            level = PdfGrouping.foldersInside(found);
        }
        path.clear();
        path.addAll(keep);
    }

    private void excludeFolder(PdfGrouping.Group folder) {
        if (folder.path == null || folder.path.isEmpty()
                || new File(folder.path).equals(Environment.getExternalStorageDirectory())) return;
        AppDialogs.builder(ctx).setTitle("排除小说文件夹？")
                .setMessage(folder.title + "\n\n仅从小说书架隐藏，不删除文件。可以在「更多 → 书库与扫描 → 小说排除文件夹」恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("排除", (dialog, which) -> {
                    String directory = folder.path;
                    Prefs.addExcluded(directory, Prefs.SCOPE_NOVEL);
                    if (cache != null) {
                        List<File> keep = new ArrayList<>(cache);
                        keep.removeIf(file -> Prefs.isExcluded(file.getAbsolutePath(), Prefs.SCOPE_NOVEL));
                        cache = java.util.Collections.unmodifiableList(keep);
                        ScanCache.saveAsync(ctx.getApplicationContext(), CACHE_KIND, keep);
                    }
                    rebuild();
                    broadcast();
                    rescanNow();
                    if (ctx instanceof MainActivity) ((MainActivity) ctx).showUndo("已排除「" + folder.title + "」", () -> {
                        Prefs.removeExcluded(directory, Prefs.SCOPE_NOVEL);
                        rescanNow();
                    });
                }).show();
    }

    private void enterFolder(PdfGrouping.Group g) {
        pendingScroll = null;
        if (g == null) return;
        path.add(g);
        rebuild();
        scrollToStart();
    }

    private void search(String query) {
        if (query.equals(searchQuery)) return;
        pendingScroll = null;
        searchQuery = query;
        rebuild();
        scrollToStart();
    }

    void finishSearchEditing() {
        if (toolbar != null) toolbar.finishEditing();
    }

    private void toggleLayout(TextView button) {
        int anchor = gridMode ? grid.getFirstVisiblePosition() : list.getFirstVisiblePosition();
        gridMode = !gridMode;
        Prefs.setNovelAllGrid(gridMode);
        LibraryToolbar.updateLayoutButton(button, gridMode);
        syncViewMode();
        if (gridMode) grid.setSelection(anchor);
        else list.setSelection(anchor);
    }

    private void syncViewMode() {
        boolean showing = stateBox.getVisibility() != View.VISIBLE;
        list.setVisibility(showing && !gridMode ? View.VISIBLE : View.GONE);
        if (grid != null) grid.setVisibility(showing && gridMode ? View.VISIBLE : View.GONE);
    }

    private void scrollToStart() {
        if (gridMode) grid.setSelection(0);
        else list.setSelection(0);
    }

    private void notifyBooks() {
        adapter.notifyDataSetChanged();
        if (grid != null) gridAdapter.notifyDataSetChanged();
    }

    private void goUp() {
        if (path.isEmpty()) return;
        PdfGrouping.Group left = path.remove(path.size() - 1);
        searchQuery = "";
        toolbar.clearSearch();
        rebuild();
        ShelfAnchor.folder(left.path).restore(shelfList());
    }

    private String crumb() {
        StringBuilder sb = new StringBuilder("书库");
        for (PdfGrouping.Group g : path) {
            if (g.title != null && !g.title.isEmpty()) sb.append(" / ").append(g.title);
        }
        return sb.toString();
    }

    // ============================================================
    //  扫描
    // ============================================================

    private boolean restartScanIfRequested() {
        if (!scanAgain) return false;
        scanAgain = false;
        if (!isAttachedToWindow()) return false;
        startScan(true, false);
        return true;
    }

    /**
     * 扫描入口。
     *
     * @param force  true = 真的要扫（点刷新、删除之后、授权回来）
     * @param silent true = 后台核对：**列表已经显示着就别把它摘掉**，扫完直接换数据。
     *
     * <p>⚠️ 为什么必须有 silent（1.24.19）：原来这里无条件 {@code showLoading}，
     * 它把 list/grid 一起 {@code setVisibility(INVISIBLE)}、换成「正在扫描小说…」。
     * 而切回本页时 {@link #refreshIfStale()} 只要缓存过了 {@code ScanCache.FRESH_MS}
     * （60 秒）就会扫一次 —— 于是「在 PDF 里看久一点，再点小说」看到整页被摘掉、
     * 再贴回的一下白闪。数据一条没变，只是被遮住了。
     * 首页与漫画页早就这么做（{@code startScan(force, silent)}），小说页这次跟上。
     */
    private void startScan(boolean force, boolean silent) {
        if (scanning) {
            if (force) scanAgain = true;
            return;
        }
        if (!hasPermission()) {
            showState("需要存储权限", "小说页需要读取本地文件才能扫描。", "去授权",
                    () -> Util.requestScanPermission(ctx));
            return;
        }
        scanning = true;
        scanSilent = silent;
        if (!silent) showLoading("正在扫描小说…", "");
        lastProgress = "";
        final long begin = System.currentTimeMillis();
        final int epoch = ScanCache.rootEpoch(Prefs.SCOPE_NOVEL);
        new Thread(() -> {
            List<File> found;
            final Util.ScanProgress cb = new Util.ScanProgress() {
                @Override public void onProgress(int files, int dirs, String currentDir) {
                    // 静默核对不刷这行字（见 ComicView 同处的注释）。
                    if (silent) return;
                    final String msg = "已找到 " + files + " 本 · " + shortDir(currentDir);
                    if (msg.equals(lastProgress)) return;
                    lastProgress = msg;
                    ui.post(() -> stateSub.setText(msg));
                }
                @Override public boolean cancelled() {
                    return !NovelView.this.isAttachedToWindow() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_NOVEL);
                }
            };
            try {
                found = Util.scanNovel(Util.SCAN_MAX_DEPTH, Util.SCAN_MAX_COUNT, cb);
            } catch (Throwable t) {
                final String m = String.valueOf(t);
                ui.post(() -> {
                    scanning = false;
                    scanSilent = false;
                    if (restartScanIfRequested() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_NOVEL)) return;
                    // 静默核对失败不能把已显示的列表换成一屏错误（用户什么都没点）
                    if (silent) {
                        if (Debug.ON) Debug.log("novelScan(silent) 失败: " + m);
                        return;
                    }
                    showState("扫描失败", m, "重试", () -> startScan(true, false));
                });
                return;
            }
            final boolean cancelled = Util.wasCancelled(cb);
            final List<File> result = found;
            if (!cancelled && epoch == ScanCache.rootEpoch(Prefs.SCOPE_NOVEL)) {
                FileStatCache.warm(result);
                try { ScanCache.save(ctx.getApplicationContext(), CACHE_KIND, result); }
                catch (Throwable ignored) { }
            }
            ui.post(() -> {
                scanning = false;
                scanSilent = false;
                if (restartScanIfRequested() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_NOVEL)) return;
                if (cancelled) return;   // 半截结果不落盘、不展示
                cache = java.util.Collections.unmodifiableList(new ArrayList<>(result));
                cacheTime = System.currentTimeMillis();
                if (!isAttachedToWindow()) return;
                apply();
                broadcast();
                if (checkMovedAfterScan) {
                    checkMovedAfterScan = false;
                    if (ctx instanceof MainActivity) ((MainActivity) ctx).offerMovedBooks(Prefs.SCOPE_NOVEL, result);
                }
                if (Debug.ON) Debug.log("novelScan: " + result.size() + " 本，用时 "
                        + (cacheTime - begin) + "ms");
            });
        }, "novel-scan").start();
    }

    private void loadDiskThenScan() {
        final int epoch = ScanCache.rootEpoch(Prefs.SCOPE_NOVEL);
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            ScanCache.Snapshot snap = null;
            try { snap = ScanCache.load(app, CACHE_KIND); } catch (Throwable ignored) { }
            if (snap != null) FileStatCache.warm(snap.files);
            final ScanCache.Snapshot s = snap;
            ui.post(() -> {
                if (epoch != ScanCache.rootEpoch(Prefs.SCOPE_NOVEL) || scanning || cache != null) return;
                if (s != null) {
                    cache = new ArrayList<>(s.files);
                    cache.removeIf(f -> Prefs.isExcluded(f.getAbsolutePath(), Prefs.SCOPE_NOVEL));
                    cacheTime = s.scanTime;
                    apply();
                    broadcast();
                    if (!s.stale && System.currentTimeMillis() - s.scanTime < ScanCache.FRESH_MS) {
                        return;
                    }
                }
                startScan(false, true);   // 列表刚由磁盘快照贴上，后台核对不打扰
            });
        }, "novel-cache").start();
    }

    private void apply() {
        rebuild();
    }

    /** 扫描结束通知另一页（两页常驻，各自有 cache 快照） */
    private void broadcast() {
        for (java.util.Iterator<java.lang.ref.WeakReference<NovelView>> it = LIVE.iterator();
             it.hasNext(); ) {
            NovelView v = it.next().get();
            if (v == null) { it.remove(); continue; }
            if (v != this) v.ui.post(v::rebuild);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // 最近与收藏都是纯 Prefs 驱动的页，进页直接画；只有「全部」依赖扫描结果。
        if (mode == MODE_RECENT || mode == MODE_FAV) rebuild();
        else if (cache != null) { apply(); refreshIfStale(); }
        else loadDiskThenScan();
    }

    private boolean hasPermission() {
        return Util.hasAllFiles(ctx);
    }

    private static String shortDir(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(i + 1) : path;
    }

    /** 由阅读器在打开成功后调用；临时副本退出即删除，不留死链。 */
    static void pushRecent(String path) {
        if (path == null || path.isEmpty() || Prefs.isTransientPath(path)) return;
        List<String> list = Prefs.splitPathList(Prefs.getNovelRecentRaw());
        list.remove(path);
        list.add(0, path);
        int max = Prefs.getRecentCount();
        while (list.size() > max) list.remove(list.size() - 1);
        Prefs.setNovelRecentRaw(Prefs.joinPathList(list));
    }

    // ============================================================
    //  状态显示
    // ============================================================

    private void showLoading(String title, String sub) {
        if (pendingScroll == null && shelfList().getVisibility() == View.VISIBLE) {
            pendingScroll = ShelfAnchor.capture(shelfList(), null);
        }
        stateBox.setVisibility(View.VISIBLE);
        list.setVisibility(View.INVISIBLE);
        if (grid != null) grid.setVisibility(View.INVISIBLE);
        stateTitle.setText(title);
        stateSub.setText(sub);
        stateAction.setVisibility(View.GONE);
        headerLeft.setText("扫描中…");
        selBtn.setVisibility(View.GONE);
        backBar.show(mode == MODE_ALL && !path.isEmpty() ? crumb() : null);
    }

    private void showState(String title, String sub, String action, Runnable onClick) {
        // 「最近」「收藏」永远留一个多选入口：它们要给条目打标记，
        // 空态隐藏无意义的「多选」，与其他板块保持一致。
        selBtn.setVisibility(View.GONE);
        selBtn.setEnabled(false);
        stateBox.setVisibility(View.VISIBLE);
        list.setVisibility(View.INVISIBLE);
        if (grid != null) grid.setVisibility(View.INVISIBLE);
        stateTitle.setText(title);
        stateSub.setText(sub);
        if (action == null) {
            stateAction.setVisibility(View.GONE);
        } else {
            stateAction.setText(action);
            stateAction.setVisibility(View.VISIBLE);
            stateAction.setOnClickListener(v -> onClick.run());
        }
    }

    // ============================================================
    //  选择态 / 删除
    // ============================================================

    private void enterSelection(String path) {
        selecting = true;
        selected.clear();
        if (path != null) selected.add(path);
        finishSearchEditing();
        normalBar.setVisibility(View.GONE);
        selBar.setVisibility(View.VISIBLE);
        if (mode == MODE_RECENT) refreshChrome.run();
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        selCount.setText("已选 " + selected.size() + " 项");
        // 收藏页不给删除：它只标进度，删文件该去「全部」做（1.24.19，与漫画同一口径）
        selDel.setText(mode == MODE_RECENT ? "移出最近" : "删除");
        selDel.setVisibility(mode == MODE_FAV ? View.GONE : View.VISIBLE);
        selFav.setText(mode == MODE_FAV ? "取消收藏" : "收藏");
        notifyBooks();
    }

    private void showBookActions(File book) {
        String path = book.getAbsolutePath();
        String favorite = Prefs.isFav(Prefs.FAV_SCOPE_NOVEL, path) ? "取消收藏" : "加入收藏";
        Prefs.NovelPosition position = Prefs.getNovelPosition(path);
        String[] actions = position != null && position.finished ? new String[]{favorite, "文件信息", "标为在读"}
                : new String[]{favorite, "文件信息"};
        AppDialogs.builder(ctx).setTitle(stripExtName(book.getName()))
                .setItems(actions, (d, w) -> {
                    if (w == 1) { ShelfText.fileDetails(ctx, book); return; }
                    if (w == 2) {
                        if (Prefs.clearNovelCompletion(path)) { rebuild(); toast("已标为在读"); }
                        return;
                    }
                    boolean now = Prefs.toggleFav(Prefs.FAV_SCOPE_NOVEL, path);
                    toast(now ? "已加入收藏" : "已取消收藏");
                    if (mode == MODE_FAV) rebuild();
                }).setNegativeButton("取消", null).show();
    }

    /** 多选栏的「收藏 / 取消收藏」（1.24.19，与漫画页同一套做法） */
    private void onFavAction() {
        if (selected.isEmpty()) { toast("没有选中项"); return; }
        boolean removing = mode == MODE_FAV;
        int n = Prefs.updateFavorites(Prefs.FAV_SCOPE_NOVEL, selected, !removing);
        toast((removing ? "已取消收藏 " : "已加入收藏 ") + n + " 项");
        exitSelection();
        rebuild();
    }

    /**
     * 删除按钮的语义按页分（与漫画页一致）：
     * 「最近」只移出记录，「全部」才真删文件（二次确认）。
     */
    private void onDeleteAction() {
        if (deleting) { toast("正在删除，请稍后重试"); return; }
        if (selected.isEmpty()) { toast("没有选中项"); return; }
        if (mode == MODE_RECENT) {
            List<String> kept = new ArrayList<>();
            for (String p : Prefs.splitPathList(Prefs.getNovelRecentRaw())) {
                if (!selected.contains(p)) kept.add(p);
            }
            Prefs.setNovelRecentRaw(Prefs.joinPathList(kept));
            toast("已移出最近 " + selected.size() + " 项");
            exitSelection();
            rebuild();
            return;
        }
        final List<String> targets = new ArrayList<>(selected);
        AppDialogs.builder(ctx)
                .setTitle("删除小说文件")
                .setMessage("将从手机存储里删除选中的 " + targets.size()
                        + " 个小说文件，不会删除文件夹或其他文件。这一步无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> deleteBooks(targets))
                .show();
    }

    private void deleteBooks(List<String> targets) {
        if (deleting) return;
        deleting = true;
        int epoch = ScanCache.rootEpoch(Prefs.SCOPE_NOVEL);
        exitSelection();
        toast("正在删除所选小说…");
        new Thread(() -> {
            java.util.Set<String> removed = Util.deleteSelectedBooks(targets, Prefs.SCOPE_NOVEL);
            ui.post(() -> {
                deleting = false;
                Prefs.clearDeletedProgress(Prefs.SCOPE_NOVEL, removed);
                FileStatCache.invalidateAll(removed);
                if (epoch != ScanCache.rootEpoch(Prefs.SCOPE_NOVEL)) return;
                if (!removed.isEmpty() && cache != null) {
                    List<File> remaining = new ArrayList<>(cache);
                    remaining.removeIf(file -> removed.contains(file.getAbsolutePath()));
                    cache = java.util.Collections.unmodifiableList(remaining);
                    ScanCache.saveAsync(ctx.getApplicationContext(), CACHE_KIND, remaining);
                    broadcast();
                }
                if (!isAttachedToWindow()) return;
                int failed = targets.size() - removed.size();
                toast("已删除 " + removed.size() + " 本" + (failed == 0 ? "" : "，失败 " + failed + " 本"));
                rebuild();
                if (scanning) scanAgain = true;
            });
        }, "novel-delete").start();
    }

    private void toast(String s) {
        Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
    }

    // ============================================================
    //  打开
    // ============================================================

    private void open(File f) {
        if (mode != MODE_ALL && f != null && !f.exists() && ctx instanceof MainActivity) {
            ((MainActivity) ctx).offerRelocate(f.getAbsolutePath(), Prefs.SCOPE_NOVEL);
            return;
        }
        if (f == null || !f.isFile()) {
            Toast.makeText(ctx, "文件不存在或已被移动", Toast.LENGTH_SHORT).show();
            startScan(true, false);
            return;
        }
        finishSearchEditing();
        returnAnchor = ShelfAnchor.capture(shelfList(), f.getAbsolutePath());
        if (ctx instanceof MainActivity) {
            ((MainActivity) ctx).openNovel(f.getAbsolutePath());
        }
    }

    // ============================================================
    //  适配器
    // ============================================================

    private String extOf(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot >= 0 ? n.substring(dot + 1).toUpperCase(Locale.US) : "";
    }

    private static String stripExtName(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * 列表行的底色（1.24.17 / 1.24.18）：与 PDF 列表同一套——圆角卡片 + 按压水波纹，
     * 多选时未选中的行淡化到 0.76。
     *
     * <p>瓦片（{@code gridMode}）**不改**：网格里的格子靠 GridView 的 selector 和
     * {@code cover.setAlpha(0.55f)} 那套走，底色由容器决定，这里塞背景会盖住格子间距。
     *
     * <p>1.24.17 只把「全部」换成卡片，「最近」保持通栏白条；主人看了实机后说
     * 「最近下面的这些列表也都改成圆角卡片」，1.24.18 就把两页合并成一套卡片行
     * （PDF 首页的「最近」也同步改了）。
     *
     * <p>⚠️ 用 {@code setBackground} 而不是 {@code setBackgroundColor}：后者会把
     * RippleDrawable 整个换掉（按压反馈当场消失）。
     */
    private void bindRowBg(View row, boolean checked, boolean inSelection) {
        if (gridMode) {
            if (Palette.isLiquid(ctx)) Ui.shelfCard(row, checked, 14);
            else row.setBackgroundColor(checked ? Palette.selRowBg(ctx) : Palette.rowBg(ctx));
            row.setActivated(checked);
            row.setAlpha(1f);
            return;
        }
        Ui.shelfCard(row, checked, 16);
        row.setActivated(checked);
        row.setAlpha(inSelection && !checked ? 0.76f : 1f);
    }

    /**
     * 小说封面的绑定（1.24.19）。
     *
     * <p>只有 .epub 有封面可读：txt 是纯文本，本来就没有图。
     * 所以这里先按后缀筛一道，别让每本 txt 都往线程池投一个注定失败的活。
     *
     * <p>加载是异步的，ListView 会复用行 —— 回来时必须核对 {@code tag}
     * 还是不是这本书，否则会把 A 的封面画到 B 身上（这套判据与
     * {@code ComicView.bindCover} 一致）。
     */
    private void bindNovelCover(ImageView iv, TextView mark, String path, int targetW) {
        if (iv == null) return;
        if (!path.toLowerCase(Locale.US).endsWith(".epub") || !FileStatCache.of(path).isFile) {
            // 不是 epub：直接停在文字标记上
            iv.setTag(null);
            iv.setVisibility(View.GONE);
            iv.setImageDrawable(null);
            return;
        }
        iv.setTag(path);
        android.graphics.Bitmap hit = ThumbLoader.peek(path, targetW);
        if (hit != null) {
            iv.setImageBitmap(hit);
            iv.setVisibility(View.VISIBLE);
            mark.setVisibility(View.GONE);
            return;
        }
        // 未命中：先保持文字标记，图回来再换（不要先清空，否则滚动时会一闪一闪）
        iv.setVisibility(View.GONE);
        ThumbLoader.load(path, targetW, (p, bm) -> {
            if (bm == null || !p.equals(iv.getTag())) return;
            iv.setImageBitmap(bm);
            iv.setVisibility(View.VISIBLE);
            mark.setVisibility(View.GONE);
        });
    }

    private final class NovelAdapter extends BaseAdapter {
        private final boolean tiles;
        NovelAdapter(boolean tiles) { this.tiles = tiles; }
        @Override public int getCount() { return folders.size() + data.size(); }
        @Override public Object getItem(int i) {
            return i < folders.size() ? folders.get(i) : data.get(i - folders.size());
        }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            ImageView cover;
            TextView mark;
            TextView name;
            TextView sub;
            TextView chev;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                FrameLayout coverBox = (FrameLayout) row.getChildAt(0);
                cover = (ImageView) coverBox.getChildAt(0);
                mark = (TextView) coverBox.getChildAt(1);
                LinearLayout col = (LinearLayout) row.getChildAt(1);
                name = (TextView) col.getChildAt(0);
                sub = (TextView) col.getChildAt(1);
                chev = (TextView) row.findViewById(R.id.chevron);
            } else {
                row = new LinearLayout(ctx);
                row.setOrientation(tiles ? VERTICAL : HORIZONTAL);
                row.setGravity(tiles ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
                // 内边距（1.24.18）：瓦片不看这个值；「最近」「全部」两页的列表行统一成
                // PDF 那套卡片尺寸（13/10）——1.24.17 只改了「全部」，主人随后
                // 要求「最近」也改成圆角卡片，于是两页合并成一套。
                row.setPadding(Ui.dp(ctx, tiles ? 7 : 13),
                        Ui.dp(ctx, tiles ? 8 : 10),
                        Ui.dp(ctx, tiles ? 7 : 13),
                        Ui.dp(ctx, tiles ? 9 : 10));

                FrameLayout coverBox = new FrameLayout(ctx);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                        tiles ? LayoutParams.MATCH_PARENT : Ui.dp(ctx, 44),
                        Ui.dp(ctx, tiles ? 88 : 44));
                if (tiles) ip.bottomMargin = Ui.dp(ctx, 6);
                else ip.rightMargin = Ui.dp(ctx, 12);
                row.addView(coverBox, ip);

                // 封面槽位：小说没有可渲染的缩略图，用「书脊式文字标记」
                // （TXT / EPUB），与 PDF 的 pdfMark、漫画的 ic_comic 同一视觉语言
                // 封面槽位分两层（1.24.19）：底层是封面图（只有 EPUB 有），
                // 上层是书脊式文字标记（TXT / EPUB / DIR）。
                // 图加载成功就把文字标记藏掉；没有封面就继续看文字。
                // 这样老 txt 的观感一点不变，epub 多出一张真封面。
                cover = new ImageView(ctx);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setVisibility(View.GONE);
                coverBox.addView(cover, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));

                mark = Ui.text(ctx, "TXT", tiles ? 16 : 9, Palette.accent(ctx));
                mark.setTypeface(android.graphics.Typeface.create(
                        "sans-serif-medium", android.graphics.Typeface.BOLD));
                mark.setGravity(Gravity.CENTER);
                mark.setLetterSpacing(0.03f);
                mark.setBackground(Ui.outline(ctx, Palette.tint(ctx), Palette.divider(ctx), 5));
                coverBox.addView(mark, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));

                TextView badge = Ui.newBadge(ctx);
                badge.setId(R.id.badge_new);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.START);
                coverBox.addView(badge, blp);

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(VERTICAL);
                row.addView(col, tiles ? new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT) : new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

                // 字号（1.24.18）：列表行里两页统一 14/11、标题最多两行；瓦片那套不受影响。
                name = Ui.text(ctx, "", tiles ? 12 : 14.5f, Palette.textMain(ctx));
                name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                if (tiles) {
                    name.setMaxLines(2);
                    name.setGravity(Gravity.CENTER);
                } else {
                    name.setMaxLines(2);
                }
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                sub = Ui.text(ctx, "", tiles ? 10.5f : 11, Palette.textSub(ctx));
                sub.setPadding(0, Ui.dp(ctx, tiles ? 7 : 4), 0, 0);
                sub.setSingleLine(true);
                if (tiles) sub.setGravity(Gravity.CENTER);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                col.addView(name);
                col.addView(sub);
                if (!tiles) Ui.addShelfProgress(col);

                chev = Ui.text(ctx, "›", 20, Palette.textSub(ctx));
                chev.setId(R.id.chevron);
                chev.setPadding(Ui.dp(ctx, 8), 0, 0, 0);
                chev.setVisibility(View.GONE);
                row.addView(chev);
            }

            if (position < folders.size()) {
                PdfGrouping.Group fd = folders.get(position);
                int checked = 0;
                if (selecting) for (File f : fd.files) {
                    if (selected.contains(f.getAbsolutePath())) checked++;
                }
                bindRowBg(row, checked > 0, false);
                // 文件夹没有封面：把图藏掉，别让上一本书的封面残留
                cover.setTag(null);
                cover.setVisibility(View.GONE);
                cover.setImageDrawable(null);
                mark.setVisibility(View.VISIBLE);
                mark.setText("DIR");
                mark.setTextSize(10);
                mark.setTextColor(Palette.accent(ctx));
                mark.setBackground(Ui.outline(ctx, Palette.tint(ctx), Palette.divider(ctx), 5));
                Ui.bindNewBadge(row.findViewById(R.id.badge_new), null);
                name.setText(fd.title);
                sub.setText(fd.files.size() + " 本小说");
                Ui.bindShelfProgress(row, -1);
                chev.setVisibility(tiles ? View.GONE : View.VISIBLE);
                row.setOnClickListener(v -> {
                    if (selecting) toggleFolder(fd);
                    else enterFolder(fd);
                });
                row.setOnLongClickListener(v -> { if (!selecting) excludeFolder(fd); return true; });
                // 1.24.18：整行无障碍描述。瓦片模式（tiles）内容更少，
                // 但仍然把「书名 + 本数 + 文件夹」念全，不然网格里只剩一个孤零零的 DIR。
                bindRowA11y(row, fd.title + "，" + fd.files.size() + " 本小说，文件夹",
                        mark, name, sub, chev, row.findViewById(R.id.badge_new));
                return row;
            }

            File f = data.get(position - folders.size());
            final String path = f.getAbsolutePath();
            boolean on = selected.contains(path);
            bindRowBg(row, selecting && on, selecting);
            String first = f.getName();
            mark.setText(tiles || first.isEmpty() ? extOf(f) : new String(Character.toChars(first.codePointAt(0))));
            mark.setTextSize(tiles ? 12 : 19);
            mark.setTextColor(Palette.mediaText(ctx, Prefs.SCOPE_NOVEL));
            mark.setBackground(Ui.rect(Palette.mediaBackground(ctx, Prefs.SCOPE_NOVEL), Ui.dp(ctx, 12)));
            mark.setVisibility(View.VISIBLE);
            bindNovelCover(cover, mark, path, tiles ? Ui.dp(ctx, 220) : Ui.dp(ctx, 120));
            Ui.bindNewBadge(row.findViewById(R.id.badge_new), f);

            name.setText(stripExtName(f.getName()));
            sub.setText(ShelfText.recent(f, extOf(f), mode == MODE_ALL ? null : ShelfText.novelProgress(path)));
            if (!tiles) {
                Prefs.NovelPosition reading = Prefs.isShowProgress() ? Prefs.getNovelPosition(path) : null;
                Ui.bindShelfProgress(row, reading == null ? -1 : reading.percent());
            }
            chev.setVisibility(View.GONE);
            row.setOnClickListener(v -> {
                if (selecting) toggle(path);
                else open(f);
            });
            row.setOnLongClickListener(v -> {
                if (!selecting) showBookActions(f);
                else toggle(path);
                return true;
            });
            {
                String a11y = stripExtName(f.getName()) + "，" + Util.speakable(sub.getText());
                if (selecting) a11y += on ? "，已选中" : "，未选中";
                bindRowA11y(row, a11y, mark, name, sub, chev, row.findViewById(R.id.badge_new));
            }
            return row;
        }
    }

    /**
     * 列表行的整行无障碍描述（1.24.18，与 PDF 首页 / 漫画同一口径）。
     *
     * <p>子控件一律标成 {@code IMPORTANT_FOR_ACCESSIBILITY_NO}，
     * 否则 TalkBack 会把「TXT」标记、书名、副标题、箭头逐个念一遍。
     */
    private static void bindRowA11y(View row, String desc, View... children) {
        row.setContentDescription(desc);
        row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        for (View ch : children) {
            if (ch != null) ch.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }


    private void toggleFolder(PdfGrouping.Group folder) {
        boolean all = true;
        for (File f : folder.files) all &= selected.contains(f.getAbsolutePath());
        for (File f : folder.files) {
            if (all) selected.remove(f.getAbsolutePath());
            else selected.add(f.getAbsolutePath());
        }
        updateSelectionUi();
    }

    private void toggle(String path) {
        if (!selected.remove(path)) selected.add(path);
        updateSelectionUi();
    }

    private static String formatSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024f);
        return String.format(Locale.US, "%.1f MB", b / 1024f / 1024f);
    }
}
