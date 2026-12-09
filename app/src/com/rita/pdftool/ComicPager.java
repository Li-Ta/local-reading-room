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
 * <p>「最近」本身是三个真实页（在读 / 已读 / 全部），共用同一个标签；
 * 收藏是独立一页，夹在最近与全部之间，左右滑动与点标签都能到达。
 */
public class ComicPager extends ComicBase {

    private static final String[] TAB_LABEL = {"最近", "收藏", "书库"};

    private final ComicView[] pages = new ComicView[ShelfSwipeOrder.PAGE_COUNT];
    private final TextView[] tabs = new TextView[TAB_LABEL.length];
    private SwipePager pager;

    public ComicPager(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.canvasBg(c));

        LibraryToolbar.addShelfTabs(this, TAB_LABEL, tabs, this::selectWorkspaceTab);

        pager = new SwipePager(c);
        int initial = ShelfSwipeOrder.pageForTab(0, Prefs.getComicRecentFilter());
        pager.setAdapter(i -> {
            // ⚠️ 三分支，不能再写成「是最近就是最近，否则全部」——
            // 收藏页既不是最近也不是全部，它有自己的数据源（1.24.19）。
            int mode = ShelfSwipeOrder.isRecent(i) ? ComicView.MODE_RECENT
                    : ShelfSwipeOrder.isFavorites(i) ? ComicView.MODE_FAV
                    : ComicView.MODE_ALL;
            ComicView view = new ComicView(c, mode, i, pager::refreshShelfChrome,
                    () -> pager.setCurrentItem(ShelfSwipeOrder.LIBRARY, true));
            pages[i] = view;
            return view;
        }, ShelfSwipeOrder.PAGE_COUNT, initial);
        pager.setShelfPages(i -> {
            if (pages[i] != null) pages[i].reloadViewPrefs();
        });
        pager.setOnPageChanged(i -> {
            if (ShelfSwipeOrder.isRecent(i)) Prefs.setComicRecentFilter(i);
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
        ComicView all = pages[ShelfSwipeOrder.LIBRARY];
        if (all != null) all.finishSearchEditing();
    }

    void refreshWorkspaceShelf() {
        ComicView library = pages[ShelfSwipeOrder.LIBRARY];
        if (library != null) library.refreshAndFindMoved();
        else rescanNow();
        refreshIfStale();
    }

    private void paintTabs() {
        int selected = ShelfSwipeOrder.tab(pager.getCurrentItem());
        for (int i = 0; i < tabs.length; i++) Ui.pill(getContext(), tabs[i], i == selected);
    }

    private ComicView current() { return pages[pager.getCurrentItem()]; }

    @Override
    public void refreshIfStale() {
        for (ComicView p : pages) {
            if (p != null) p.refreshIfStale();
        }
    }

    @Override
    public void onPermissionResult() {
        for (ComicView p : pages) {
            if (p != null) p.onPermissionResult();
        }
    }

    void restoreAfterReading() { current().restoreAfterReading(); }

    @Override
    public boolean onBack() {
        ComicView p = current();
        return p != null && p.onBack();
    }

    @Override
    public void rescanNow() {
        ComicView all = pages[ShelfSwipeOrder.LIBRARY];
        if (all != null) all.rescanNow();
        else ComicView.invalidateScan(getContext());
    }
    int workspaceTab() { return ShelfSwipeOrder.tab(pager.getCurrentItem()); }
    void selectWorkspaceTab(int tab) { pager.setCurrentItem(ShelfSwipeOrder.pageForTab(tab, Prefs.getComicRecentFilter()), false); }

}
