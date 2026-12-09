package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PDF「全部」：逐级浏览文件夹或跨目录找书，列表与九宫格共用同一套浏览状态。
 *
 * 分组规则见 {@link PdfGrouping}（纯逻辑，可脱离 Android 单独测试）。
 * 层级示例：
 *   Download/PDF            ← 根层，4 条
 *     ├ PDF（散文件）        ← 点进去直接是九宫格（没有子文件夹）
 *     ├ 示例A                 ← 同上
 *     ├ 示例B                 ← 同上
 *     └ 示例系列              ← 点进去先看到它内部的文件夹
 *         ├ 第一季           ← 再点一次才出九宫格
 *         └ 第二季
 * 也就是说：外层把嵌套目录合并成一条，内层依然按文件夹逐级展开。
 *
 * 顶部工具条由 {@link LibraryToolbar} 统一提供。
 */
public class FolderBrowser extends FrameLayout {

    private final Context ctx;
    private List<File> all;
    private final FrameLayout container;
    private final List<PdfGrouping.Group> entries = new ArrayList<>();   // 根层条目
    private final List<PdfGrouping.Group> path = new ArrayList<>();      // 依次进入的层级

    private File libRoot;
    private final ShelfFolderBar pathBar;
    private final TextView count;
    private final LibraryToolbar toolbar;
    private final LinearLayout selectionBar;
    private final TextView selectionCount;
    private final Set<String> selected = new LinkedHashSet<>();
    /** 多选只列当前范围内的 PDF 文件，不把目录本身当成删除对象。 */
    private List<File> selectionBooks;
    private boolean gridMode = Prefs.isPdfAllGrid();
    private boolean autoEnteredRoot;
    private String searchQuery = "";
    private int statusFilter = LibraryToolbar.STATUS_ALL;
    private ShelfAnchor returnAnchor;
    private final LibrarySearch searchIndex = new LibrarySearch();
    /**
     * 当前展开的系列（null = 普通层级）。
     *
     * <p>标记完已读要原地重建时用它：直接 render() 会把用户从系列里弹回上级，
     * 长按操作不该有这种副作用。
     */
    private PdfGrouping.Series expandedSeries;

    public FolderBrowser(Context c, List<File> items) {
        super(c);
        this.ctx = c;
        this.all = (items == null) ? new ArrayList<File>() : items;
        setBackgroundColor(Palette.canvasBg(ctx));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        count = Ui.text(c, "", 14, Palette.textSub(c));
        TextView sort = Ui.text(c, "", 14, Palette.primary(c));
        TextView layout = Ui.text(c, "", 18, Palette.primary(c));
        TextView select = Ui.text(c, "多选", 13, Palette.primary(c));
        select.setOnClickListener(v -> enterSelection());
        toolbar = new LibraryToolbar(c, this, count, sort, layout, select, q -> {
            if (q.equals(searchQuery)) return;
            searchQuery = q;
            render();
        });
        toolbar.addStatusFilter(() -> statusFilter, s -> {
            statusFilter = s;
            render();
        });
        LibraryToolbar.bindSort(sort, new String[]{"名称", "时间", "大小", "阅读"},
                Prefs::getSortMode, which -> {
                    Prefs.setSortMode(which);
                    render();
                });
        LibraryToolbar.updateLayoutButton(layout, gridMode);
        col.addView(toolbar, LibraryToolbar.rowParams(c));
        selectionBar = new LinearLayout(c);
        selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setPadding(dp(8), 0, dp(4), 0);
        selectionBar.setVisibility(GONE);
        selectionCount = Ui.text(c, "", 13, Palette.textMain(c));
        selectionBar.addView(selectionCount, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addSelectionAction("全选", false, () -> {
            if (selectionBooks == null) return;
            selected.clear();
            for (File f : selectionBooks) selected.add(f.getAbsolutePath());
            updateSelection();
        });
        addSelectionAction("收藏", false, () -> {
            if (selected.isEmpty()) { toast("还没有选中 PDF"); return; }
            int n = Prefs.updateFavorites(Prefs.FAV_SCOPE_PDF, selected, true);
            exitSelection();
            toast("已加入收藏 " + n + " 项");
        });
        addSelectionAction("删除", true, this::confirmDelete);
        addSelectionAction("取消", false, this::exitSelection);
        LinearLayout.LayoutParams selectionParams = LibraryToolbar.rowParams(c);
        selectionParams.height = dp(48);
        col.addView(selectionBar, selectionParams);

        pathBar = new ShelfFolderBar(c, this::onBack);
        col.addView(pathBar);

        container = new FrameLayout(c);
        col.addView(container, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        PageMotion.click(layout, v -> {
            int anchor = container.getChildCount() > 0 && container.getChildAt(0) instanceof AbsListView
                    ? ((AbsListView) container.getChildAt(0)).getFirstVisiblePosition() : 0;
            gridMode = !gridMode;
            Prefs.setPdfAllGrid(gridMode);
            LibraryToolbar.updateLayoutButton(layout, gridMode);
            if (expandedSeries != null) showSeriesFiles(expandedSeries);
            else render();
            if (container.getChildCount() > 0 && container.getChildAt(0) instanceof AbsListView) {
                ((AbsListView) container.getChildAt(0)).setSelection(anchor);
            }
        });

        libRoot = PdfGrouping.scanDisplayRoot(all, Prefs.scanRoot(Prefs.SCOPE_PDF),
                new File(Util.canonicalPath(android.os.Environment.getExternalStorageDirectory().getAbsolutePath())));
        entries.addAll(PdfGrouping.build(all, libRoot));
        render();
    }

    void finishSearchEditing() { toolbar.finishEditing(); }

    private void addSelectionAction(String title, boolean warning, Runnable action) {
        TextView button = Ui.text(ctx, title, 13, warning ? Palette.accent(ctx) : Palette.primary(ctx));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(11), 0, dp(11), 0);
        button.setBackground(Ui.touch(ctx, android.graphics.Color.TRANSPARENT, Palette.press(ctx), 10));
        button.setOnClickListener(v -> action.run());
        selectionBar.addView(button, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.MATCH_PARENT));
    }

