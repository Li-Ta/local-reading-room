package com.rita.pdftool;

public final class ShelfSwipeOrderTest {
    private static void eq(int expected, int actual, String message) {
        if (expected != actual) throw new AssertionError(message + " expected=" + expected + " actual=" + actual);
        System.out.println("  ✓ " + message);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("  ✓ " + message);
    }

    public static void main(String[] args) {
        int reading = ShelfSwipeOrder.pageForTab(0, Prefs.RECENT_READING);
        int finished = ShelfSwipeOrder.target(reading, true);
        eq(reading + 1, finished, "在读与已读是相邻的独立页面");
        eq(Prefs.RECENT_FINISHED, finished, "在读向左只到已读");
        eq(0, ShelfSwipeOrder.tab(finished), "已读仍选中顶部最近标签");
        int recentAll = ShelfSwipeOrder.target(finished, true);
        eq(finished + 1, recentAll, "已读与最近的全部是相邻的独立页面");
        eq(Prefs.RECENT_ALL, recentAll, "已读向左到最近的全部");
        eq(0, ShelfSwipeOrder.tab(recentAll), "最近的全部不是全部书架");
        // 1.24.19：最近三页 → 收藏 → 全部，收藏夹在中间
        int favorites = ShelfSwipeOrder.target(recentAll, true);
        eq(ShelfSwipeOrder.FAVORITES, favorites, "最近的全部向左滑到收藏");
        eq(1, ShelfSwipeOrder.tab(favorites), "收藏页选中顶部收藏标签");
        check(ShelfSwipeOrder.isFavorites(favorites), "收藏页 isFavorites 为真");
        check(!ShelfSwipeOrder.isRecent(favorites), "收藏页不算最近页");
        int library = ShelfSwipeOrder.target(favorites, true);
        eq(ShelfSwipeOrder.PAGE_COUNT - 1, library, "全部书架是最后一页");
        eq(favorites, ShelfSwipeOrder.pageForTab(1, Prefs.RECENT_READING), "点击顶部收藏直达收藏");
        eq(library, ShelfSwipeOrder.pageForTab(2, Prefs.RECENT_READING), "点击顶部全部直达书架");
        eq(finished, ShelfSwipeOrder.pageForTab(0, Prefs.RECENT_FINISHED), "点击最近还原上次筛选");
        eq(library, ShelfSwipeOrder.target(library, true), "书架是最后一页");
        eq(favorites, ShelfSwipeOrder.target(library, false), "书架回滑先停收藏");
        eq(finished, ShelfSwipeOrder.target(recentAll, false), "最近的全部回滑到已读");
        eq(reading, ShelfSwipeOrder.target(finished, false), "已读回滑到在读");
        eq(recentAll, ShelfSwipeOrder.target(favorites, false), "收藏回滑到最近的全部");
        eq(reading, ShelfSwipeOrder.target(reading, false), "在读已经是起点");
        eq(2, ShelfSwipeOrder.tab(library), "全部书架选中第三个标签");
        eq(0, ShelfSwipeOrder.tab(recentAll), "最近的全部仍是第一个标签");
    }
}
