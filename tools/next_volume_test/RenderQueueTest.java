import com.rita.pdftool.RenderQueue;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 渲染队列优先级的回归测试（1.10.0 引入，1.14.11 / L3 改成**直接测生产类**）。
 *
 * <h3>🔴 为什么这个改动重要</h3>
 * 在 1.14.11 之前，本文件是「照抄一份与 PdfView.RenderJob 同构的实现来测」——
 * 测的是**复制品**。生产代码（PdfView 里那套队列逻辑）改了，这里不会红。
 * 那种测试给人虚假的安全感，比没有测试更糟。
 *
 * <p>现在队列逻辑抽成了 {@code RenderQueue}（纯 java.util，不 import 任何 android.*），
 * 所以这里**直接 new 生产类**。改坏生产代码，这批断言立刻失败。
 *
 * <h3>覆盖的语义</h3>
 * <ul>
 *   <li>修复前的坏行为：入队时算一次 dist 就不管了 → 快速滑动后队首是过路页；</li>
 *   <li>修复后：{@code reprioritize} 重算 dist，当前页排第一；</li>
 *   <li>超距任务被丢弃；同距离保持先来后到；空队列安全；丢弃半径跟着可见跨度走。</li>
 * </ul>
 *
 * <p>用法: bash tools/next_volume_test/run.sh
 */
public class RenderQueueTest {

    /** 与 PdfView.DROP_DIST 同值（动态半径的下限） */
    static final int DROP_DIST = 6;

    /** 与 PdfView.PREFETCH_PAGES 同值 */
    static final int PREFETCH_PAGES = 2;

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        testOldBehaviorStarvation();
        testReprioritizePutCurrentFirst();
        testDropFarJobs();
        testReprioritizeKeepsOrderWithinSameDist();
        testEmptyQueueSafe();
        testNoDropWithinRange();
        testDynamicRadius();
        testReofferUpdatesDistance();
        testClearEmpties();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    // ==================== 用例 ====================

    /**
     * 复现修复前的坏行为（用裸 PriorityQueue 手工模拟，作为对照）。
     *
     * <p>模拟「用户从第 0 页快速滑到第 20 页」：沿途每页入队时 dist 都是 0
     * （入队那一刻它就是当前页）。滑到第 20 页后若不重算距离，
     * 队首会是第 0 页 —— 这正是「滑快了加载不过来」的成因。
     */
    static void testOldBehaviorStarvation() {
        // 旧行为：入队时算 dist，之后不管
        PriorityQueue<int[]> old = new PriorityQueue<>((a, b) ->
                a[1] != b[1] ? Integer.compare(a[1], b[1]) : Integer.compare(a[0], b[0]));
        for (int p = 0; p <= 20; p++) old.add(new int[]{p, 0});
        int cur = 20;
        check("修复前：队首不是当前页（这就是卡顿的原因）",
                old.peek() != null && old.peek()[0] != cur);
        check("修复前：队首是第 0 页", old.peek() != null && old.peek()[0] == 0);

        // 修复后：用生产类 + reprioritize
        RenderQueue q = new RenderQueue();
        for (int p = 0; p <= 20; p++) q.offer(p, 0, 0);
        q.reprioritize(cur, DROP_DIST);
        RenderQueue.Job first = q.peek();
        check("修复后：队首就是当前页", first != null && first.page == cur);
    }

    /**
     * 乱序入队、dist 全是过期大值 → reprioritize 后当前页必须排第一。
     */
    static void testReprioritizePutCurrentFirst() {
        RenderQueue q = new RenderQueue();
        int cur = 12;
        // dist 全写 100（模拟「入队时离得远、现在滑过来了」）
        for (int p : new int[]{3, 12, 11, 20, 5, 13}) q.offer(p, 0, 100);
        q.reprioritize(cur, DROP_DIST);
        RenderQueue.Job first = q.poll();
        check("重排后第一个是第 12 页（当前页）", first != null && first.page == cur);
    }

    /**
     * 超出半径的任务要被丢掉（否则它们占着队首，白占渲染线程）。
     */
    static void testDropFarJobs() {
        RenderQueue q = new RenderQueue();
        int cur = 10;
        for (int p = 0; p <= 40; p++) q.offer(p, 0, 0);
        int before = q.size();
        int dropped = q.reprioritize(cur, DROP_DIST);
        check("超距任务被丢弃（丢弃数 > 0）", dropped > 0);
        check("队列只剩半径内的（10±6 = 13 条）", q.size() == 13);
        check("丢弃数与队列缩减量一致", before - q.size() == dropped);
        check("半径外的页不在队列里", !q.contains(cur + DROP_DIST + 1));
        check("半径内的页还在队列里", q.contains(cur + DROP_DIST));
    }

