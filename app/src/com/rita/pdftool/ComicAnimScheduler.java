package com.rita.pdftool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 漫画内联动图活跃集与缓存淘汰状态机（纯 Java，零 Android 依赖，支持 PC 侧单元测试）。
 *
 * <p>核心不变量：
 * <ol>
 *   <li>单帧最多选出 {@link #MAX_ACTIVE} 张离屏幕中心最近的可见动图作为活跃播放集；</li>
 *   <li>缓存上限 {@link #MAX_CACHED} 大于 {@link #MAX_ACTIVE}，留出滑动缓冲槽位；</li>
 *   <li>淘汰时严格优先移除不在活跃集中的最老页面，绝不把更靠近屏幕中心的主页面踢出缓存，
 *       从数学上杜绝同屏多张动图互相淘汰导致的闪回抽搐。</li>
 * </ol>
 */
final class ComicAnimScheduler {

    static final int MAX_ACTIVE = 4;
    static final int MAX_CACHED = 6;
    static final int EVICT_REJECT = -2;
    static final int EVICT_NONE = -1;

    private final int maxActive;
    private final int maxCached;
    private final Map<Integer, Long> cachedTouchSeq = new HashMap<>();
    private final Map<Integer, Integer> visibleDist = new HashMap<>();
    private final Set<Integer> activePages = new HashSet<>();
    private long frameSeq = 0L;

    ComicAnimScheduler() {
        this(MAX_ACTIVE, MAX_CACHED);
    }

    ComicAnimScheduler(int maxActive, int maxCached) {
        this.maxActive = Math.max(1, maxActive);
        this.maxCached = Math.max(this.maxActive, maxCached);
    }

    void beginFrame() {
        frameSeq++;
        visibleDist.clear();
    }

    void noteVisible(int page, int centerDist) {
        visibleDist.put(page, Math.max(0, centerDist));
        if (cachedTouchSeq.containsKey(page)) {
            cachedTouchSeq.put(page, frameSeq);
        }
    }

    void finishFrame() {
        activePages.clear();
        if (visibleDist.isEmpty()) return;
        if (visibleDist.size() <= maxActive) {
            activePages.addAll(visibleDist.keySet());
            return;
        }
        List<Map.Entry<Integer, Integer>> ordered = new ArrayList<>(visibleDist.entrySet());
        Collections.sort(ordered, (a, b) -> {
            int cmp = Integer.compare(a.getValue(), b.getValue());
            return cmp != 0 ? cmp : Integer.compare(a.getKey(), b.getKey());
        });
        for (int i = 0; i < maxActive && i < ordered.size(); i++) {
            activePages.add(ordered.get(i).getKey());
        }
    }

    boolean isActive(int page) {
        return activePages.contains(page);
    }

    boolean isCached(int page) {
        return cachedTouchSeq.containsKey(page);
    }

    int cachedCount() {
        return cachedTouchSeq.size();
    }

    /** 返回活跃集中尚未缓存、未在解码且未失败的页，按离屏幕中心由近到远排序。 */
    List<Integer> pagesNeedingDecode(Set<Integer> pending, Set<Integer> failed) {
        if (activePages.isEmpty()) return Collections.emptyList();
        List<Integer> result = new ArrayList<>();
        for (Integer page : activePages) {
            if (cachedTouchSeq.containsKey(page)) continue;
            if (pending != null && pending.contains(page)) continue;
            if (failed != null && failed.contains(page)) continue;
            result.add(page);
        }
        if (result.size() > 1) {
            Collections.sort(result, (a, b) -> {
                int da = visibleDist.containsKey(a) ? visibleDist.get(a) : Integer.MAX_VALUE;
                int db = visibleDist.containsKey(b) ? visibleDist.get(b) : Integer.MAX_VALUE;
                int cmp = Integer.compare(da, db);
                return cmp != 0 ? cmp : Integer.compare(a, b);
            });
        }
        return result;
    }

    /**
     * 为新解码完成的动图腾出一个缓存槽位。
     *
     * @return {@link #EVICT_NONE} 表示有空位或已存在；{@link #EVICT_REJECT} 表示拒绝入缓存（避免互踢）；
     *         {@code >= 0} 表示已从调度器移除、调用方应释放对应资源的旧页码。
     */
    int prepareSlotFor(int incomingPage) {
        if (cachedTouchSeq.containsKey(incomingPage) || cachedTouchSeq.size() < maxCached) {
            return EVICT_NONE;
        }
        int victim = -1;
        long oldestSeq = Long.MAX_VALUE;
        for (Map.Entry<Integer, Long> entry : cachedTouchSeq.entrySet()) {
            int page = entry.getKey();
            if (activePages.contains(page)) continue;
            long seq = entry.getValue();
            if (seq < oldestSeq || (seq == oldestSeq && page < victim)) {
                oldestSeq = seq;
                victim = page;
            }
        }
        if (victim < 0) {
            Integer incDistObj = visibleDist.get(incomingPage);
            int incomingDist = incDistObj != null ? incDistObj : Integer.MAX_VALUE;
            int farthestDist = -1;
            for (Integer page : cachedTouchSeq.keySet()) {
                Integer dObj = visibleDist.get(page);
                int dist = dObj != null ? dObj : Integer.MAX_VALUE;
                if (dist > farthestDist || (dist == farthestDist && page > victim)) {
                    farthestDist = dist;
                    victim = page;
                }
            }
            if (victim < 0 || incomingDist >= farthestDist) {
                return EVICT_REJECT;
            }
        }
        cachedTouchSeq.remove(victim);
        return victim;
    }

    void markCached(int page) {
        cachedTouchSeq.put(page, ++frameSeq);
    }

    void removeCached(int page) {
        cachedTouchSeq.remove(page);
    }

    void clear() {
        cachedTouchSeq.clear();
        visibleDist.clear();
        activePages.clear();
    }
}