    private void enterSelection() {
        if (selectionBooks != null) return;
        List<File> books = expandedSeries != null ? expandedSeries.files
                : path.isEmpty() ? all : path.get(path.size() - 1).files;
        if (!searchQuery.isEmpty()) books = searchResults();
        List<File> files = new ArrayList<>();
        List<String> excluded = Prefs.excludedDirs(Prefs.SCOPE_PDF);
        for (File f : books) if (!isUnderAny(f, excluded)) files.add(f);
        if (files.isEmpty()) { toast("这里没有可选的 PDF"); return; }
        Util.sortFiles(files, Prefs.getSortMode());
        finishSearchEditing();
        selected.clear();
        selectionBooks = files;
        toolbar.setVisibility(GONE);
        selectionBar.setVisibility(VISIBLE);
        container.removeAllViews();
        container.addView(buildShelf(selectionBooks));
        updateSelection();
    }

    boolean exitSelection() {
        if (selectionBooks == null) return false;
        selectionBooks = null;
        selected.clear();
        toolbar.setVisibility(VISIBLE);
        selectionBar.setVisibility(GONE);
        if (expandedSeries != null) showSeriesFiles(expandedSeries);
        else render();
        return true;
    }

    private void updateSelection() {
        selectionCount.setText("已选 " + selected.size() + " 本");
        refreshView();
    }

    private boolean selectItem(File file) {
        if (selectionBooks == null) return false;
        String path = file.getAbsolutePath();
        if (!selected.remove(path)) selected.add(path);
        updateSelection();
        return true;
    }

    private void bindSelection(View view, File file, int radius) {
        boolean checked = selectionBooks != null && file != null && selected.contains(file.getAbsolutePath());
        Ui.shelfCard(view, checked, radius);
        view.setActivated(checked);
        view.setAlpha(selectionBooks == null || checked ? 1f : 0.76f);
    }

