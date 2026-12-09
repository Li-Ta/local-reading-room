package com.rita.pdftool;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 五个真实分页，顶栏三个标签：最近 / 收藏 / 全部（1.24.19）。
 *
 * <p>与漫画页同一套页序（{@link ShelfSwipeOrder}）：最近三页共用一个标签，
 * 收藏独立一页夹在中间，全部在最后。左右滑动与点标签都能到达。
 */
public class NovelPager extends NovelBase {

    private static final String[] TAB_LABEL = {"最近", "收藏", "书库"};

    private final NovelView[] pages = new NovelView[ShelfSwipeOrder.PAGE_COUNT];
    private final TextView[] tabs = new TextView[TAB_LABEL.length];
    private SwipePager pager;

    public NovelPager(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.canvasBg(c));

        LibraryToolbar.addShelfTabs(this, TAB_LABEL, tabs, this::selectWorkspaceTab);

        pager = new SwipePager(c);
        int initial = ShelfSwipeOrder.pageForTab(0, Prefs.getNovelRecentFilter());
        pager.setAdapter(i -> {
            // 三分支：收藏页既不是最近也不是全部，它读 fav_novel（1.24.19）
            int mode = ShelfSwipeOrder.isRecent(i) ? NovelView.MODE_RECENT
                    : ShelfSwipeOrder.isFavorites(i) ? NovelView.MODE_FAV
                    : NovelView.MODE_ALL;
            NovelView view = new NovelView(c, mode, i, pager::refreshShelfChrome,
                    () -> pager.setCurrentItem(ShelfSwipeOrder.LIBRARY, true));
            pages[i] = view;
            return view;
        }, ShelfSwipeOrder.PAGE_COUNT, initial);
        pager.setShelfPages(i -> {
            if (pages[i] != null) pages[i].reloadViewPrefs();
        });
        pager.setOnPageChanged(i -> {
            if (ShelfSwipeOrder.isRecent(i)) Prefs.setNovelRecentFilter(i);
            paintTabs();
            for (int k = 0; k < pages.length; k++) {
                if (k != i && pages[k] != null) {
                    pages[k].finishSearchEditing();
                    pages[k].exitSelection();
                }
            }
        });
        addView(pager, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        paintTabs();
        pager.refreshShelfChrome();
    }

    void finishSearchEditing() {
        NovelView all = pages[ShelfSwipeOrder.LIBRARY];
        if (all != null) all.finishSearchEditing();
    }

    void refreshWorkspaceShelf() {
        NovelView library = pages[ShelfSwipeOrder.LIBRARY];
        if (library != null) library.refreshAndFindMoved();
        else rescanNow();
        refreshIfStale();
    }

    private void paintTabs() {
        int selected = ShelfSwipeOrder.tab(pager.getCurrentItem());
        // 刷新只对「全部」有意义：最近与收藏的数据源是 Prefs，扫描不会改动它们
        for (int i = 0; i < tabs.length; i++) Ui.pill(getContext(), tabs[i], i == selected);
    }

    private NovelView current() { return pages[pager.getCurrentItem()]; }

    @Override
    public void refreshIfStale() {
        for (NovelView p : pages) {
            if (p != null) p.refreshIfStale();
        }
    }

    @Override
    public void onPermissionResult() {
        for (NovelView p : pages) {
            if (p != null) p.onPermissionResult();
        }
    }

    void restoreAfterReading() { current().restoreAfterReading(); }

    @Override
    public boolean onBack() {
        NovelView p = current();
        return p != null && p.onBack();
    }

    @Override
    public void rescanNow() {
        NovelView all = pages[ShelfSwipeOrder.LIBRARY];
        if (all != null) all.rescanNow();
        else NovelView.invalidateScan(getContext());
    }
    int workspaceTab() { return ShelfSwipeOrder.tab(pager.getCurrentItem()); }
    void selectWorkspaceTab(int tab) { pager.setCurrentItem(ShelfSwipeOrder.pageForTab(tab, Prefs.getNovelRecentFilter()), false); }

}
