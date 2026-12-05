package com.rita.pdftool;

/**
 * 四个书架共用的横滑次序。
 *
 * <h3>页序（1.24.19 起，共 5 个真实页 / 顶栏 3 个标签）</h3>
 * <pre>
 *   0 在读  ┐
 *   1 已读  ├─ 同一个「最近」标签（页内筛选：顶栏只有 3 个标签，却对应 5 个真实页）
 *   2 全部  ┘
 *   3 收藏  ← 1.24.19 新增，顶栏第 2 个标签
 *   4 全部（库）
 * </pre>
 *
 * <h3>为什么收藏排在「最近」和「全部」中间</h3>
 * 主人 2026-11-21 明确要求「在最近和全部中间加一个收藏」。所以页序是
 * 最近三页 → 收藏 → 全部，横滑顺序与顶栏标签顺序一致：
 * 左滑从「最近」进「收藏」，再左滑进「全部」。
 *
 * <h3>⚠️ 加页时最容易漏的三处</h3>
 * <ol>
 *   <li>{@link #pageForTab} 与 {@link #tab} 必须互为逆映射；</li>
 *   <li>{@link #isRecent} 的上界是「收藏」而不是「全部」——写错会把收藏页
 *       当成最近页，于是它去读写最近筛选、还按最近规则排序；</li>
 *   <li>{@link SwipePager} 里共用筛选条的可见范围到「最近」最后一页为止，
 *       收藏页不该有那条「在读/已读/全部」筛选条。</li>
 * </ol>
 */
final class ShelfSwipeOrder {
    static final int READING = Prefs.RECENT_READING;
    static final int FINISHED = Prefs.RECENT_FINISHED;
    static final int RECENT_ALL = Prefs.RECENT_ALL;

    /** 收藏页（1.24.19）：独立一页，夹在「最近」三页和「全部」之间 */
    static final int FAVORITES = RECENT_ALL + 1;
    /** 库页（原来的「全部」）：最后一页 */
    static final int LIBRARY = FAVORITES + 1;

    private ShelfSwipeOrder() { }

    static final int PAGE_COUNT = LIBRARY + 1;

    /** 是不是「最近」那三页（在读/已读/全部）。收藏页不算 —— 它有自己的筛选口径。 */
    static boolean isRecent(int page) { return page >= READING && page < FAVORITES; }

    static boolean isFavorites(int page) { return page == FAVORITES; }

    /**
     * 顶栏标签 → 页号。
     *
     * <p>标签只有 3 个：0=最近（回到上次选的筛选档）1=收藏 2=全部。
     */
    static int pageForTab(int tab, int recentFilter) {
        if (tab == 2) return LIBRARY;
        if (tab == 1) return FAVORITES;
        return Math.max(READING, Math.min(RECENT_ALL, recentFilter));
    }

    /** 页号 → 顶栏标签 */
    static int tab(int page) {
        if (page == LIBRARY) return 2;
        if (page == FAVORITES) return 1;
        return 0;
    }

    static int target(int state, boolean forward) {
        return Math.max(READING, Math.min(LIBRARY, state + (forward ? 1 : -1)));
    }
}