    private void confirmDelete() {
        if (selected.isEmpty()) { toast("还没有选中 PDF"); return; }
        List<String> targets = new ArrayList<>(selected);
        AppDialogs.builder(ctx)
                .setTitle("删除 " + targets.size() + " 本 PDF？")
                .setMessage("只删除选中的 PDF 文件，不会删除文件夹或其中的其他文件。这一步无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> deleteBooks(targets))
                .show();
    }

    private void deleteBooks(List<String> targets) {
        Set<String> removed = new LinkedHashSet<>();
        for (String path : targets) {
            File file = new File(path);
            if (!Util.isPdfName(file.getName()) || !file.isFile() || !file.delete()) continue;
            removed.add(path);
            Prefs.removeProgress(path);
            Prefs.unmarkRead(path);
        }
        exitSelection();
        if (!removed.isEmpty()) {
            FileStatCache.invalidateAll(removed);
            HomeView.removeRecentRecords(removed);
            List<File> remaining = new ArrayList<>(all);
            remaining.removeIf(f -> removed.contains(f.getAbsolutePath()));
            all = remaining;
            HomeView.updatePdfCache(ctx, remaining);
            libRoot = PdfGrouping.scanDisplayRoot(all, Prefs.scanRoot(Prefs.SCOPE_PDF),
                new File(Util.canonicalPath(android.os.Environment.getExternalStorageDirectory().getAbsolutePath())));
            reloadFiles();
        }
        int failed = targets.size() - removed.size();
        toast("已删除 " + removed.size() + " 本" + (failed == 0 ? "" : "，失败 " + failed + " 本"));
    }

    /** 只换数据，不换工具栏；目录消失才回退，搜索词和排布保持原状。 */
    void replaceFiles(List<File> items) {
        ShelfAnchor anchor = ShelfAnchor.capture(shelfList(), null);
        exitSelection();
        PdfGrouping.Series series = expandedSeries;
        all = items;
        libRoot = PdfGrouping.scanDisplayRoot(items, Prefs.scanRoot(Prefs.SCOPE_PDF),
                new File(Util.canonicalPath(android.os.Environment.getExternalStorageDirectory().getAbsolutePath())));
        reloadFiles();
        if (series != null && searchQuery.isEmpty()) {
            List<File> current = path.isEmpty() ? all : path.get(path.size() - 1).files;
            for (Object group : PdfGrouping.foldSeries(current)) {
                if (group instanceof PdfGrouping.Series) {
                    PdfGrouping.Series candidate = (PdfGrouping.Series) group;
                    if (candidate.dir.equals(series.dir) && candidate.name.equals(series.name)) {
                        showSeriesFiles(candidate);
                        break;
                    }
                }
            }
        }
        if (anchor != null) anchor.restore(shelfList());
    }

    private AbsListView shelfList() {
        View child = container.getChildAt(0);
        return child instanceof AbsListView ? (AbsListView) child : null;
    }

    void restoreAfterReading() {
        if (returnAnchor != null) {
            returnAnchor.restore(shelfList());
            returnAnchor = null;
        }
    }

    // ==================== 层级渲染 ====================

    private boolean canGoUp() {
        return !path.isEmpty();
    }

    private List<File> searchResults() {
        int sort = Prefs.getSortMode();
        List<File> matches = searchIndex.find(all, sort, all, files -> {
            List<String> excluded = Prefs.excludedDirs(Prefs.SCOPE_PDF);
            files.removeIf(f -> isUnderAny(f, excluded));
            Util.sortFiles(files, sort);
        }, searchQuery);
        if (!path.isEmpty()) {
            String directory = path.get(path.size() - 1).path;
            matches.removeIf(file -> !LibrarySearch.isWithin(file, directory));
        }
        return matches;
    }

    private List<File> filteredBooks() {
        List<File> base = searchQuery.isEmpty() ? new ArrayList<>(path.isEmpty() ? all : path.get(path.size() - 1).files)
                : searchResults();
        if (searchQuery.isEmpty()) {
            List<String> excluded = Prefs.excludedDirs(Prefs.SCOPE_PDF);
            base.removeIf(f -> isUnderAny(f, excluded));
            Util.sortFiles(base, Prefs.getSortMode());
        }
        if (statusFilter != LibraryToolbar.STATUS_ALL) {
            base.removeIf(f -> !LibraryToolbar.matchesProgress(Prefs.getProgress(f.getAbsolutePath()), statusFilter));
        }
        return base;
    }

    private void render() {
        expandedSeries = null;
        PdfGrouping.Group cur = path.isEmpty() ? null : path.get(path.size() - 1);
        pathBar.show(path.isEmpty() ? null : crumb());
        if (!searchQuery.isEmpty() || statusFilter != LibraryToolbar.STATUS_ALL) {
            List<File> matches = filteredBooks();
            count.setText((searchQuery.isEmpty() ? "筛选 " : "找到 ") + matches.size() + " 本");
            container.removeAllViews();
            container.addView(matches.isEmpty() ? buildSearchEmpty() : buildShelf(matches));
            return;
        }

        // ---- 内容 ----
        container.removeAllViews();

        if (entries.isEmpty()) {
            count.setText("书库 0 本");
            // 1.14.18：书库空了要说得清为什么。排除目录是「隐形」设置，
            // 用户很容易忘了自己排除过什么，只看到一片空白。
            final int excl = Prefs.excludedDirs(Prefs.SCOPE_PDF).size();
            container.addView(buildEmpty(Util.scanEmptyHint(Prefs.SCOPE_PDF, excl > 0
                    ? "没有找到 PDF 文件\n\n已排除 " + excl + " 个目录，"
                      + "可到「更多 → 书库与扫描 → PDF 排除目录」恢复"
                    : "没有找到 PDF 文件")));
            return;
        }

        List<PdfGrouping.Group> folders = new ArrayList<>();
        List<File> directFiles = new ArrayList<>();
        if (cur == null) {
            folders.addAll(PdfGrouping.rootFolders(entries, libRoot));
            if (folders.isEmpty() && entries.size() == 1) {
                directFiles.addAll(entries.get(0).files);
            }
            liftLoose(folders, libRoot, directFiles);
            if (!autoEnteredRoot && folders.size() == 1 && directFiles.isEmpty()) {
                autoEnteredRoot = true;
                PdfGrouping.Group single = folders.get(0);
                while (single != null) {
                    path.add(single);
                    List<PdfGrouping.Group> nextFolders = new ArrayList<>(PdfGrouping.foldersInside(single));
                    List<File> nextDirect = new ArrayList<>();
                    liftLoose(nextFolders, new File(single.path), nextDirect);
                    if (nextFolders.size() == 1 && nextDirect.isEmpty()) single = nextFolders.get(0);
                    else break;
                }
                render();
                return;
            }
        } else {
            folders.addAll(PdfGrouping.foldersInside(cur));
            liftLoose(folders, new File(cur.path), directFiles);
            if (folders.isEmpty() && directFiles.isEmpty()) directFiles.addAll(cur.files);
        }
        Util.sortFiles(directFiles, Prefs.getSortMode());

        int totalBooks = directFiles.size();
        for (PdfGrouping.Group folder : folders) totalBooks += folder.files.size();
        count.setText("书库 " + totalBooks + " 本");

        if (folders.isEmpty() && directFiles.isEmpty()) {
            container.addView(buildEmpty("这个文件夹里没有书"));
            return;
        }

        List<Object> items = new ArrayList<>(folders.size() + directFiles.size());
        items.addAll(folders);
        if (Prefs.isFoldSeries()) items.addAll(PdfGrouping.foldSeries(directFiles));
        else items.addAll(directFiles);
        container.addView(buildShelf(items));
    }

    /** 把「本目录文件」那张卡拆掉，直属 PDF 直接与子文件夹同层排布（与漫画 / 小说一致）。 */
    private static void liftLoose(List<PdfGrouping.Group> folders, File dir, List<File> into) {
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

    private String crumb() {
        StringBuilder sb = new StringBuilder("书库");
        for (PdfGrouping.Group g : path) sb.append(" / ").append(g.title);
        return sb.toString();
    }

    /** 展开一个系列：把它的文件按话数顺序列出 */
    private void showSeriesFiles(final PdfGrouping.Series s) {
        expandedSeries = s;
        count.setText("书库 " + s.files.size() + " 本");
        container.removeAllViews();
        pathBar.show((path.isEmpty() ? "书库" : crumb()) + " / " + s.title());

        List<File> list = new ArrayList<>(s.files);
        if (list.isEmpty()) {
            container.addView(buildEmpty("这个系列里没有书"));
            return;
        }
        list.sort((a, b) -> {
            int ca = PdfGrouping.chapterOf(a), cb = PdfGrouping.chapterOf(b);
            if (ca != cb) return Integer.compare(ca, cb);
            return Util.naturalCompare(a.getName(), b.getName());
        });
        container.addView(buildShelf(list));
    }

    /** 长按系列条目 */
    private void showSeriesMenu(final PdfGrouping.Series s) {
        String[] items = {"展开看全部", "全部标为已读"};
        AppDialogs.builder(ctx)
                .setTitle(s.title())
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        showSeriesFiles(s);
                    } else {
                        // 把该系列每本都写一条「读到最后一页」的进度
                        for (File f : s.files) {
                            String p = f.getAbsolutePath();
                            Prefs.Progress old = Prefs.getProgress(p);
                            int total = (old != null && old.total > 0) ? old.total : 1;
                            Prefs.setProgress(p, total - 1, total, 0f);
                        }
                        ((MainActivity) ctx).toast("已把 " + s.files.size() + " 本标为已读");
                        render();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void enterFolder(PdfGrouping.Group g) {
        path.add(g);
        render();
    }

    private void goUp() {
        if (!canGoUp()) return;
        PdfGrouping.Group left = path.remove(path.size() - 1);
        searchQuery = "";
        toolbar.clearSearch();
        render();
        ShelfAnchor.folder(left.path).restore(shelfList());
    }

    /**
     * 按当前的「排除目录」设置重新算一遍条目并重绘（1.12.7 新增）。
     *
     * <p>为什么不能只调 {@link #refreshView()}：那份只改格子里「读至 xx%」的文字，
     * 增删条目必须重算 {@link PdfGrouping}。重绘会把滚动位置丢掉 —— 可这里是
     * 用户刚长按处理完一个目录，位置丢一点远比「点了没反应」可接受。
     *
     * <p>当前所在层级如果被排除了（用户在某一层里把它自己排除掉），
     * 自动退回上级，避免停在一个不该再存在的目录里。
     */
    private void reloadFiles() {
        searchIndex.invalidate();
        entries.clear();
        entries.addAll(PdfGrouping.build(all, libRoot));
        // Group 是快照；删书之后按路径重建当前层，不能继续引用旧文件列表。
        List<PdfGrouping.Group> nextPath = new ArrayList<>();
        List<PdfGrouping.Group> level = PdfGrouping.rootFolders(entries, libRoot);
        for (PdfGrouping.Group old : path) {
            PdfGrouping.Group current = null;
            for (PdfGrouping.Group g : level) {
                if (g.path.equals(old.path)) { current = g; break; }
            }
            if (current == null || Prefs.isExcluded(current.path, Prefs.SCOPE_PDF)) break;
            nextPath.add(current);
            level = PdfGrouping.foldersInside(current);
        }
        path.clear();
        path.addAll(nextPath);
        render();
    }

    /**
     * 从阅读器返回时刷新阅读状态。
     *
     * <p>只更新格子里那行「读至 xx%」/「✓ 已读」的文字，**不重建视图**：
     * 重建会丢掉九宫格的滚动位置，还会让缩略图重新挂载一遍。
     * 遍历已创建的格子逐格改字，代价极小。
     */
    public void refreshView() {
        if (container.getChildCount() == 0 || !(container.getChildAt(0) instanceof AbsListView)) return;
        android.widget.ListAdapter adapter = ((AbsListView) container.getChildAt(0)).getAdapter();
        if (adapter instanceof RefreshableAdapter) ((RefreshableAdapter) adapter).recalcDone();
        else if (adapter instanceof BaseAdapter) ((BaseAdapter) adapter).notifyDataSetChanged();
    }

    /** 返回优先退出选择和系列视图，然后回目录上一级；根层才只清搜索。 */
    public boolean onBack() {
        if (exitSelection()) return true;
        if (expandedSeries != null) {
            render();
            return true;
        }
        if (canGoUp()) {
            goUp();
            return true;
        }
        if (toolbar.hasInput()) {
            toolbar.clearSearch();
            return true;
        }
        if (statusFilter != LibraryToolbar.STATUS_ALL) {
            toolbar.resetStatusFilter();
            return true;
        }
        return false;
    }

    // ==================== 文件夹列表 ====================

    private View buildSearchEmpty() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.addView(buildEmpty("没有匹配的 PDF"));
        TextView reset = Ui.text(ctx, "清除筛选", 14, Palette.primary(ctx));
        reset.setGravity(Gravity.CENTER);
        reset.setMinHeight(dp(48));
        reset.setPadding(dp(16), 0, dp(16), 0);
        reset.setBackground(Ui.touch(ctx, android.graphics.Color.TRANSPARENT, Palette.press(ctx), 10));
        reset.setFocusable(true);
        reset.setOnClickListener(v -> {
            toolbar.clearSearch();
            toolbar.resetStatusFilter();
        });
        box.addView(reset, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        return box;
    }

    private View buildEmpty(String msg) {
        TextView tv = new TextView(ctx);
        tv.setText(msg);
        tv.setTextSize(14.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(Palette.textSub(ctx));
        return tv;
    }

    private View buildShelf(List<?> items) {
        AbsListView view = newShelfView(gridMode);
        view.setAdapter(gridMode ? new ShelfGridAdapter(items) : new ShelfListAdapter(items));
        view.setOnItemClickListener((p, v, pos, id) -> {
            Object item = items.get(pos);
            if (item instanceof PdfGrouping.Group) enterFolder((PdfGrouping.Group) item);
            else if (item instanceof PdfGrouping.Series) showSeriesFiles((PdfGrouping.Series) item);
            else if (item instanceof File) {
                File book = (File) item;
                if (!selectItem(book)) open(book);
            }
        });
        view.setOnItemLongClickListener((p, v, pos, id) -> {
            Object item = items.get(pos);
            if (item instanceof PdfGrouping.Group) showFolderMenu((PdfGrouping.Group) item);
            else if (item instanceof PdfGrouping.Series) showSeriesMenu((PdfGrouping.Series) item);
            else if (item instanceof File) {
                File book = (File) item;
                if (!selectItem(book)) showFileMenu(book);
            }
            return true;
        });
        return view;
    }

    private AbsListView newShelfView(boolean grid) {
        AbsListView view;
        if (grid) {
            GridView tiles = new GridView(ctx);
            // https://developer.android.com/reference/android/widget/GridView#setNumColumns(int)
            tiles.setNumColumns(3);
            tiles.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            tiles.setHorizontalSpacing(dp(10));
            tiles.setVerticalSpacing(dp(12));
            tiles.setPadding(dp(16), dp(8), dp(16), dp(14) + Glass.navInsetPx(ctx));
            view = tiles;
        } else {
            ListView rows = new ListView(ctx);
            rows.setDivider(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            rows.setDividerHeight(dp(10));
            rows.setPadding(dp(20), dp(8), dp(20), dp(10) + Glass.navInsetPx(ctx));
            view = rows;
        }
        view.setClipToPadding(false);
        view.setSelector(new android.graphics.drawable.ColorDrawable(0));
        view.setBackgroundColor(Palette.canvasBg(ctx));
        ThumbLoader.attachScrollPause(view);
        return view;
    }

    /** 长按文件夹条目：可把它加进「排除目录」，扫描时整棵跳过 */
    private void showFolderMenu(final PdfGrouping.Group g) {
        final boolean excluded = Prefs.isExcluded(g.path, Prefs.SCOPE_PDF);
        String[] items = {excluded ? "取消排除此目录" : "扫描时排除此目录"};
        // ⚠️ 不能同时用 setMessage + setItems：AlertDialog 两者都设时，
        // AOSP 的 AlertController.setupContent() 见到 mMessage != null 就 return，
        // 列表永远装不进 contentPanel —— 菜单项会静默消失（真机实测踩到）。
        // 路径信息并进标题即可。
        AppDialogs.builder(ctx)
                .setTitle(g.title + "\n" + g.path)
                .setItems(items, (d, w) -> {
                    if (excluded) {
                        Prefs.removeExcluded(g.path, Prefs.SCOPE_PDF);
                        // ⚠️ 1.12.7 修：这条分支原来**没有重绘** —— 取消排除后
                        // 目录仍然不在列表里（entries 是构造时算的），用户
                        // 只能退出去重进才看得到，像是没生效。
                        reloadFiles();
                        toast("已取消排除，重新扫描后恢复");
                    } else {
                        // 🔴 1.14.18：排除前先算「排完还剩几本」。
                        //
                        // 排除是扫描层面的开关，没有「至少留一本」的保护 ——
                        // 整库都在这一个目录下时，扫完就是 0 本：首页只剩
                        // 「没有找到 PDF 文件」，而用户刚才看到的明明是有书的列表。
                        // 真机踩过（1.14.16 验收时把 110 本全排掉，当场一片空白）。
                        if (Debug.ON) Debug.log("exclude: total=" + all.size()
                                + " outside=" + Util.countOutside(all, g.path)
                                + " under=" + g.files.size()
                                + " path=" + g.path);
                        if (Util.excludesAll(all, g.path)) {
                            AppDialogs.builder(ctx)
                                    .setTitle("排除后书库会变空")
                                    // ⚠️ 别写「这个目录下有 N 本」——被排除的可能是
                                    // 库根这一层（散文件会合成一条），那一层下面还有
                                    // 子目录，数字对不上（1.14.18 第一版真机上就是这样，
                                    // 明明 84 本的书库提示「全部 7 本」）。只说结论。
                                    .setMessage("排除「" + g.title + "」之后，书库会一本都不剩"
                                            + "（当前共 " + all.size() + " 本）。\n\n"
                                            + "排除只是「以后不再扫描这个目录」，不会删掉任何文件；\n"
                                            + "想改主意可以在「更多 → 本地文件 → 排除目录」里恢复。\n\n"
                                            + "仍要排除吗？")
                                    .setPositiveButton("仍要排除", (dd, ww) -> doExclude(g))
                                    .setNegativeButton("取消", null)
                                    .show();
                        } else {
                            doExclude(g);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 真正执行「排除这个目录」（1.14.18）。
     *
     * <p>三件事一起做完，缺一件都会让用户以为没生效：
     * <ol>
     *   <li>写进 Prefs 的排除列表；</li>
     *   <li>清扫描缓存并**立刻重扫**（原来只弹「重新扫描后生效」，
     *       真正的重扫要等切走再回来，中间列表还是旧的）；</li>
     *   <li>给一条带「撤销」的提示 —— 排除是单向门，整棵目录会从首页消失，
     *       想反悔得先想到去设置里翻。</li>
     * </ol>
     */
    private void doExclude(final PdfGrouping.Group g) {
        Prefs.addExcluded(g.path, Prefs.SCOPE_PDF);
        HomeView.clearCache();
        ScanCache.clear(ctx.getApplicationContext());
        if (ctx instanceof MainActivity) {
            final MainActivity act = (MainActivity) ctx;
            act.showUndo("已排除「" + g.title + "」", () -> {
                Prefs.removeExcluded(g.path, Prefs.SCOPE_PDF);
                reloadFiles();
                act.rescanHomeNow();
                toast("已恢复");
            });
            act.rescanHomeNow();
        } else {
            toast("已排除");
        }
        // 先把这一条从当前视图里摘掉（重扫是异步的，别让用户对着它继续操作）
        reloadFiles();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    private interface RefreshableAdapter {
        void recalcDone();
    }

    /** 文件夹副标题：本数 + 已读统计（与漫画 / 小说书库保持一致的简洁行） */
    private static String folderSubtitle(PdfGrouping.Group e, int done) {
        StringBuilder sb = new StringBuilder();
        sb.append(e.files.size()).append(" 本 PDF");
        if (done > 0) {
            sb.append(" · ");
            sb.append(done >= e.files.size() ? "已读完" : "已读 " + done);
        }
        return sb.toString();
    }

    /** 统计一组里已读完的本数 */
    private static int countFinished(List<File> files) {
        int n = 0;
        for (File f : files) {
            Prefs.Progress p = Prefs.getProgress(f.getAbsolutePath());
            if (p != null && p.finished()) n++;
        }
        return n;
    }

    private static void bindRowA11y(View row, String desc, View... children) {
        row.setContentDescription(desc);
        row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        for (View ch : children) {
            if (ch != null) ch.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    // ==================== 书本打开与菜单 ====================

    private void open(File book) {
        finishSearchEditing();
        returnAnchor = ShelfAnchor.capture(shelfList(), book.getAbsolutePath());
        ((MainActivity) ctx).openPdf(book.getAbsolutePath());
    }

    /** 长按单个 PDF：常用的几个操作 */
    private void showFileMenu(final File f) {
        // ⚠️ 变量名别叫 path —— 本类有个同名字段（当前浏览层级），遮蔽后会看晕
        final String filePath = f.getAbsolutePath();
        // 1.14.14：手动改「已读」状态。原来只有系列级「全部标为已读」，
        // 单本既不能补标记、也不能撤销，进度写坏时完全没救。
        final Prefs.Progress cur = Prefs.getProgress(filePath);
        final boolean done = cur != null && cur.finished();
        // 1.24.19：「加入/取消收藏」放在最前 —— 收藏是高频操作，
        // 而「标为已读」是纠错用的低频操作，不该占第一位。
        final boolean fav = Prefs.isFav(Prefs.FAV_SCOPE_PDF, filePath);
        String[] items = {
                fav ? "取消收藏" : "加入收藏",
                done ? "取消已读标记" : "标为已读",
                "只显示所在文件夹",
                "文件信息",
        };
        AppDialogs.builder(ctx)
                .setTitle(Util.displayName(filePath))
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0:
                            Prefs.toggleFav(Prefs.FAV_SCOPE_PDF, filePath);
                            toast(fav ? "已取消收藏" : "已加入收藏");
                            break;
                        case 1:
                            if (done) {
                                // 只删进度键，保留阅读时长/打开时间（见 Prefs.removeProgress）
                                Prefs.removeProgress(filePath);
                                // 1.22.0：同步撤掉「已读」标记（文件够新时「新」角标会回来）
                                Prefs.unmarkRead(filePath);
                                toast("已取消已读标记");
                            } else {
                                // total 未知时按 1 页写：与系列菜单的兜底一致，
                                // 下次真打开会按真实页数覆盖
                                int total = (cur != null && cur.total > 0) ? cur.total : 1;
                                Prefs.setProgress(filePath, total - 1, total, 0f);
                                // 1.22.0：补「已读」标记，消除「新」角标
                                Prefs.markRead(filePath);
                                toast("已标为已读");
                            }
                            // 筛选态下这个条目可能要从列表里消失；
                            // 系列展开态则原地重建，别把用户弹回上级
                            if (expandedSeries != null) showSeriesFiles(expandedSeries);
                            else render();
                            break;
                        case 2:
                            goToFolderOf(f);
                            break;
                        case 3:
                            ShelfText.fileDetails(ctx, f);
                            break;
                    }
                })
                .show();
    }

    /** 跳到某个文件所在的目录层 */
    private void goToFolderOf(File f) {
        File dir = f.getParentFile();
        if (dir == null) return;
        final String target = dir.getAbsolutePath();

        // 根层条目里找能覆盖目标目录的那一条
        PdfGrouping.Group cur = null;
        for (PdfGrouping.Group g : entries) {
            if (isUnder(dir, g.path)) { cur = g; break; }
        }
        if (cur == null) {
            ((MainActivity) ctx).toast("找不到所在目录");
            return;
        }
        toolbar.clearSearch();
        path.clear();

        // 逐层往下钻，直到目标目录本身（加个次数上限防死循环——
        // foldersInside 的返回一旦出现「路径没变长」的情况，
        // 没有上限就会在这里原地无限循环把主线程挂死）
        int guard = 0;
        while (guard++ < 64) {
            path.add(cur);
            if (cur.path.equals(target)) break;
            List<PdfGrouping.Group> kids = PdfGrouping.foldersInside(cur);
            PdfGrouping.Group next = null;
            for (PdfGrouping.Group k : kids) {
                if (k.path != null && k.path.length() > cur.path.length() && isUnder(dir, k.path)) {
                    next = k;
                    break;
                }
            }
            if (next == null) break;      // 钻不下去了，就停在当前层
            cur = next;
        }
        render();
    }

    private static boolean isUnderAny(File file, List<String> excluded) {
        for (String dir : excluded) if (isUnder(file, dir)) return true;
        return false;
    }

    /** {@code dir} 是否等于 {@code root} 或位于其下（按目录边界比较） */
    private static boolean isUnder(File dir, String root) {
        if (root == null || root.isEmpty()) return false;
        String d = dir.getAbsolutePath();
        return d.equals(root) || d.startsWith(root + "/");
    }

    /** 统一列表适配器（文件夹 + PDF 文件 + 系列同层排布，视觉节奏与漫画 / 小说一致）。 */
    private final class ShelfListAdapter extends BaseAdapter implements RefreshableAdapter {
        private final List<?> items;
        private final int[] done;

        ShelfListAdapter(List<?> items) {
            this.items = items;
            this.done = new int[items.size()];
            recalcCounts();
        }

        private void recalcCounts() {
            for (int i = 0; i < items.size(); i++) {
                Object o = items.get(i);
                done[i] = (o instanceof PdfGrouping.Group)
                        ? countFinished(((PdfGrouping.Group) o).files) : 0;
            }
        }

        @Override public void recalcDone() {
            recalcCounts();
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View cv, ViewGroup parent) {
            LinearLayout row = (LinearLayout) cv;
            if (row == null) {
                row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(13), dp(10), dp(13), dp(10));

                FrameLayout coverBox = new FrameLayout(ctx);
                LinearLayout.LayoutParams coverParams = new LinearLayout.LayoutParams(dp(42), dp(54));
                coverParams.setMarginEnd(dp(12));
                row.addView(coverBox, coverParams);

                FolderThumb icon = new FolderThumb(ctx);
                icon.setId(android.R.id.icon);
                icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
                coverBox.addView(icon, new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

                TextView badge = Ui.newBadge(ctx);
                badge.setId(R.id.badge_new);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.START);
                blp.leftMargin = dp(2);
                blp.topMargin = dp(2);
                coverBox.addView(badge, blp);

                LinearLayout text = new LinearLayout(ctx);
                text.setOrientation(LinearLayout.VERTICAL);
                row.addView(text, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

                TextView name = Ui.text(ctx, "", 14, Palette.textMain(ctx));
                name.setId(android.R.id.text1);
                name.setMaxLines(2);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                text.addView(name);

                TextView sub = Ui.text(ctx, "", 11, Palette.textSub(ctx));
                sub.setId(android.R.id.text2);
                sub.setPadding(0, dp(4), 0, 0);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                text.addView(sub);

                TextView chev = Ui.text(ctx, "›", 20, Palette.textSub(ctx));
                chev.setId(R.id.chevron);
                chev.setPadding(dp(8), 0, 0, 0);
                chev.setVisibility(GONE);
                row.addView(chev);
            }

            FolderThumb cover = row.findViewById(android.R.id.icon);
            TextView name = row.findViewById(android.R.id.text1);
            TextView sub = row.findViewById(android.R.id.text2);
            TextView chev = row.findViewById(R.id.chevron);
            View badge = row.findViewById(R.id.badge_new);

            Object item = getItem(i);
            if (item instanceof PdfGrouping.Group) {
                PdfGrouping.Group g = (PdfGrouping.Group) item;
                Ui.shelfCard(row, false, 16);
                row.setActivated(false);
                row.setAlpha(1f);
                cover.setColorFilter(null);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setBackgroundColor(Palette.tint(ctx));
                cover.setGroup(g, Palette.tint(ctx));
                Ui.bindNewBadge(badge, null);
                name.setText(g.title);
                sub.setText(folderSubtitle(g, done[i]));
                chev.setVisibility(VISIBLE);
                bindRowA11y(row, g.title + "，" + Util.speakable(sub.getText()) + "，文件夹",
                        cover, name, sub, chev, badge);
                return row;
            }

            PdfGrouping.Series series = item instanceof PdfGrouping.Series ? (PdfGrouping.Series) item : null;
            File file = series == null ? (File) item : series.files.get(0);
            String filePath = file.getAbsolutePath();
            bindSelection(row, series == null ? file : null, 16);
            name.setText(series == null ? Util.displayName(filePath) : series.title());
            sub.setText(series != null ? seriesProgressLine(series) : ShelfText.recent(file, "PDF", null));
            chev.setVisibility(series != null ? VISIBLE : GONE);
            Ui.bindNewBadge(badge, series == null ? file : null);
            bindThumb(cover, filePath, dp(125));
            cover.setBackgroundColor(0);
            String a11y = name.getText() + "，" + Util.speakable(sub.getText());
            if (selectionBooks != null && series == null) {
                a11y += selected.contains(filePath) ? "，已选中" : "，未选中";
            }
            bindRowA11y(row, a11y, cover, name, sub, chev, badge);
            return row;
        }
    }

    /** 统一九宫格适配器（文件夹 + PDF 文件 + 系列同层排布）。 */
    private final class ShelfGridAdapter extends BaseAdapter implements RefreshableAdapter {
        private final List<?> items;
        private final int[] done;

        ShelfGridAdapter(List<?> items) {
            this.items = items;
            this.done = new int[items.size()];
            recalcCounts();
        }

        private void recalcCounts() {
            for (int i = 0; i < items.size(); i++) {
                Object o = items.get(i);
                done[i] = (o instanceof PdfGrouping.Group)
                        ? countFinished(((PdfGrouping.Group) o).files) : 0;
            }
        }

        @Override public void recalcDone() {
            recalcCounts();
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View cv, ViewGroup parent) {
            LinearLayout cell;
            if (cv instanceof LinearLayout) cell = (LinearLayout) cv;
            else {
                cell = new LinearLayout(ctx);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(dp(6), dp(6), dp(6), dp(8));

                FrameLayout coverBox = new FrameLayout(ctx);
                FolderThumb iv = new FolderThumb(ctx);
                iv.setId(android.R.id.icon);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                coverBox.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));

                TextView badge = Ui.newBadge(ctx);
                badge.setId(R.id.badge_new);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.START);
                blp.leftMargin = dp(3);
                blp.topMargin = dp(3);
                coverBox.addView(badge, blp);

                cell.addView(coverBox, new LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                TextView name = new TextView(ctx);
                name.setId(android.R.id.text1);
                name.setTextSize(12f);
                name.setTextColor(Palette.textMain(ctx));
                name.setGravity(Gravity.CENTER);
                name.setMaxLines(2);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                name.setPadding(dp(2), dp(6), dp(2), 0);
                cell.addView(name);

                TextView prog = new TextView(ctx);
                prog.setId(R.id.grid_progress);
                prog.setTextSize(10.5f);
                prog.setGravity(Gravity.CENTER);
                prog.setSingleLine(true);
                prog.setEllipsize(android.text.TextUtils.TruncateAt.END);
                prog.setPadding(dp(2), dp(2), dp(2), 0);
                cell.addView(prog);
            }

            FolderThumb iv = cell.findViewById(android.R.id.icon);
            TextView name = cell.findViewById(android.R.id.text1);
            TextView prog = cell.findViewById(R.id.grid_progress);
            View badge = cell.findViewById(R.id.badge_new);

            Object o = items.get(i);
            if (o instanceof PdfGrouping.Group) {
                PdfGrouping.Group g = (PdfGrouping.Group) o;
                Ui.shelfCard(cell, false, 12);
                cell.setActivated(false);
                cell.setAlpha(1f);
                iv.setColorFilter(null);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackground(Ui.rect(Palette.tint(ctx), dp(8)));
                iv.setGroup(g, Palette.tint(ctx));
                Ui.bindNewBadge(badge, null);
                name.setText(g.title);
                prog.setText(folderSubtitle(g, done[i]));
                prog.setTextColor(Palette.textSub(ctx));
                prog.setVisibility(VISIBLE);
                return cell;
            }

            if (o instanceof PdfGrouping.Series) {
                PdfGrouping.Series s = (PdfGrouping.Series) o;
                Ui.shelfCard(cell, false, 12);
                cell.setActivated(false);
                cell.setAlpha(1f);
                Ui.bindNewBadge(badge, null);
                name.setText(s.title());
                prog.setText(seriesProgressLine(s));
                prog.setTextColor(Palette.textSub(ctx));
                prog.setVisibility(VISIBLE);
                bindThumb(iv, s.files.get(0).getAbsolutePath(), dp(360));
                iv.setBackground(Ui.rect(Palette.thumbBg(ctx), dp(8)));
                return cell;
            }

            File f = (File) o;
            final String filePath = f.getAbsolutePath();
            name.setText(Util.displayName(filePath));
            renderProgress(prog, filePath);
            ShelfText.bindGridSize(prog, f);
            Ui.bindNewBadge(badge, f);
            bindThumb(iv, filePath, dp(360));
            iv.setBackground(Ui.rect(Palette.thumbBg(ctx), dp(8)));
            bindSelection(cell, f, 12);
            return cell;
        }
    }

    /** 系列进度：「已读 5/21 本」 */
    private String seriesProgressLine(PdfGrouping.Series s) {
        int done = 0, reading = 0;
        for (File f : s.files) {
            Prefs.Progress p = Prefs.getProgress(f.getAbsolutePath());
            if (p == null || !p.started()) continue;
            if (p.finished()) done++;
            else reading++;
        }
        if (done == 0 && reading == 0) return "未读 · 共 " + s.files.size() + " 本";
        String tail = reading > 0 ? " · 在读 " + reading : "";
        return "已读 " + done + "/" + s.files.size() + " 本" + tail;
    }

    /** 统一绑定缩略图（带 tag 校验，防复用错图） */
    private void bindThumb(ImageView iv, String path, int width) {
        iv.setTag(path);
        Bitmap hit = ThumbLoader.peek(path, width);
        if (hit != null) {
            iv.clearColorFilter();
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(hit);
        } else {
            iv.setImageResource(R.drawable.ic_doc);
            iv.setColorFilter(Palette.iconPlaceholder(ctx));
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            ThumbLoader.load(path, width, (p, bm) -> {
                if (bm != null && path.equals(iv.getTag())) {
                    iv.clearColorFilter();
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setImageBitmap(bm);
                }
            });
        }
    }

    /**
     * 画某一格的阅读状态。
     *
     * <p>内容随「列表副标题」设置走：进度（✓ 已读 / 读至 xx%）或阅读时长。
     * 没数据就整块隐藏，界面更清爽。
     */
    static void renderProgress(TextView tv, String path) {
        if (tv == null) return;
        Context c = tv.getContext();

        // 阅读时长模式
        if (Prefs.getSubInfo() == Prefs.SUB_READ_TIME) {
            long sec = Prefs.getReadSeconds(path);
            if (sec <= 0) {
                tv.setVisibility(GONE);
                return;
            }
            tv.setVisibility(VISIBLE);
            tv.setText(Prefs.formatDuration(sec));
            tv.setTextColor(Palette.textSub(c));
            return;
        }

        if (!Prefs.isShowProgress()) {
            tv.setVisibility(GONE);
            return;
        }
        Prefs.Progress p = Prefs.getProgress(path);
        if (p == null || !p.started()) {
            tv.setVisibility(GONE);
            return;
        }
        tv.setVisibility(VISIBLE);
        if (p.finished()) {
            tv.setText("✓ 已读");
            tv.setTextColor(Palette.primary(c));
        } else {
            int pct = p.percent();
            if (pct < 0) {
                // 老记录只有页码、不知道总页数
                tv.setText("读到第 " + (p.page + 1) + " 页");
            } else {
                tv.setText("读至 " + pct + "%");
            }
            tv.setTextColor(Palette.textSub(c));
        }
    }

    // ==================== 工具 ====================

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
