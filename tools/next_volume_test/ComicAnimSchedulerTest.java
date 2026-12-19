package com.rita.pdftool;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@link ComicAnimScheduler} 纯 Java 桌面单测：
 * 锁定同屏多张动图活跃裁决、主页面优先、屏幕外优先淘汰及绝不互踢等状态机不变量。
 */
public final class ComicAnimSchedulerTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }

    public static void main(String[] args) {
        // 1) 同屏 3 张动图（复现 v1.25.7 滑到主页面后 3 抢 2 抽搐场景）：必须全部保持活跃且零淘汰
        ComicAnimScheduler s = new ComicAnimScheduler();
        s.beginFrame();
        s.noteVisible(0, 700);
        s.noteVisible(1, 20);   // 主页面
        s.noteVisible(2, 720);
        s.finishFrame();
        check("同屏 3 张动图全部进入活跃集合", s.isActive(0) && s.isActive(1) && s.isActive(2));
        List<Integer> need = s.pagesNeedingDecode(new HashSet<>(), new HashSet<>());
        check("待解码顺序优先主页面（距离屏幕中心最近）",
                need.size() == 3 && need.get(0) == 1 && need.get(1) == 0 && need.get(2) == 2);
        for (int p : need) {
            int ev = s.prepareSlotFor(p);
            check("同屏 3 张动图入缓存不触发淘汰 page=" + p, ev == ComicAnimScheduler.EVICT_NONE);
            s.markCached(p);
        }
        check("同屏 3 张动图稳定驻留缓存无互踢", s.cachedCount() == 3 && s.pagesNeedingDecode(null, null).isEmpty());

        // 2) 同屏 8 张小动图（缩放到 0.5x 极端场景）：仅选离屏幕中心最近的 4 张，边缘页不入队解码
        s.clear();
        s.beginFrame();
        int[] dists = {900, 650, 320, 40, 120, 400, 700, 980};
        for (int i = 0; i < dists.length; i++) s.noteVisible(i, dists[i]);
        s.finishFrame();
        check("同屏 8 张仅激活离中心最近的 4 张（3,4,2,5）",
                s.isActive(3) && s.isActive(4) && s.isActive(2) && s.isActive(5)
                        && !s.isActive(0) && !s.isActive(1) && !s.isActive(6) && !s.isActive(7));
        List<Integer> top4 = s.pagesNeedingDecode(null, null);
        check("仅对前 4 张活跃页排队解码且按距中心升序",
                top4.size() == 4 && top4.get(0) == 3 && top4.get(1) == 4 && top4.get(2) == 2 && top4.get(3) == 5);

        // 3) 缓存满 6 槽后继续向下滑动：严格优先淘汰屏幕外最老页面，绝不踢掉屏幕内活跃页
        s.clear();
        // 先缓存 0..5 共 6 页（页 0 最老）
        for (int i = 0; i < 6; i++) {
            s.beginFrame();
            s.noteVisible(i, 100);
            s.finishFrame();
            s.prepareSlotFor(i);
            s.markCached(i);
        }
        // 现在屏幕滑动到页 4, 5, 6（页 0,1,2,3 已滚出屏幕）
        s.beginFrame();
        s.noteVisible(4, 500);
        s.noteVisible(5, 30);
        s.noteVisible(6, 480);
        s.finishFrame();
        int evicted = s.prepareSlotFor(6);
        check("缓存满时优先淘汰屏幕外最老的页 0", evicted == 0 && !s.isCached(0));
        s.markCached(6);
        check("屏幕内活跃页 4,5,6 全部在缓存中", s.isCached(4) && s.isCached(5) && s.isCached(6));

        // 4) 极端情况：如果 2 槽小调度器全被更近的活跃页占满，拒绝更远页避免互踢
        ComicAnimScheduler tiny = new ComicAnimScheduler(2, 2);
        tiny.beginFrame();
        tiny.noteVisible(10, 10);
        tiny.noteVisible(11, 50);
        tiny.noteVisible(12, 400);
        tiny.finishFrame();
        tiny.prepareSlotFor(10); tiny.markCached(10);
        tiny.prepareSlotFor(11); tiny.markCached(11);
        int reject = tiny.prepareSlotFor(12);
        check("更远的边缘页被拒绝入缓存，绝不踢掉主页面",
                reject == ComicAnimScheduler.EVICT_REJECT && tiny.isCached(10) && tiny.isCached(11));

        // 5) pending / failed 过滤
        Set<Integer> pendingSet = new HashSet<>();
        pendingSet.add(10);
        Set<Integer> failedSet = new HashSet<>();
        failedSet.add(11);
        ComicAnimScheduler s2 = new ComicAnimScheduler();
        s2.beginFrame();
        s2.noteVisible(10, 10);
        s2.noteVisible(11, 20);
        s2.noteVisible(12, 30);
        s2.finishFrame();
        List<Integer> filtered = s2.pagesNeedingDecode(pendingSet, failedSet);
        check("过滤 pending 与 failed 页后只剩未解码页 12",
                filtered.size() == 1 && filtered.get(0) == 12);

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) System.exit(1);
        System.out.println("✓ 全部通过");
    }
}
