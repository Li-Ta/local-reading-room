package com.rita.pdftool;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 漫画页（1.16.3）：浏览、打开、管理本地漫画包，不掺 PDF。
 *
 * <p>读取链路完全复用既有实现：这里只做「扫描 + 列表 + 起 PdfActivity」，
 * 打开后由 {@link PdfEngine} 按魔数分派到 {@link ComicSource}（zip / 7z / rar）。
 *
 * <p>1.16.3 起「全部」按文件夹层级浏览（与首页「全部」同样的下钻方式）：
 * 根层先列含漫画的文件夹，点进去看下一层，面包屑可逐级返回；搜索时跨目录平铺。
 * 最近仍是平铺列表。
 */
public class ComicView extends ComicBase implements RecentShelfChrome.Source {

    private static final String CACHE_KIND = "comic";
    static final int MODE_RECENT = 0;
    /** 收藏（1.24.19）：与「最近」同构 —— 扁平列表、排序排布都跟最近走，只是数据源不同 */
    static final int MODE_FAV = 1;
    static final int MODE_ALL = 2;
    private static final String[] MODE_LABEL = {"最近", "收藏", "书库"};

    /** 进程内缓存（与首页一样：只读快照，换列表就整份替换） */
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
    private static boolean scanAgain;
    /**
     * 正在跑的这次扫描是不是「后台核对」。
     *
     * <p>静态：{@code scanning} 本来就是静态的（两页共用一次扫描），
     * 静默与否也必须跟着它走，否则「A 页发起静默扫描、B 页读扫描态」会串味。
     * 见 {@link #startScan(boolean, boolean)} 的注释。
     */
    private static boolean scanSilent = false;
    private static boolean deleting = false;
    private static java.util.Map<String, Integer> imageCounts = java.util.Collections.emptyMap();
    private static boolean diskLoaded = false;
    /** 常驻的页面实例（两页各一份视图），扫描结束要互相通知 */
    private static final List<java.lang.ref.WeakReference<ComicView>> LIVE = new ArrayList<>();

    private static final int SORT_NAME = 0;
    private static final int SORT_SIZE = 1;
    private static final int SORT_TIME = 2;
    private static final String[] SORT_LABEL = {"名称", "大小", "时间"};

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final TextView headerLeft;
    private final ResumeCard resumeCard;
    private final TextView sortBtn;
    private final TextView layoutBtn;
    private final TextView selBtn;
    private final LinearLayout recentHeader;
    private final Runnable refreshChrome;
    private final int[] filterCounts = new int[3];
    private final LinearLayout normalBar;
    private final LibraryToolbar toolbar;
    private String searchQuery = "";
    private int statusFilter = LibraryToolbar.STATUS_ALL;
    private ShelfAnchor returnAnchor;
    private ShelfAnchor pendingScroll;
    private final LibrarySearch searchIndex = new LibrarySearch();
    private final LinearLayout selBar;
    private final TextView selCount;
    private final TextView selDel;
    /** 多选栏里的「收藏 / 取消收藏」（1.24.19，收藏页上是「取消收藏」） */
    private final TextView selFav;
    private final ShelfFolderBar backBar;
    private final TextView stateTitle;
    private final TextView stateSub;
    private final TextView stateAction;
    private final View stateBox;
    private final MissingShelfGroup missingGroup;
    private final ListView list;
    private GridView grid;
    private final ComicAdapter adapter = new ComicAdapter();
    private final GridAdapter gridAdapter = new GridAdapter();
    private final List<File> data = new ArrayList<>();
    /**
     * 「全部」当前层的文件夹（与 PDF「全部」同一套 {@link PdfGrouping}）：
     * 根层是一个个库根子目录，进去以后是这一层的子目录 + 「本目录文件」。
     */
    private final List<PdfGrouping.Group> folders = new ArrayList<>();
    /** 依次进入的层级（空 = 库根这一层） */
    private final List<PdfGrouping.Group> path = new ArrayList<>();
    /** 库根条目（PdfGrouping.build 的结果，根层用） */
    private List<PdfGrouping.Group> entries = new ArrayList<>();
    private File libRoot;

    private int sortMode = SORT_NAME;
    private final int mode;
    private final int recentFilter;

    private boolean gridMode = false;
    private int cols = 2;
    private boolean selecting = false;
    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private boolean started = false;
    private String lastProgress = "";
    /**
     * 上次重建时 {@link Prefs#progressVersion()} 的值（1.21.4）。
     *
     * <p>返回本页时「我画出去的进度」有没有过期，就靠它判断：读完一本再回来，
     * {@code comic_recent} 串没变（书本来就在最近里），只有这个计数会动。
     */
    private int seenProgressSeq = -1;

    /**
     * 只作为 {@link ComicPager} 的一页：标题、页签、横滑都归外壳，
     * 这里只画内容（1.19.0 把 1.17.6~1.17.9 那套自绘滑动整块删了）。
     */
    private final Runnable openLibrary;

    ComicView(Context c, int fixedMode, int recentFilter, Runnable refreshChrome, Runnable openLibrary) {
        super(c);
        this.openLibrary = openLibrary;
        this.ctx = c;
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.canvasBg(c));
        mode = fixedMode;
        this.recentFilter = recentFilter;
        this.refreshChrome = refreshChrome;
        gridMode = Prefs.isComicGrid(mode == MODE_ALL);
        cols = Prefs.getComicCols(mode == MODE_ALL);
        sortMode = Prefs.getComicSort();
        LIVE.add(new java.lang.ref.WeakReference<>(this));