    /**
     * 同距离时按入队序号（先来后到），保证渲染顺序稳定可预期。
     */
    static void testReprioritizeKeepsOrderWithinSameDist() {
        RenderQueue q = new RenderQueue();
        int cur = 5;
        // 第 4、6 页与 5 的距离都是 1
        q.offer(6, 0, 0);
        q.offer(4, 0, 0);
        q.reprioritize(cur, DROP_DIST);
        RenderQueue.Job a = q.poll();
        RenderQueue.Job b = q.poll();
        check("同距离按入队先后（先入的 6 先出）",
                a != null && b != null && a.page == 6 && b.page == 4);
    }

    /** 空队列上的任何操作都不能抛。 */
    static void testEmptyQueueSafe() {
        RenderQueue q = new RenderQueue();
        boolean ok = true;
        try {
            q.reprioritize(0, DROP_DIST);
            ok = q.isEmpty() && q.peek() == null && q.poll() == null && q.size() == 0;
        } catch (Throwable t) {
            ok = false;
        }
        check("空队列的 reprioritize/peek/poll/size 都安全", ok);
    }

    /** 半径内的任务一个都不能少（可见页 + 上下各 2 页预取）。 */
    static void testNoDropWithinRange() {
        RenderQueue q = new RenderQueue();
        int cur = 10;
        for (int p : new int[]{10, 9, 11, 8, 12}) q.offer(p, 0, 0);
        q.reprioritize(cur, DROP_DIST);
        check("可见页 + 上下各 2 页预取全部保留", q.size() == 5);
    }

    /**
     * 1.10.1 修 E1：丢弃半径必须**跟着可见跨度走**，不能写死。
     *
     * <p>复现场景：纵向、比例页、缩到最小时一屏可见 ≈ 9 页 → 预取最远到 current+10。
     * 若半径写死 6，这些预取会被误丢，翻到附近时又要现渲。
     */
    static void testDynamicRadius() {
        int span = 8;
        int radius = dropRadius(span);

        // 用动态半径：current+10 要留住
        RenderQueue q = new RenderQueue();
        int cur = 10;
        for (int d = 0; d <= 10; d++) q.offer(cur + d, 0, 0);
        q.reprioritize(cur, radius);
        check("可见跨度 8 时，current+10 的预取被留住", q.size() == 11);

        // 对照：写死 6 就会误丢
        RenderQueue q2 = new RenderQueue();
        for (int d = 0; d <= 10; d++) q2.offer(cur + d, 0, 0);
        q2.reprioritize(cur, DROP_DIST);
        check("对照：写死 6 时确实会丢 current+7..10", q2.size() == 7);

        // 动态半径下更远的仍要丢
        RenderQueue q3 = new RenderQueue();
        for (int d = 0; d <= 20; d++) q3.offer(cur + d, 0, 0);
        q3.reprioritize(cur, radius);
        check("动态半径下 current+12 之外仍被丢弃", q3.size() == 12);
    }

    /**
     * 同一页被再次请求时，距离要「取更小的那个」（只会更近，不会变远）。
     *
     * <p>这是 {@code offer} 里 {@code Math.min(old.dist, dist)} 的语义：
     * 若不取 min，一次粗粒度的远距离请求会把已经排到队首的页打回队尾。
     */
    static void testReofferUpdatesDistance() {
        RenderQueue q = new RenderQueue();
        q.offer(7, 0, 5);        // 先记成距离 5
        q.offer(7, 0, 1);        // 再请求，距离 1
        RenderQueue.Job j = q.peek();
        check("重复入队取更小的距离", j != null && j.dist == 1);
        check("重复入队不产生第二个任务", q.size() == 1);

        // 反向：先近后远，不能让距离变大
        RenderQueue q2 = new RenderQueue();
        q2.offer(8, 0, 0);
        q2.offer(8, 0, 9);
        RenderQueue.Job j2 = q2.peek();
        check("后到的远距离不会把已排近的页推远", j2 != null && j2.dist == 0);
    }

    /** clear 之后队列必须彻底空（换文档时靠它防串书）。 */
    static void testClearEmpties() {
        RenderQueue q = new RenderQueue();
        for (int p = 0; p < 10; p++) q.offer(p, 0, 0);
        q.clear();
        check("clear 后 isEmpty 且 size=0", q.isEmpty() && q.size() == 0);
        check("clear 后不残留任何页", !q.contains(0) && !q.contains(9));
    }

    // ==================== 辅助 ====================

    /** 对应 PdfView.dropRadius()（只取 span 入参形式，便于测试） */
    static int dropRadius(int visibleSpan) {
        return Math.max(DROP_DIST, visibleSpan + PREFETCH_PAGES + 1);
    }

    static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }
}