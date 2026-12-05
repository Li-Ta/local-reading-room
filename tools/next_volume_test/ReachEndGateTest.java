/**
 * 「再滑一次接下一本」两段式确认的判据（1.14.16）。
 *
 * <p>为什么要单独测这一条：判据是「同一目标 + 3 秒窗」，两维组合里
 * 每一条边界都能写错，而它藏在阅读器的触摸回调里，真机上只能凭手感猜
 * ——上一版就是这么错的（{@code PdfView} 的 1.8 秒去重把第二次越界吞了，
 * 用户看到「再滑一次」却滑了没反应）。
 *
 * <p>直接测生产类 {@code ReachEndGate}，不复制一份逻辑；
 * 时间由测试自己传，不依赖真实时钟。
 */
import com.rita.pdftool.ReachEndGate;

public class ReachEndGateTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        testFirstReachOnlyPrompts();
        testSecondReachWithinWindowConfirms();
        testWindowBoundary();
        testDifferentTargetResets();
        testConfirmRestartsCounting();
        testNullTarget();
        testClockGoesBackwards();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /** 第一次越界只能提示，不能换书 */
    static void testFirstReachOnlyPrompts() {
        ReachEndGate g = new ReachEndGate(3000);
        check("第一次越界不换书", !g.accept("/books/02.pdf", 100_000));
        check("同目标 0.5 秒内再越界 → 换书（说明第一次确实被记住了）",
                g.accept("/books/02.pdf", 100_500));
    }

    /** 3 秒内的第二次（同一目标）才换书 */
    static void testSecondReachWithinWindowConfirms() {
        ReachEndGate g = new ReachEndGate(3000);
        g.accept("/books/02.pdf", 100_000);
        // 用户看到提示后 0.5 秒就再滑一次 —— 这是**最该成功**的情形，
        // 也正是 1.14.15 被 1.8 秒定时器吞掉的那一次
        check("0.5 秒内再越界 → 换书", g.accept("/books/02.pdf", 100_500));
        check("换书后状态清空（紧接的越界只是第一次）",
                !g.accept("/books/02.pdf", 100_600));

        ReachEndGate g2 = new ReachEndGate(3000);
        g2.accept("/books/02.pdf", 100_000);
        check("1.2 秒内再越界 → 换书", g2.accept("/books/02.pdf", 101_200));
    }

    /** 窗口边界：正好 3 秒算，3 秒零 1 毫秒不算 */
    static void testWindowBoundary() {
        ReachEndGate g = new ReachEndGate(3000);
        g.accept("/books/02.pdf", 100_000);
        check("正好 3000ms → 换书（含边界）", g.accept("/books/02.pdf", 103_000));

        ReachEndGate g2 = new ReachEndGate(3000);
        g2.accept("/books/02.pdf", 100_000);
        check("3001ms → 不换书", !g2.accept("/books/02.pdf", 103_001));
        check("超窗那次重新计时，0.4 秒后再滑 → 换书",
                g2.accept("/books/02.pdf", 103_501));
    }

    /** 目标变了（下一本不同）必须重新计，不能因为「刚才也越界过」就换 */
    static void testDifferentTargetResets() {
        ReachEndGate g = new ReachEndGate(3000);
        g.accept("/books/02.pdf", 100_000);
        check("换了一本目标 → 只提示不换书", !g.accept("/books/03.pdf", 100_300));
        check("新目标 0.3 秒内再越界 → 换书", g.accept("/books/03.pdf", 100_600));
    }

    /** 确认成功后必须重新计数，否则连滑三次会连换两本 */
    static void testConfirmRestartsCounting() {
        ReachEndGate g = new ReachEndGate(3000);
        g.accept("/books/02.pdf", 100_000);
        check("第二次 → 换书", g.accept("/books/02.pdf", 101_000));
        check("紧接着第三次 → 只提示（针对新书的末页）", !g.accept("/books/02.pdf", 101_200));
    }

    /** 没有下一本时不该留下待确认状态 */
    static void testNullTarget() {
        ReachEndGate g = new ReachEndGate(3000);
        g.accept("/books/02.pdf", 100_000);
        check("null 目标 → 不换书", !g.accept(null, 100_100));
        // 清没清掉，只能看行为：紧接着同目标再越界，若是「第二次」就会被判成换书
        check("null 目标清掉待确认状态（再越界仍是第一次）",
                !g.accept("/books/02.pdf", 100_200));
    }

    /** 时钟倒流（异常状态）宁可多问一次 */
    static void testClockGoesBackwards() {
        ReachEndGate g = new ReachEndGate(3000);
        g.accept("/books/02.pdf", 100_000);
        check("时钟倒流 → 不换书", !g.accept("/books/02.pdf", 99_000));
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