        boolean all = mode == MODE_ALL;
        headerLeft = Ui.text(c, "正在准备…", 14, Palette.textSub(c));
        layoutBtn = Ui.text(c, "", 16, Palette.primary(c));
        LibraryToolbar.updateLayoutButton(layoutBtn, gridMode);
        PageMotion.click(layoutBtn, v -> toggleLayout());
        layoutBtn.setOnLongClickListener(v -> {
            cols = (cols == 2) ? 3 : 2;
            Prefs.setComicCols(all, cols);
            grid.setNumColumns(cols);
            gridAdapter.notifyDataSetChanged();
            Toast.makeText(ctx, "每行 " + cols + " 列", Toast.LENGTH_SHORT).show();
            return true;
        });
        sortBtn = Ui.text(c, "", 14, Palette.primary(c));
        LibraryToolbar.bindSort(sortBtn, SORT_LABEL, () -> sortMode, which -> {
            sortMode = which;
            Prefs.setComicSort(which);
            rebuild();
        });
        selBtn = Ui.text(c, "多选", 14, Palette.primary(c));
        selBtn.setPadding(Ui.dp(c, 9), Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6));
        selBtn.setOnClickListener(v -> { if (!selecting) enterSelection(null); });
        if (all) {
            toolbar = new LibraryToolbar(c, this, headerLeft, sortBtn, layoutBtn, selBtn, this::search);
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
                resumeCard = ResumeCard.addTo(normalBar, Prefs.SCOPE_COMIC, this::open);
            } else resumeCard = null;
            layoutBtn.setPadding(Ui.dp(c, 9), Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6));
            normalBar.addView(selBtn);
            normalBar.addView(layoutBtn);
        }
        // ⚠️ 只有「最近」用共用筛选条（RecentShelfChrome 借用 recentHeader）。
        // 收藏页没有那层，把它挂进 recentHeader 就成了「顶栏对象存在、界面上什么都没有」，
        // 而 setPadding 的高度还在，页首白白空出一条（1.24.19）。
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

        // ---- 列表 / 网格 / 状态 ----
        FrameLayout body = new FrameLayout(c);
        list = new ListView(c);
        // 底部让出玻璃导航条，否则最后一条滚不出来（1.21.1）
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

        grid = new GridView(c);
        grid.setNumColumns(cols);
        grid.setHorizontalSpacing(Ui.dp(c, 12));
        grid.setVerticalSpacing(Ui.dp(c, 14));
        grid.setPadding(Ui.dp(c, 16), Ui.dp(c, 8), Ui.dp(c, 16),
                Ui.dp(c, 16) + Glass.navInsetPx(c));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0));
        grid.setAdapter(gridAdapter);
        ThumbLoader.attachScrollPause(grid);
        grid.setVisibility(View.GONE);
        body.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
    //  子视图 / 选择态
    // ============================================================

    private void enterSelection(String path) {
        finishSearchEditing();
        selecting = true;
        selected.clear();
        if (path != null) selected.add(path);
        normalBar.setVisibility(View.GONE);
        selBar.setVisibility(View.VISIBLE);
        if (mode == MODE_RECENT) refreshChrome.run();
        updateSelectionUi();
    }

    /** 返回键：选择态先退出；文件夹页先回上级；都消费了就返回 true。 */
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
        adapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        return true;
    }

    private void updateSelectionUi() {
        selCount.setText("已选 " + selected.size());
        // 按钮语义跟着页签走：最近只清记录，只有「全部」才删文件。
        // 收藏页不给删除 —— 它只负责标进度，删文件该去「全部」做，
        // 在那儿误删一本书才看得见它原来的位置（1.24.19）。
        selDel.setText(mode == MODE_RECENT ? "移出最近" : "删除");
        selDel.setVisibility(mode == MODE_FAV ? View.GONE : View.VISIBLE);
        selFav.setText(mode == MODE_FAV ? "取消收藏" : "收藏");
        adapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
    }

    private void toggleSelect(String path) {
        if (!selected.remove(path)) selected.add(path);
        if (selected.isEmpty()) {
            exitSelection();
            return;
        }
        updateSelectionUi();
    }

    /**
     * 多选栏的「收藏」动作（1.24.19）。
     *
     * <p>在收藏页上它反过来是「取消收藏」——同一个按钮、同一个集合，
     * 只是对已经在收藏里的条目做减法。批量操作后要让本页重画，
     * 否则取消掉的行还赖在列表上（收藏页的数据源就是那个集合）。
     */
    private void onFavAction() {
        if (selected.isEmpty()) { toast("没有选中项"); return; }
        boolean removing = mode == MODE_FAV;
        int n = Prefs.updateFavorites(Prefs.FAV_SCOPE_COMIC, selected, !removing);
        Toast.makeText(ctx, removing ? "已取消收藏 " + n + " 项" : "已加入收藏 " + n + " 项",
                Toast.LENGTH_SHORT).show();
        exitSelection();
        rebuild();
        notifyFavChanged();
    }

    private void onDeleteAction() {
        final int n = selected.size();
        if (n == 0) {
            Toast.makeText(ctx, "先选中条目", Toast.LENGTH_SHORT).show();
            return;
        }
        if (mode == MODE_RECENT) {
            removeFromList(Prefs.getComicRecentRaw(), new ArrayList<>(selected));
            exitSelection();
            rebuild();
            Toast.makeText(ctx, "已移出最近 " + n + " 条", Toast.LENGTH_SHORT).show();
            return;
        }
        deleteSelected();
    }

    private void deleteSelected() {
        if (deleting || selected.isEmpty()) return;
        List<String> paths = new ArrayList<>(selected);
        boolean includesFolder = false;
        for (String path : paths) if (new File(path).isDirectory()) includesFolder = true;
        if (!includesFolder) { confirmDelete(paths); return; }
        AppDialogs.builder(ctx)
                .setTitle("处理选中的漫画")
                .setItems(new String[]{"从漫画书架隐藏（仅图片文件夹，不删原图）", "删除原文件 / 原图…"}, (d, w) -> {
                    if (w == 0) {
                        int hidden = 0;
                        for (String path : paths) if (new File(path).isDirectory()) {
                            Prefs.addExcluded(path, Prefs.SCOPE_COMIC);
                            hidden++;
                        }
                        exitSelection();
                        if (cache != null) {
                            List<File> keep = new ArrayList<>(cache);
                            keep.removeIf(f -> Prefs.isExcluded(f.getAbsolutePath(), Prefs.SCOPE_COMIC));
                            cache = java.util.Collections.unmodifiableList(keep);
                            ScanCache.saveAsync(ctx.getApplicationContext(), CACHE_KIND, keep);
                        }
                        rebuild();
                        broadcast();
                        startScan(true, false);
                        toast("已隐藏 " + hidden + " 个图片目录，原图未删除。可到「更多 → 漫画屏蔽文件夹」恢复。");
                    } else confirmDelete(paths);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showBookActions(File book) {
        String path = book.getAbsolutePath();
        String favorite = Prefs.isFav(Prefs.FAV_SCOPE_COMIC, path) ? "取消收藏" : "加入收藏";
        String[] items = book.isDirectory()
                ? new String[]{favorite, "文件信息", "从书架隐藏（不删原图）", "删除原图…"}
                : new String[]{favorite, "文件信息"};
        AppDialogs.builder(ctx).setTitle(book.getName())
                .setItems(items, (d, w) -> {
                    if (w == 0) toggleFav(path);
                    else if (w == 1) ShelfText.fileDetails(ctx, book);
                    else if (w == 2) doExcludeFolder(asFolderGroup(book));
                    else confirmDelete(Collections.singletonList(path));
                }).setNegativeButton("取消", null).show();
    }

    /**
     * 收藏 / 取消收藏一个条目，并把变化推给挂在别处的收藏页（1.24.19）。
     *
     * <p>收藏是按路径存的标记，与「最近」列表互不影响：一本书移出最近，
     * 收藏还在；反过来收藏也不把书塞进最近。所以这里不用重扫，
     * 只要收藏页重画一次就够（本页若就是收藏页，取消后那一行要当场消失）。
     */
    private void toggleFav(String path) {
        boolean now = Prefs.toggleFav(Prefs.FAV_SCOPE_COMIC, path);
        toast(now ? "已加入收藏" : "已取消收藏");
        if (mode == MODE_FAV) rebuild();
        notifyFavChanged();
    }

    private void confirmDelete(List<String> paths) {
        if (deleting) return;
        // 先固定目标类型和图片清单，确认后不能把后来下载的图片也删掉。
        new Thread(() -> {
            java.util.Map<String, List<File>> pages = new java.util.HashMap<>();
            for (String path : paths) {
                File file = new File(path);
                try {
                    if (file.isDirectory()) pages.put(path, ImageFolder.list(file));
                } catch (SecurityException ignored) { }
            }
            ui.post(() -> {
                if (isAttachedToWindow()) showDeleteConfirmation(paths, pages);
            });
        }, "comic-confirm-delete").start();
    }

    private void showDeleteConfirmation(List<String> paths, java.util.Map<String, List<File>> pages) {
        if (deleting) return;
        AppDialogs.builder(ctx)
                .setTitle("删除 " + paths.size() + " 项漫画的原文件？")
                .setMessage("压缩包会直接删除。图片漫画只删除该目录内可识别的图片，不删目录、子目录或其他文件。此操作无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除原文件", (d, w) -> deleteOriginals(paths, pages))
                .show();
    }

    private void deleteOriginals(List<String> paths, java.util.Map<String, List<File>> pages) {
        if (deleting || scanning) { toast("书库正在更新，请稍后重试"); return; }
        deleting = true;
        exitSelection();
        new Thread(() -> {
            List<String> removed = new ArrayList<>();
            java.util.Set<String> partial = new java.util.HashSet<>();
            java.util.Map<String, Integer> remainingCounts = new java.util.HashMap<>();
            List<File> savedKeep = null;
            try {
                for (String path : paths) {
                    File f = new File(path);
                    try {
                        List<File> originals = pages.get(path);
                        boolean ok = originals != null ? f.isDirectory() && ImageFolder.deleteOriginals(f, originals)
                                : f.isFile() && Util.isComicContainerName(f.getName()) && f.delete();
                        if (ok && originals != null && ImageFolder.totalImages(f) > 0) ok = false;
                        if (ok) removed.add(path);
                        else if (f.isDirectory()) {
                            partial.add(path);
                            remainingCounts.put(path, ImageFolder.totalImages(f));
                        }
                    } catch (SecurityException ignored) { }
                }
                List<File> curCache = cache;
                if (!removed.isEmpty() && curCache != null) {
                    java.util.Set<String> gone = new java.util.HashSet<>(removed);
                    savedKeep = new ArrayList<>(curCache);
                    savedKeep.removeIf(f -> gone.contains(f.getAbsolutePath()));
                    ScanCache.save(ctx.getApplicationContext(), CACHE_KIND, savedKeep);
                }
            } finally {
                final List<File> finalKeep = savedKeep;
                ui.post(() -> {
                    deleting = false;
                    Prefs.rememberPartialComics(partial, removed);
                    java.util.Map<String, Integer> counts = new java.util.HashMap<>(imageCounts);
                    for (String path : removed) counts.remove(path);
                    counts.putAll(remainingCounts);
                    imageCounts = counts;
                    if (!removed.isEmpty()) {
                        FileStatCache.invalidateAll(removed);
                        if (finalKeep != null) cache = finalKeep;
                        Prefs.clearDeletedProgress(Prefs.SCOPE_COMIC, new java.util.HashSet<>(removed));
                    }
                    if (isAttachedToWindow()) {
                        rebuild();
                        broadcast();
                        int failed = paths.size() - removed.size();
                        toast("已删除 " + removed.size() + " 项" + (failed == 0 ? ""
                                : "；" + failed + " 项未完整删除，已保留记录，请检查文件权限或剩余原图。"));
                        if (scanAgain) { scanAgain = false; startScan(true, false); }
                    }
                });
            }
        }, "comic-delete").start();
    }

    private void removeFromList(String raw, List<String> gone) {
        List<String> list = Prefs.splitPathList(raw);
        list.removeAll(gone);
        Prefs.setComicRecentRaw(Prefs.joinPathList(list));
    }

    // ============================================================
    //  文件夹层级
    // ============================================================

    private void enterFolder(PdfGrouping.Group g) {
        pendingScroll = null;
        if (g == null) return;
        path.add(g);
        rebuild();
    }

    private void goUp() {
        if (path.isEmpty()) return;
        PdfGrouping.Group left = path.remove(path.size() - 1);
        searchQuery = "";
        toolbar.clearSearch();
        rebuild();
        ShelfAnchor.folder(left.path).restore(shelfList());
    }

    // ============================================================
    //  屏蔽文件夹（长按「全部」里的文件夹）
    // ============================================================

    /**
     * 长按文件夹：屏蔽它 —— 扫描时整棵跳过，不再出现在「全部」里。
     *
     * <p>名单是**漫画专用**的（{@link Prefs#SCOPE_COMIC}，1.21.8 拆开）：
     * 1.21.7 时 PDF 与漫画共用一份，在漫画页屏蔽一个文件夹，那目录里的 PDF
     * 也会从首页消失 —— 两件事本来无关，所以分成了两份。
     * 恢复入口在「更多 → 本地文件 → 漫画屏蔽文件夹」。
     *
     * <p>⚠️ 不能同时 setMessage + setItems：AOSP 的 AlertController.setupContent()
     * 见到 mMessage != null 就 return，菜单项会静默消失（首页 1.14.x 踩过，
     * 真机上表现为「长按没反应」）。路径并进标题即可。
     */
    private void showFolderMenu(final PdfGrouping.Group g) {
        if (g == null || g.path == null || g.path.isEmpty()) return;
        // ⚠️ 库根本身不能屏蔽：{@link Util#walk} 只在 depth > 0 时检查排除名单，
        // 而扫描就是从这个目录开始的（depth = 0）。放进去只会让「更多 → 排除目录」
        // 里多一条永远不生效的条目，用户点半天看不到变化。
        // 根层那条「库根散文件」合成组的 path 正好等于 libRoot，这里必须拦住。
        final String rootPath = (libRoot == null) ? null : norm(libRoot.getAbsolutePath());
        if (rootPath != null && rootPath.equals(norm(g.path))) {
            AppDialogs.builder(ctx)
                    .setTitle("这是整个漫画库的根目录")
                    .setMessage("不能屏蔽它 —— 屏蔽之后就没有任何地方可以扫了。\n\n"
                            + "如果想少看到点内容，请长按它下面的「具体文件夹」。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        final boolean excluded = Prefs.isExcluded(g.path, Prefs.SCOPE_COMIC);
        String[] items = {excluded ? "取消屏蔽此文件夹" : "屏蔽此文件夹"};
        AppDialogs.builder(ctx)
                .setTitle(g.title + "\n" + g.path)
                .setItems(items, (d, w) -> {
                    if (excluded) {
                        Prefs.removeExcluded(g.path, Prefs.SCOPE_COMIC);
                        toast("已取消屏蔽，正在重新扫描…");
                        rescanLibrary();
                    } else if (Util.excludesAll(cache, g.path)) {
                        confirmEmptyExclude(g);
                    } else {
                        doExcludeFolder(g);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 屏蔽之后「全部」会一本不剩时的确认框（与首页 {@code excludesAll} 同一道守卫）。
     *
     * <p>为什么必须有：屏蔽是扫描层开关，没有「至少留一本」的保护 ——
     * 整个漫画库都在这一个目录下时，扫完就是 0 本，用户刚才明明还看得见。
     * 首页 1.14.16 验收时把 110 本全排掉、当场一片空白，就是漏了这一步。
     */
    private void confirmEmptyExclude(final PdfGrouping.Group g) {
        final int total = cache == null ? 0 : cache.size();
        AppDialogs.builder(ctx)
                .setTitle("屏蔽后「全部」会变空")
                .setMessage("屏蔽「" + g.title + "」之后，「全部」里一本漫画都不会剩"
                        + "（当前共 " + total + " 本）。\n\n"
                        + "屏蔽只是「以后不再扫描这个文件夹」，不会删掉任何文件；\n"
                        + "想改主意可以在「更多 → 本地文件 → 排除目录」里恢复。\n\n"
                        + "仍要屏蔽吗？")
                .setPositiveButton("仍要屏蔽", (d, w) -> doExcludeFolder(g))
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 真正执行屏蔽。
     *
     * <p>三件事缺一件都会让人以为没生效（首页 1.14.18 踩过）：
     * <ol>
     *   <li>写进排除名单；</li>
     *   <li>清扫描缓存并**立刻重扫**（只弹「重新扫描后生效」的话，
     *       条目会一直挂在原地，用户分不清是生效了还是没点中）；</li>
     *   <li>给一条带「撤销」的提示 —— 屏蔽是单向门，条目当场从列表消失，
     *       想反悔得先想到去设置里翻。</li>
     * </ol>
     */
    private void doExcludeFolder(final PdfGrouping.Group g) {
        Prefs.addExcluded(g.path, Prefs.SCOPE_COMIC);
        // 缓存是「扫描结果」，不含排除信息；不清掉的话重扫前它还会被读出来
        ScanCache.clear(ctx.getApplicationContext());
        if (ctx instanceof MainActivity) {
            final MainActivity act = (MainActivity) ctx;
            act.showUndo("已屏蔽「" + g.title + "」", () -> {
                Prefs.removeExcluded(g.path, Prefs.SCOPE_COMIC);
                act.rescanLibraryNow();
                act.toast("已恢复");
            });
        } else {
            toast("已屏蔽「" + g.title + "」");
        }
        rescanLibrary();
    }

    /**
     * 排除名单是首页与漫画页共用的，所以两页一起重扫。
     *
     * <p>为什么不只调本页的 {@link #rescanNow()}：在漫画页屏蔽一个目录之后，
     * 首页「全部」里那些 PDF 也一并该消失（{@link Util#walk} 是同一趟遍历）——
     * 不刷新的话切回首页还能看见，用户会以为屏蔽只对漫画生效。
     */
    private void rescanLibrary() {
        if (ctx instanceof MainActivity) ((MainActivity) ctx).rescanLibraryNow();
        else rescanNow();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    /**
     * 把「图片文件夹书」（data 里的目录条目）包成一次性 Group，复用屏蔽菜单。
     *
     * <p>只填 {@code path} / {@code title} / {@code files} 三个字段：屏蔽逻辑只用
     * 路径，其余（封面、本数、排序）是列表渲染才要的，这里填了也没人看。
     */
    private PdfGrouping.Group asFolderGroup(File dir) {
        PdfGrouping.Group g = new PdfGrouping.Group();
        g.path = dir.getAbsolutePath();
        g.title = Util.displayName(g.path);
        g.files.add(dir);
        return g;
    }

    /** 比较目录路径用：去掉末尾斜杠，`a/` 与 `a` 视为同一个 */
    private static String norm(String s) {
        if (s == null) return "";
        int e = s.length();
        while (e > 1 && s.charAt(e - 1) == '/') e--;
        return s.substring(0, e);
    }

    /**
     * 重扫一次（屏蔽 / 取消屏蔽文件夹之后调用）。
     *
     * <p>不在这里把 {@code cache} 置空：{@code startScan} 内部有
     * {@code if (scanning) return}，万一正好有一次扫描在跑，置空会让「全部」
     * 停在空视图上等下一次扫描。扫描结束时它自己会 {@code apply()} +
     * {@code broadcast()}，两页一起换上新结果。
     */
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

    /** 面包屑文字：全部 / A / B */
    private String crumb() {
        StringBuilder sb = new StringBuilder("书库");
        for (PdfGrouping.Group g : path) {
            if (g.title != null && !g.title.isEmpty()) sb.append(" / ").append(g.title);
        }
        return sb.toString();
    }

    /**
     * 按 {@link PdfGrouping} 摆书库，和小说一样保留收纳全部书籍的单一目录入口：
     *
     * <ul>
     *   <li>根层：库根的直接子目录各一条（含子目录的本数一并计入），库里散落的
     *       文件直接显示；图片漫画作为一本书，不作为导航目录；</li>
     *   <li>进去以后：这一层的子目录 + 「本目录文件」；没有子目录就直接铺文件；</li>
     *   <li>标题里的「下载 / 文档」只在根层翻译，进层级后一律原样显示。</li>
     * </ul>
     *
     * <p>1.17.5 曾把漫画简化成「两层、进去就整棵摊平」，看着和 PDF 不是一回事，
     * 现在仍保留多级浏览。
     */
    private boolean autoEnteredRoot;

    private void buildFolderLevel(List<File> src) {
        libRoot = PdfGrouping.scanDisplayRoot(src, Prefs.scanRoot(Prefs.SCOPE_COMIC),
                new File(Util.canonicalPath(android.os.Environment.getExternalStorageDirectory().getAbsolutePath())));
        entries = PdfGrouping.build(src, libRoot, true);
        sanitizePath();
        if (path.isEmpty()) {
            folders.addAll(PdfGrouping.rootFolders(entries, libRoot));
            // 库根只有一条且就是散文件 → 直接铺出来，别让用户多点一层
            if (folders.isEmpty() && entries.size() == 1) {
                data.addAll(entries.get(0).files);
            }
            // 1.21.0：库根里直接躺着的书（含图片文件夹）也直接铺，不包一张目录卡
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
        Util.sortComics(data, sortMode);
    }

    /**
     * 把「本目录文件」那张卡拆掉，文件直接铺到九宫格里（1.21.0）。
     *
     * <p>图片文件夹本身也是书，一个目录里常常「几本散书 + 几个子文件夹」；
     * 再包一层「本目录文件」等于每层多点一次，且那个标题读起来像内部术语。
     */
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

    /**
     * 用刚扫出来的树对齐 {@link #path}。
     *
     * <p>{@code Group} 里的文件是**快照**：删除、重扫之后旧对象仍抱着已被删掉的文件，
     * 直接拿它渲染会把删掉的书又列出来（1.18.1 审查发现的 bug）。
     * 这里按目录路径逐级在新树里找回对应 Group；某一级没了就停在上一级。
     */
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

    // ============================================================
    //  数据
    // ============================================================

    private List<File> sourceList() {
        List<File> out = new ArrayList<>();
        if (mode == MODE_ALL) return cache == null ? Collections.emptyList() : cache;
        // 收藏页的数据源是收藏集合（1.24.19），不是最近列表 ——
        // 一本书被移出最近，收藏还在；反过来收藏里的书也不进最近。
        List<String> raw = Prefs.splitPathList(mode == MODE_FAV
                ? Prefs.getFavRaw(Prefs.FAV_SCOPE_COMIC)
                : Prefs.getComicRecentRaw());
        for (String p : raw) {
            if (p == null || p.isEmpty() || Prefs.isTransientPath(p) || Prefs.isExcluded(p, Prefs.SCOPE_COMIC)) continue;
            File f = new File(p);
            if (!f.exists()) {
                if (mode == MODE_FAV) out.add(f);
            }
            else if (f.isFile()) {
                if (Util.isComicContainerName(p)) out.add(f);
            } else if (f.isDirectory() && (imageCounts.containsKey(p) || Prefs.keepPartialComic(p)
                    || (cache == null && ImageFolder.isComicFolder(f)))) {
                out.add(f);   // 1.21.0：图片文件夹也记在「最近」
            }
        }
        return out;
    }

    /** 筛选条文字、条数与选中态；判据与首页一致（末页算读完） */
    @Override public View recentHeader() { return recentHeader; }
    @Override public int[] recentCounts() { return filterCounts; }
    @Override public boolean showRecentFilters() { return !selecting; }

    private List<File> applyRecentFilter(List<File> all) {
        int reading = 0, finished = 0;
        List<File> out = new ArrayList<>();
        int sel = recentFilter;
        for (File f : all) {
            Prefs.Progress pr = Prefs.getProgress(f.getAbsolutePath());
            boolean done = pr != null && pr.finished();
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

    private boolean loadingSizes;

    /** 冷启动先进入收藏页时，还没有书库扫描提供的目录大小。 */
    private boolean prepareFolderSizes(List<File> src) {
        if (mode != MODE_FAV || sortMode != SORT_SIZE) return true;
        if (loadingSizes) return false;
        List<File> missing = new ArrayList<>();
        for (File file : src) {
            if (!ImageFolder.hasSize(file) && FileStatCache.of(file).isDirectory) missing.add(file);
        }
        if (missing.isEmpty()) return true;
        loadingSizes = true;
        showLoading("正在统计漫画大小…", "");
        new Thread(() -> {
            for (File file : missing) {
                try { ImageFolder.totalBytes(file); }
                catch (SecurityException ignored) { ImageFolder.rememberBytes(file, -1); }
            }
            ui.post(() -> {
                loadingSizes = false;
                if (isAttachedToWindow()) rebuild();
            });
        }, "comic-favorite-sizes").start();
        return false;
    }

    private void rebuild() {
        // ⚠️ 只有「全部」依赖扫描结果。收藏/最近的数据源是 Prefs，
        // 扫描没回来也该照常画（否则冷启动后先进收藏页是一片空白）。
        if (cache == null && mode == MODE_ALL) return;
        // 这一次重建用的进度快照（1.21.4）：放在最前面，后面每条 return 分支
        // 也算「已按这个版本画过」，不然空列表会让 refreshIfStale 每次重扫一遍。
        seenProgressSeq = Prefs.progressVersion();
        if (mode == MODE_RECENT) renderedRecentRaw = Prefs.getComicRecentRaw();
        if (mode == MODE_FAV) renderedFavRaw = Prefs.getFavRaw(Prefs.FAV_SCOPE_COMIC);
        boolean folderMode = mode == MODE_ALL;
        boolean searching = folderMode && !searchQuery.isEmpty();
        boolean filtering = folderMode && statusFilter != LibraryToolbar.STATUS_ALL;
        List<File> src = (searching || filtering) ? cache : sourceList();
        if (!prepareFolderSizes(src)) return;
        // ⚠️ 只有「最近」有在读/已读筛选。收藏不筛（主人 2026-11-21 要求）——
        // 页面上只标出读到哪，不按进度藏条目。
        if (mode == MODE_RECENT) src = applyRecentFilter(src);
        data.clear();
        folders.clear();
        if (searching || filtering) {
            if (searching) {
                data.addAll(searchIndex.find(cache, sortMode, src,
                        files -> Util.sortComics(files, sortMode), searchQuery));
            } else {
                data.addAll(src);
                Util.sortComics(data, sortMode);
            }
            if (!path.isEmpty()) {
                String directory = path.get(path.size() - 1).path;
                data.removeIf(file -> !LibrarySearch.isWithin(file, directory));
            }
            if (filtering) {
                data.removeIf(file -> !LibraryToolbar.matchesProgress(
                        Prefs.getProgress(file.getAbsolutePath()), statusFilter));
            }
        } else if (folderMode) {
            buildFolderLevel(src);
        } else {
            data.addAll(src);
            // 「最近」保留阅读器写入的顺序；名称、修改时间等排序只用于书库和收藏。
            if (mode == MODE_FAV) {
                Util.sortComics(data, sortMode);
                List<File> displayed = missingGroup.arrange(data, File::getAbsolutePath);
                data.clear();
                data.addAll(displayed);
            }
        }

        // 数据行数已经变化，先通知两个适配器，再切换可见性/焦点；空态也不能漏。
        // https://developer.android.com/reference/android/widget/BaseAdapter#notifyDataSetChanged()
        adapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();

        // 面包屑：和 PDF「全部」一样，进了层级才出现
        backBar.show(folderMode && !path.isEmpty() ? crumb() : null);

        if ((searching || filtering) && data.isEmpty()) {
            headerLeft.setText((searching ? "找到 " : "筛选 ") + "0 本");
            selBtn.setVisibility(View.GONE);
            sortBtn.setVisibility(View.VISIBLE);
            layoutBtn.setVisibility(View.VISIBLE);
            showState("没有匹配的漫画", searching ? "换个书名关键词试试。" : "该阅读状态下没有漫画。", "清除筛选", () -> {
                if (toolbar != null) {
                    toolbar.clearSearch();
                    toolbar.resetStatusFilter();
                }
            });
            return;
        }
        if (src.isEmpty()) {
            // 计数按页取：收藏数自己，最近数用筛选统计，全部数本次扫描
            headerLeft.setText(mode == MODE_ALL ? MODE_LABEL[mode] + " 0 本"
                    : mode == MODE_FAV ? "收藏 0 本"
                    : "最近 " + filterCounts[Prefs.RECENT_ALL] + " 条");
            if (resumeCard != null) resumeCard.bind(headerLeft, renderedRecentRaw, false, true);
            sortBtn.setVisibility(folderMode ? View.VISIBLE : View.GONE);
            layoutBtn.setVisibility(folderMode ? View.VISIBLE : View.GONE);
            selBtn.setVisibility(View.GONE);
            selBtn.setEnabled(false);
            if (mode == MODE_FAV) {
                showState("还没有收藏的漫画", "阅读时点右上角星标，即可收藏。",
                        "去书库", openLibrary);
            } else if (mode == MODE_ALL) {
                showState("没有找到漫画",
                        Util.scanEmptyHint(Prefs.SCOPE_COMIC, "压缩包：.cbz / .zip / .cb7 / .7z / .cbr / .rar\n"
                                + "也可以直接放图片文件夹（一个目录 ≥5 张图 = 一本）。"),
                        "重新扫描", () -> startScan(true, false));
            } else if (filterCounts[Prefs.RECENT_ALL] > 0) {
                // 「筛掉了」不能说成「还没有最近阅读」，而且筛选条必须留在屏幕上——
                // 它是切回「全部」的唯一入口，跟着空态一起藏掉，用户就真被困住了。
                // （首页 1.13.0 踩过同一个坑，漫画页 1.17.2 又踩了一次。）
                showState(recentFilter == Prefs.RECENT_FINISHED
                                ? "还没有读完的漫画" : "没有在读的漫画",
                        "点上方「全部记录」查看全部最近记录", null, null);
            } else {
                showState("还没有最近阅读", "打开过的漫画会出现在这里。", "去书库", openLibrary);
            }
            return;
        }

        if (folderMode && data.isEmpty() && folders.isEmpty()) {
            // 目录里其实没漫画（例如刚删完）：退回上一级，避免停在空层
            if (!path.isEmpty()) {
                goUp();
                return;
            }
        }

        sortBtn.setVisibility(mode == MODE_ALL ? View.VISIBLE : View.GONE);
        layoutBtn.setVisibility(View.VISIBLE);
        selBtn.setEnabled(!data.isEmpty());
        // 「最近」永远留一个多选入口（要能移出记录）；收藏/全部有空列表时才藏
        selBtn.setVisibility(mode != MODE_ALL || !data.isEmpty() ? View.VISIBLE : View.GONE);
        stateBox.setVisibility(View.GONE);
        syncViewMode();
        int books = data.size();
        for (PdfGrouping.Group folder : folders) books += folder.files.size();
        headerLeft.setText(searching ? "找到 " + books + " 本"
                : mode == MODE_RECENT ? "最近 " + filterCounts[Prefs.RECENT_ALL] + " 条"
                : mode == MODE_FAV ? "收藏 " + src.size() + " 本"
                : "书库 " + books + " 本");
        if (resumeCard != null) {
            String pin = Prefs.resumePin(Prefs.SCOPE_COMIC);
            boolean redundant = data.size() <= 1
                    && (pin.isEmpty() || (data.size() == 1 && pin.equals(data.get(0).getAbsolutePath())));
            resumeCard.bind(headerLeft, renderedRecentRaw, false, redundant);
        }
        restoreShelfScroll();
    }

    private void apply() {
        if (cache == null && mode == MODE_ALL) return;
        rebuild();
    }

    /**
     * 收藏集合变了：让挂在别处的**收藏页**重画（1.24.19）。
     *
     * <p>为什么不走 {@link #broadcast()}：那个会把新缓存推给所有页，
     * 收藏页的数据源根本不是扫描结果，白重建一遍还会丢掉滚动位置。
     */
    private static void notifyFavChanged() {
        for (java.util.Iterator<java.lang.ref.WeakReference<ComicView>> it = LIVE.iterator();
             it.hasNext(); ) {
            ComicView v = it.next().get();
            if (v == null) { it.remove(); continue; }
            if (v.mode == MODE_FAV) v.reloadViewPrefs();
        }
    }

    /** 把新缓存推给所有还挂着的页面（另一个页签也要跟着变） */
    private static void broadcast() {
        // 顺手清掉已被回收的弱引用：页面重建一次就多一条死引用（1.20.0）
        for (java.util.Iterator<java.lang.ref.WeakReference<ComicView>> it = LIVE.iterator();
             it.hasNext(); ) {
            ComicView v = it.next().get();
            if (v == null) {
                it.remove();
                continue;
            }
            v.apply();
        }
    }

    // ============================================================
    //  扫描
    // ============================================================

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // 最近与收藏都是纯 Prefs 驱动的页（数据源是路径集合，不在扫描结果里）：
        // 进页直接画，不摆「正在扫描」那一屏。只有「全部」才依赖扫描（1.24.19）。
        if (mode == MODE_RECENT || mode == MODE_FAV) { rebuild(); return; }
        if (started) return;
        started = true;
        if (!diskLoaded) {
            diskLoaded = true;
            loadDiskThenScan();
        } else if (cache != null) {
            apply();
            refreshIfStale();
        } else {
            refreshIfStale();
        }
    }

    /** 上次重建「最近」时用的原始串；没变就不用重排（1.20.0） */
    private String renderedRecentRaw;
    /** 上次重画收藏页时的原始串（1.24.19，与 renderedRecentRaw 同一套判据） */
    private String renderedFavRaw;

    private boolean favoritesChanged() {
        if (mode == MODE_FAV) {
            // 收藏页也要在集合变化时重画：在别的页面里收藏/取消收藏之后切过来，
            // 不能还停着旧列表。进度版本一起比，行上的「读至 xx%」才跟着更新。
            return seenProgressSeq != Prefs.progressVersion()
                    || !Prefs.getFavRaw(Prefs.FAV_SCOPE_COMIC).equals(renderedFavRaw);
        }
        return false;
    }

    @Override
    public void refreshIfStale() {
        if (mode == MODE_RECENT || mode == MODE_FAV) { reloadViewPrefs(); return; }
        if (cache != null && seenProgressSeq != Prefs.progressVersion()) apply();
        if (scanning) return;
        if (!hasPermission()) {
            showState("需要存储权限", "漫画页需要读取本地文件才能扫描。", "去授权",
                    () -> Util.requestScanPermission(ctx));
            return;
        }
        if (cache == null) {
            // 真的没有任何数据：该显示扫描态，不然是空白页。
            startScan(false, false);
            return;
        }
        List<File> snapshot = cache;
        ScanCache.checkExistingFiles(Prefs.SCOPE_COMIC, snapshot, ui, remaining -> {
            if (!isAttachedToWindow() || cache != snapshot) return;
            if (pendingScroll == null) pendingScroll = ShelfAnchor.capture(shelfList(), null);
            cache = remaining;
            apply();
        });
        boolean old = System.currentTimeMillis() - cacheTime > ScanCache.FRESH_MS;
        // ⚠️ 这条就是「切回本页」的路径（1.24.19）：列表已经显示着，必须静默。
        // 原来这里传 false，语义是「不强制」，但 startScan 无条件 showLoading，
        // 于是每次切回来只要缓存过了 60 秒，列表就被摘掉再贴回。
        if (old || cache.isEmpty()) startScan(false, true);
    }

    @Override
    public void onPermissionResult() {
        if (mode == MODE_RECENT || mode == MODE_FAV) { rebuild(); return; }
        if (hasPermission()) startScan(true, false);
        else showState("需要存储权限", "漫画页需要读取本地文件才能扫描。", "去授权",
                () -> Util.requestScanPermission(ctx));
    }

    private void loadDiskThenScan() {
        final int epoch = ScanCache.rootEpoch(Prefs.SCOPE_COMIC);
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            ScanCache.Snapshot snap = null;
            try { snap = ScanCache.load(app, CACHE_KIND); } catch (Throwable ignored) { }
            final ScanCache.Snapshot s = snap;
            java.util.Map<String, Integer> counts = new java.util.HashMap<>();
            if (s != null) for (File f : s.files) if (f.isDirectory()) {
                counts.put(f.getAbsolutePath(), ImageFolder.totalImages(f));
            }
            ui.post(() -> {
                if (epoch != ScanCache.rootEpoch(Prefs.SCOPE_COMIC) || scanning || deleting || cache != null) return;
                if (s != null) {
                    cache = new ArrayList<>(s.files);
                    cache.removeIf(f -> Prefs.isExcluded(f.getAbsolutePath(), Prefs.SCOPE_COMIC));
                    imageCounts = counts;
                    cacheTime = s.scanTime;
                    apply();
                    broadcast();
                    if (!s.stale && System.currentTimeMillis() - s.scanTime < ScanCache.FRESH_MS) {
                        return;
                    }
                }
                startScan(false, true);   // 列表刚由磁盘快照贴上，后台核对不打扰
            });
        }, "comic-cache").start();
    }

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
     * @param force  true = 真的要扫（点了刷新、删除/屏蔽之后、授权回来）
     * @param silent true = 后台核对：**列表已经显示着就别把它摘掉**，扫完直接换数据。
     *
     * <p>⚠️ 为什么必须有 silent（1.24.19）：原来不管哪条路径进来，这里都无条件
     * {@code showLoading(...)}，它会把 list/grid 一起 {@code setVisibility(GONE)}、
     * 换成「正在扫描漫画…」一屏字。而切回本页时 {@link #refreshIfStale()} 只要
     * 缓存过了 {@code ScanCache.FRESH_MS}（60 秒）就会走一次扫描 —— 于是
     * 「在 PDF 里看久一点，再点漫画」看到的就是整页被摘掉、再贴回来的一下白闪。
     * 用户读作「重新加载了一下」，其实数据一条没变、只是被遮住了。
     *
     * <p>首页那边早就这么干了（{@code FileListView.startScan(silent)} 不碰加载态，
     * 扫完走 {@code browserRef.replaceFiles}），漫画与小说两页当时漏了同一手。
     */
    private void startScan(boolean force, boolean silent) {
        if (scanning || deleting) {
            if (force) scanAgain = true;
            return;
        }
        if (!hasPermission()) {
            showState("需要存储权限", "漫画页需要读取本地文件才能扫描。", "去授权",
                    () -> Util.requestScanPermission(ctx));
            return;
        }
        scanning = true;
        scanSilent = silent;
        if (!silent) showLoading("正在扫描漫画…", "");
        lastProgress = "";
        final long begin = System.currentTimeMillis();
        final int epoch = ScanCache.rootEpoch(Prefs.SCOPE_COMIC);
        new Thread(() -> {
            List<File> found = null;
            java.util.Map<String, Integer> counts = new java.util.HashMap<>();
            final Util.ScanProgress cb = new Util.ScanProgress() {
                @Override public void onProgress(int files, int dirs, String currentDir) {
                    // 静默核对时不刷这行字：stateSub 属于「扫描中」那一屏，
                    // 列表正显示着，写进去也没人看得见，反而会让下次进加载态时
                    // 残留一句上回的进度。
                    if (silent) return;
                    final String msg = "已找到 " + files + " 本 · " + shortDir(currentDir);
                    if (msg.equals(lastProgress)) return;
                    lastProgress = msg;
                    ui.post(() -> stateSub.setText(msg));
                }
                @Override public void onImageFolder(File folder, int images) {
                    counts.put(folder.getAbsolutePath(), images);
                }
                @Override public boolean cancelled() {
                    return !ComicView.this.isAttachedToWindow() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_COMIC);
                }
            };
            try {
                found = Util.scanComic(Util.SCAN_MAX_DEPTH, Util.SCAN_MAX_COUNT, cb);
            } catch (Throwable t) {
                final String m = String.valueOf(t);
                ui.post(() -> {
                    scanning = false;
                    scanSilent = false;
                    if (restartScanIfRequested() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_COMIC)) return;
                    // 静默核对失败**不能**把已经显示着的列表换成一屏错误：
                    // 用户什么都没点，只是切回来，数据还是好的。留一行 Debug 就够。
                    if (silent) {
                        if (Debug.ON) Debug.log("comicScan(silent) 失败: " + m);
                        return;
                    }
                    showState("扫描失败", m, "重试", () -> startScan(true, false));
                });
                return;
            }
            final boolean cancelled = Util.wasCancelled(cb);
            final List<File> result = found;
            if (!cancelled && epoch == ScanCache.rootEpoch(Prefs.SCOPE_COMIC)) {
                FileStatCache.warm(result);
                try { ScanCache.save(ctx.getApplicationContext(), CACHE_KIND, result); }
                catch (Throwable ignored) { }
            }
            ui.post(() -> {
                scanning = false;
                scanSilent = false;
                if (restartScanIfRequested() || epoch != ScanCache.rootEpoch(Prefs.SCOPE_COMIC)) return;
                if (cancelled) return;   // 半截结果不落盘、不展示
                cache = java.util.Collections.unmodifiableList(new ArrayList<>(result));
                imageCounts = counts;
                cacheTime = System.currentTimeMillis();
                if (!isAttachedToWindow()) return;
                apply();
                broadcast();
                if (checkMovedAfterScan) {
                    checkMovedAfterScan = false;
                    if (ctx instanceof MainActivity) ((MainActivity) ctx).offerMovedBooks(Prefs.SCOPE_COMIC, result);
                }
                if (Debug.ON) Debug.log("comicScan: " + result.size() + " 本，用时 "
                        + (cacheTime - begin) + "ms");
            });
        }, "comic-scan").start();
    }

    // ============================================================
    //  状态与工具
    // ============================================================

    /** 排序共用；排布和列数只读取本页的设置 */
    void reloadViewPrefs() {
        int sort = Prefs.getComicSort(), columns = Prefs.getComicCols(mode == MODE_ALL);
        boolean grid = Prefs.isComicGrid(mode == MODE_ALL);
        // 「最近」也要核对文件在系统文件管理器中被移动或还原的情况。
        if (mode != MODE_RECENT && sort == sortMode && columns == cols && grid == gridMode && !favoritesChanged()) return;
        sortMode = sort;
        gridMode = grid;
        cols = columns;
        sortBtn.setText("排序：" + SORT_LABEL[sortMode]);
        if (this.grid.getNumColumns() != cols) this.grid.setNumColumns(cols);
        rebuild();
        LibraryToolbar.updateLayoutButton(layoutBtn, gridMode);
    }

    private void search(String query) {
        if (query.equals(searchQuery)) return;
        pendingScroll = null;
        searchQuery = query;
        rebuild();
        if (gridMode) grid.setSelection(0);
        else list.setSelection(0);
    }

    void finishSearchEditing() {
        if (toolbar != null) toolbar.finishEditing();
    }

    private void toggleLayout() {
        int anchor = gridMode ? grid.getFirstVisiblePosition() : list.getFirstVisiblePosition();
        gridMode = !gridMode;
        Prefs.setComicGrid(mode == MODE_ALL, gridMode);
        syncViewMode();
        if (gridMode) grid.setSelection(anchor);
        else list.setSelection(anchor);
    }

    private void syncViewMode() {
        boolean showing = stateBox.getVisibility() != View.VISIBLE;
        list.setVisibility(showing && !gridMode ? View.VISIBLE : View.GONE);
        grid.setVisibility(showing && gridMode ? View.VISIBLE : View.GONE);
        LibraryToolbar.updateLayoutButton(layoutBtn, gridMode);
    }

    private void showLoading(String title, String sub) {
        if (pendingScroll == null && shelfList().getVisibility() == View.VISIBLE) {
            pendingScroll = ShelfAnchor.capture(shelfList(), null);
        }
        stateBox.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        grid.setVisibility(View.GONE);
        stateTitle.setText(title);
        stateSub.setText(sub);
        stateAction.setVisibility(View.GONE);
        headerLeft.setText("扫描中…");
        sortBtn.setVisibility(mode == MODE_ALL ? View.VISIBLE : View.GONE);
        layoutBtn.setVisibility(mode == MODE_ALL ? View.VISIBLE : View.GONE);
        selBtn.setVisibility(View.GONE);
        backBar.show(mode == MODE_ALL && !path.isEmpty() ? crumb() : null);
    }

    private void showState(String title, String sub, String action, Runnable onClick) {
        stateBox.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        grid.setVisibility(View.GONE);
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

    private boolean hasPermission() {
        return Util.hasAllFiles(ctx);
    }

    private static String shortDir(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(i + 1) : path;
    }

    /** 阅读器打开成功后只更新漫画自己的「最近」，包括阅读中切卷。 */
    static void pushRecent(String path) {
        List<String> list = Prefs.splitPathList(Prefs.getComicRecentRaw());
        list.remove(path);
        list.add(0, path);
        int max = Prefs.getRecentCount();
        while (list.size() > max) list.remove(list.size() - 1);
        Prefs.setComicRecentRaw(Prefs.joinPathList(list));
        Prefs.setOpenTime(path, System.currentTimeMillis());
    }

    private void open(File f) {
        if (mode != MODE_ALL && f != null && !f.exists() && ctx instanceof MainActivity) {
            ((MainActivity) ctx).offerRelocate(f.getAbsolutePath(), Prefs.SCOPE_COMIC);
            return;
        }
        if (f == null || (!f.isFile() && !f.isDirectory())) {
            Toast.makeText(ctx, "文件不存在或已被移动", Toast.LENGTH_SHORT).show();
            startScan(true, false);
            return;
        }
        finishSearchEditing();
        returnAnchor = ShelfAnchor.capture(shelfList(), f.getAbsolutePath());
        if (ctx instanceof MainActivity) {
            ((MainActivity) ctx).openPdf(f.getAbsolutePath());
        }
    }

    /**
     * 列表副标题里的进度后缀（1.21.4）：{@code "  ·  读至 62%"} / {@code "  ·  ✓ 已读"}。
     *
     * <p>没进度、或用户在「更多」里关掉「显示阅读进度」时返回空串——
     * 副标题仍要照常显示大小/格式，不能整行空着。
     */
    private static String imageSummary(String path) {
        Integer count = imageCounts.get(path);
        return count == null ? "图片漫画" : "图片漫画 · " + count + " 张";
    }

    private String bookSubtitle(File f, boolean showRecentProgress) {
        FileStatCache.Stat s = FileStatCache.of(f);
        if (!s.exists) return ShelfText.MISSING;
        String format = s.isDirectory ? imageSummary(f.getAbsolutePath()) : extOf(f);
        String progress = showRecentProgress && mode != MODE_ALL ? ShelfText.pageProgress(f.getAbsolutePath()) : null;
        return ShelfText.recent(f, format, progress);
    }

    /**
     * 网格第三行的进度（1.21.4）：文案与 PDF 文件夹页一致，没数据整行藏掉。
     *
     * <p>「✓ 已读」用主色，在一屏封面里比灰色更容易扫出来。
     */
    private void bindProgress(TextView tv, String path) {
        if (!Prefs.isShowProgress()) { tv.setVisibility(View.GONE); return; }
        Prefs.Progress p = Prefs.getProgress(path);
        String label = p == null ? null : p.label();
        if (label == null) { tv.setVisibility(View.GONE); return; }
        tv.setVisibility(View.VISIBLE);
        tv.setText(label);
        tv.setTextColor(p.finished() ? Palette.primary(ctx) : Palette.textSub(ctx));
    }

    private void bindCover(ImageView iv, String path, int targetW) {
        iv.setTag(path);
        iv.clearColorFilter();
        Bitmap hit = ThumbLoader.peek(path, targetW);
        if (hit != null) {
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(hit);
        } else {
            iv.setImageResource(R.drawable.ic_comic);
            iv.setColorFilter(Palette.accent(ctx));
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            if (!FileStatCache.of(path).exists) return;
            ThumbLoader.load(path, targetW, (p, bm) -> {
                // ListView/GridView 会复用：旧回调晚到时不能画到别的书上
                if (bm == null || !p.equals(iv.getTag())) return;
                iv.clearColorFilter();
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(bm);
            });
        }
    }

    private String extOf(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot >= 0 ? n.substring(dot + 1).toUpperCase(Locale.US) : "";
    }

    // ============================================================
    //  适配器
    // ============================================================

    /**
     * 列表行的底色（1.24.17 / 1.24.18）：与 PDF 列表用同一套——圆角卡片 + 按压水波纹，
     * 多选时未选中的行淡化到 0.76。
     *
     * <p>原来是 {@code setBackgroundColor(rowBg)} 的通栏白条：没有圆角、没有按压反馈，
     * 三个书架摆一起就显得漫画、小说这两栏比 PDF 平。改成卡片以后行与行之间
     * 有 1dp 分隔线，视觉节奏跟 PDF 一致。
     *
     * <p>1.24.17 只改了「全部」，「最近」保持通栏；主人看了实机后要求「最近也改成
     * 圆角卡片」，1.24.18 就把两页合并成一套卡片行。瓦片（{@code gridMode}）不受影响。
     *
     * <p>⚠️ 用 {@code setBackground} 而不是 {@code setBackgroundColor}：后者会把
     * RippleDrawable 整个换掉（按压反馈当场消失）。这也是 PDF 那边一直用
     * {@code Ui.touch} 的原因。
     */
    private void bindRowBg(View row, boolean checked, boolean inSelection) {
        Ui.shelfCard(row, checked, 16);
        row.setActivated(checked);
        row.setAlpha(inSelection && !checked ? 0.76f : 1f);
    }

    /**
     * 列表行的整行无障碍描述（1.24.18，与 PDF 首页同一口径）。
     *
     * <p>子控件（封面 / 书名 / 副标题 / 箭头 / 勾选位）一律标成
     * {@code IMPORTANT_FOR_ACCESSIBILITY_NO}，否则 TalkBack 会把它们逐个念一遍。
     */
    private static void bindRowA11y(View row, String desc, View... children) {
        row.setContentDescription(desc);
        row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        for (View ch : children) {
            if (ch != null) ch.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }


    private final class ComicAdapter extends BaseAdapter {
        @Override public int getCount() { return folders.size() + data.size(); }
        @Override public Object getItem(int i) {
            return i < folders.size() ? folders.get(i) : data.get(i - folders.size());
        }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            ImageView cover;
            TextView name;
            TextView sub;
            TextView chev;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                // 1.22.0：封面被包进 FrameLayout（叠「新」角标），控件一律
                // findViewById 找回，不依赖 getChildAt 下标——复用旧条目时
                // 结构变了下标就会错位（曾把勾选图标画到副标题位置的坑）。
                android.widget.FrameLayout coverBox =
                        (android.widget.FrameLayout) row.getChildAt(0);
                cover = (ImageView) coverBox.getChildAt(0);
                LinearLayout col = (LinearLayout) row.getChildAt(1);
                name = (TextView) col.getChildAt(0);
                sub = (TextView) col.getChildAt(1);
                chev = (TextView) row.findViewById(R.id.chevron);
            } else {
                row = new LinearLayout(ctx);
                row.setOrientation(HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                // 内边距（1.24.18）：列表行统一成 PDF 那套卡片尺寸（13/10），
                // 「最近」「全部」两页都用同一组值——1.24.17 只改了「全部」，
                // 主人随后要求「最近」也一起改成圆角卡片，于是两页合并成一套。
                row.setPadding(Ui.dp(ctx, 13),
                        Ui.dp(ctx, 10),
                        Ui.dp(ctx, 13),
                        Ui.dp(ctx, 10));

                // 封面容器：封面 + 左上角「新」角标（1.22.0）
                android.widget.FrameLayout coverBox = new android.widget.FrameLayout(ctx);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                        Ui.dp(ctx, 42), Ui.dp(ctx, 54));
                ip.rightMargin = Ui.dp(ctx, 12);
                row.addView(coverBox, ip);

                // 封面槽位用 FolderThumb：文件条目走 ImageView 那套（封面），
                // 文件夹条目用它的拼贴模式（1.23.0）。继承 ImageView，
                // 所以下面的 setScaleType / setImageResource 等调用全都照旧可用。
                cover = new FolderThumb(ctx);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                coverBox.addView(cover, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                TextView badge = Ui.newBadge(ctx);
                badge.setId(R.id.badge_new);
                android.widget.FrameLayout.LayoutParams blp =
                        new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                Gravity.TOP | Gravity.START);
                blp.leftMargin = Ui.dp(ctx, 2);
                blp.topMargin = Ui.dp(ctx, 2);
                coverBox.addView(badge, blp);

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(VERTICAL);
                row.addView(col, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                // 字号（1.24.18）：两页统一 14/11、标题最多两行——卡片行的高度由
                 // 这组值定下来，和 PDF 两页一致。
                name = Ui.text(ctx, "", 14, Palette.textMain(ctx));
                name.setMaxLines(2);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                sub = Ui.text(ctx, "", 11, Palette.textSub(ctx));
                sub.setPadding(0, Ui.dp(ctx, 4), 0, 0);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                col.addView(name);
                col.addView(sub);

                chev = Ui.text(ctx, "›", 20, Palette.textSub(ctx));
                chev.setId(R.id.chevron);
                chev.setPadding(Ui.dp(ctx, 8), 0, 0, 0);
                chev.setVisibility(View.GONE);
                row.addView(chev);
            }

            if (position < folders.size()) {
                PdfGrouping.Group fd = folders.get(position);
                bindRowBg(row, false, false);
                // 文件夹行 = 微缩拼贴（1.23.0）：主图 + 右上两张小图 + 左下文件夹徽章。
                // 既有内容预览，又和「单一封面」的书条目一眼分开。
                cover.setColorFilter(null);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setBackgroundColor(Palette.tint(ctx));
                if (cover instanceof FolderThumb) {
                    ((FolderThumb) cover).setGroup(fd, Palette.tint(ctx));
                }
                // 文件夹不是书：角标一律藏掉（复用条目可能残留 VISIBLE）
                Ui.bindNewBadge(row.findViewById(R.id.badge_new), null);
                name.setText(fd.title);
                sub.setText(fd.files.size() + " 本漫画");
                chev.setVisibility(View.VISIBLE);
                row.setOnClickListener(v -> enterFolder(fd));
                // 长按文件夹 = 屏蔽它（1.21.7）。书的长按仍是进多选，见下面那段。
                row.setOnLongClickListener(v -> {
                    showFolderMenu(fd);
                    return true;
                });
                bindRowA11y(row, fd.title + "，" + fd.files.size() + " 本漫画，文件夹",
                        cover, name, sub, chev, row.findViewById(R.id.badge_new));
                return row;
            }

            File f = data.get(position - folders.size());
            final String path = f.getAbsolutePath();
            boolean on = selected.contains(path);
            bindRowBg(row, selecting && on, selecting);
            chev.setVisibility(View.GONE);

            name.setText(Util.displayName(path));
            sub.setText(bookSubtitle(f, true));

            bindCover(cover, path, Ui.dp(ctx, 120));
            // 复用条目可能刚当过文件夹格：把图标块的底色还原成透明（1.22.0）
            cover.setBackgroundColor(0);
            // 「新」角标（1.22.0）：复用条目必须每次重绑
            Ui.bindNewBadge(row.findViewById(R.id.badge_new), f);

            row.setOnClickListener(v -> {
                if (selecting) toggleSelect(path); else open(f);
            });
            row.setOnLongClickListener(v -> {
                if (selecting) return true;
                showBookActions(f);
                return true;
            });
            String a11y = Util.displayName(path) + "，" + Util.speakable(sub.getText());
            if (selecting) a11y += on ? "，已选中" : "，未选中";
            bindRowA11y(row, a11y, cover, name, sub, chev, row.findViewById(R.id.badge_new));
            return row;
        }
    }

    /** 两列/三列封面网格；文件夹在网格里是文件夹图标 + 本数。 */
    private final class GridAdapter extends BaseAdapter {
        @Override public int getCount() { return folders.size() + data.size(); }
        @Override public Object getItem(int i) {
            return i < folders.size() ? folders.get(i) : data.get(i - folders.size());
        }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout cell;
            ImageView cover;
            TextView name;
            TextView sub;
            TextView prog;
            int cellW = (getWidth() - Ui.dp(ctx, 32) - (cols - 1) * Ui.dp(ctx, 12)) / cols;
            if (cellW <= 0) cellW = Ui.dp(ctx, 150);
            int coverH = cellW * 4 / 3;
            if (convertView instanceof LinearLayout) {
                cell = (LinearLayout) convertView;
                // 1.22.0：封面被包进 FrameLayout（叠「新」角标），从容器里取
                android.widget.FrameLayout coverBox =
                        (android.widget.FrameLayout) cell.getChildAt(0);
                cover = (ImageView) coverBox.getChildAt(0);
                name = (TextView) cell.getChildAt(1);
                sub = (TextView) cell.getChildAt(2);
                prog = (TextView) cell.getChildAt(3);
                ViewGroup.LayoutParams lp = cover.getLayoutParams();
                if (lp.width != cellW || lp.height != coverH) {
                    lp.width = cellW;
                    lp.height = coverH;
                    cover.setLayoutParams(lp);
                }
            } else {
                cell = new LinearLayout(ctx);
                cell.setOrientation(VERTICAL);

                // 封面容器：封面 + 左上角「新」角标（1.22.0）
                android.widget.FrameLayout coverBox = new android.widget.FrameLayout(ctx);
                cover = new FolderThumb(ctx);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setBackground(Ui.rect(Palette.thumbBg(ctx), Ui.dp(ctx, 8)));
                coverBox.addView(cover, new LinearLayout.LayoutParams(cellW, coverH));

                TextView badge = Ui.newBadge(ctx);
                badge.setId(R.id.badge_new);
                android.widget.FrameLayout.LayoutParams blp =
                        new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                Gravity.TOP | Gravity.START);
                blp.leftMargin = Ui.dp(ctx, 3);
                blp.topMargin = Ui.dp(ctx, 3);
                coverBox.addView(badge, blp);

                coverBox.setBackground(Ui.rect(Palette.mediaBackground(ctx, Prefs.SCOPE_COMIC), Ui.dp(ctx, 12)));
                coverBox.setClipToOutline(true);
                PageMotion.coverHover(coverBox, 7f);
                cell.addView(coverBox);

                name = Ui.text(ctx, "", 13, Palette.textMain(ctx));
                name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 7), Ui.dp(ctx, 2), 0);
                cell.addView(name);

                sub = Ui.text(ctx, "", 11, Palette.textSub(ctx));
                sub.setSingleLine(true);
                sub.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2), 0);
                cell.addView(sub);

                // 第三行：阅读进度（1.21.4）。塞进 sub 会被 END 截断吃掉的，
                // 单独一行不挤占文件名，版式与 PDF 文件夹页的网格一致。
                prog = Ui.text(ctx, "", 10.5f, Palette.textSub(ctx));
                prog.setSingleLine(true);
                prog.setGravity(Gravity.CENTER);
                prog.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2), 0);
                cell.addView(prog);
            }

            if (position < folders.size()) {
                PdfGrouping.Group fd = folders.get(position);
                cell.setBackgroundColor(0);
                cover.setAlpha(1f);
                // 文件夹格 = 微缩拼贴（1.23.0）：与 PDF「全部」同一套口径，
                // 既有内容预览，又与「单一封面」的书格一眼分开。
                cover.setColorFilter(null);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setBackground(Ui.rect(Palette.tint(ctx), Ui.dp(ctx, 8)));
                if (cover instanceof FolderThumb) {
                    ((FolderThumb) cover).setGroup(fd, Palette.tint(ctx));
                }
                // 文件夹不是书：角标一律藏掉
                Ui.bindNewBadge(cell.findViewById(R.id.badge_new), null);
                name.setText(fd.title);
                sub.setText(fd.files.size() + " 本漫画");
                prog.setVisibility(View.GONE);   // 文件夹不是一本书，没有进度
                cell.setOnClickListener(v -> enterFolder(fd));
                // 长按文件夹 = 屏蔽它（1.21.7）
                cell.setOnLongClickListener(v -> {
                    showFolderMenu(fd);
                    return true;
                });
                return cell;
            }

            File f = data.get(position - folders.size());
            final String path = f.getAbsolutePath();
            boolean on = selected.contains(path);
            cell.setBackgroundColor(selecting && on ? Palette.selRowBg(ctx) : 0);
            cover.setAlpha(selecting && on ? 0.55f : 1f);

            name.setText(Util.displayName(path));
            sub.setText(bookSubtitle(f, false));
            bindProgress(prog, path);
            // 「新」角标（1.22.0）：目录型书用目录 mtime 判定，压缩包用文件 mtime
            Ui.bindNewBadge(cell.findViewById(R.id.badge_new), f);

            bindCover(cover, path, Ui.dp(ctx, 220));
            // 复用条目可能刚当过文件夹格：把图标块的 tint 底还原成缩略图底（1.22.0）
            cover.setBackground(Ui.rect(Palette.thumbBg(ctx), Ui.dp(ctx, 8)));

            cell.setOnClickListener(v -> {
                if (selecting) toggleSelect(path); else open(f);
            });
            cell.setOnLongClickListener(v -> {
                if (selecting) return true;
                showBookActions(f);
                return true;
            });
            return cell;
        }
    }
}
