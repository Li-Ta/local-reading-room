import com.rita.pdftool.AutoScroller;

/**
 * 自动滚动时间轴的回归测试（1.14.23 引入，随 {@link AutoScroller} 一起抽出）。
 *
 * <h3>为什么这批断言值得写</h3>
 *
 * <p>{@code PdfView} 里那套自动滚动位移逻辑被真机反馈打磨过三轮：
 *
 * <ul>
 *   <li>1.14.0：50ms 定时器 + 整数像素 → 主人反馈「一抽一抽」；</li>
 *   <li>1.14.1：改逐帧推进 → 主线程一卡就把那段时间的速度**永久丢掉**，变「又慢又抽」；</li>
 *   <li>1.14.2：绝对时间轴 + 单帧封顶 → 才稳。</li>
 * </ul>
 *
 * <p>而这套规则**之前一行测试都没有**。它藏在依赖 {@code View} 的方法里，
 * PC 上跑不了，改坏了只能等主人读两分钟才反馈。现在抽成纯类，这里把
 * 「卡顿之后欠的位移怎么还」「切后台回来不许补飞」这些真机极难复现的场景
 * 全部钉死。
 *
 * <p>用法: bash tools/next_volume_test/run.sh
 */
public class AutoScrollTest {

    /** 生产速度档位的「正常」档换算后的观感速度（dp/s × density 3.5 ≈ 287 px/s） */
    static final float SPEED = 287f;

    /** 单帧 16ms 能走多少（用于断言匀速） */
    static final float PER_FRAME_16MS = SPEED * 0.016f;

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        testFirstFrameOnlyAnchors();
        testSteadyAdvance();
        testStallCatchesUp();
        testSingleFrameCap();
        testLongGapNoCatchUp();
        testLongGapBoundary();
        testExternalChangeRebases();
        testExternalChangeTolerance();
        testShiftAnchorKeepsLineStraight();
        testReachEndStops();
        testClampedAtMax();
        testMaxClampNeverExceeds();
        testNegativeMaxSafe();
        testResetBeforeStart();
        testElapsedZeroSafe();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    // ==================== ① 第一帧只立锚点 ====================

    /**
     * 开启自动阅读的第一帧**不许位移**。
     *
     * <p>1.14.1 的写法在这里就窜了一小段：它把「从点开到第一帧」的空档也算进去
     * （用户从点按钮到画面动之间有大几十毫秒），于是循环刚开始就跳一下。
     */
    static void testFirstFrameOnlyAnchors() {
        AutoScroller s = new AutoScroller();
        s.start(1000f);

        // 隔了 80ms 才来第一帧 —— 这 80ms 不许算成位移
        AutoScroller.Step step = s.advance(millis(80), 1000f, SPEED, 100000f);
        check("首帧不位移（即便距 start 已过 80ms）", step.scrollY == 1000f);
        check("首帧要继续跑", step.continueRunning);

        // 第二帧才开始动，且只按「首帧到第二帧」的间隔算
        step = s.advance(millis(96), 1000f, SPEED, 100000f);
        check("第二帧开始位移", step.scrollY > 1000f);
        check("第二帧位移量 = 16ms 的量", near(step.scrollY - 1000f, PER_FRAME_16MS, 0.6f));
    }

    // ==================== ② 匀速 ====================

    /** 平峰时每帧位移严格等于「速度 × 帧间隔」，不取整、不抖 */
    static void testSteadyAdvance() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);   // 立锚

        float y = 0f;
        boolean allSame = true;
        for (int i = 1; i <= 30; i++) {
            float prev = y;
            AutoScroller.Step step = s.advance(millis(i * 16L), y, SPEED, 1_000_000f);
            y = step.scrollY;
            if (i > 1 && !near(y - prev, PER_FRAME_16MS, 0.6f)) allSame = false;
        }
        check("连续 30 帧每帧位移一致（无忽快忽慢）", allSame);
        // 30 帧 × 16ms = 480ms 的总位移也要对得上（绝对时间轴的关键保证）
        check("480ms 总位移 = 速度 × 0.48s", near(y, SPEED * 0.48f, 1.0f));
    }

    // ==================== ③ 卡顿后补齐 ====================

    /**
     * 主线程卡 200ms 之后，欠的位移要还回来（而不是像 1.14.1 那样永久丢掉）。
     *
     * <p>这是「绝对时间轴」存在的唯一理由。丢了速度的后果是平均速度低于设定值，
     * 用户感觉「怎么越来越慢」——而那正是 1.14.1 被否掉的原因。
     *
     * <p>⚠️ 但还的方式受 ④ 的单帧封顶约束：不会一帧窜完 200ms 的量，
     * 而是后面几帧慢慢追。所以这里断言的是「多帧之后总位移对得上」，不是「一帧补齐」。
     */
    static void testStallCatchesUp() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);      // 立锚
        s.advance(millis(16), 0f, SPEED, 1_000_000f);     // 正常一帧

        // 卡了 200ms：这一帧只允许走「40ms 封顶」的量
        float y = s.advance(millis(216), PER_FRAME_16MS, SPEED, 1_000_000f).scrollY;
        float stallStep = y - PER_FRAME_16MS;
        check("卡 200ms 时单帧被 40ms 封顶挡住", near(stallStep, SPEED * 0.040f, 0.6f));

        // 之后连续正常帧，欠的位移逐帧补回来
        long t = 216;
        for (int i = 0; i < 20; i++) {
            t += 16;
            y = s.advance(millis(t), y, SPEED, 1_000_000f).scrollY;
        }
        // 累计时间 = 216 + 320 = 536ms，减去首帧不位移的 0ms（锚点在 t=0）
        // 期望总位移 ≈ 速度 × 0.536s，误差来自首帧与封顶的追赶过程
        check("补齐后总位移接近理论值（速度没丢）",
                near(y, SPEED * 0.536f, SPEED * 0.05f));
    }

    // ==================== ④ 单帧封顶 ====================

    /** 任何单帧位移都不许超过「40ms 的量」，哪怕这一帧距锚点很久 */
    static void testSingleFrameCap() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);

        // 距锚点 1000ms（还没到 1.5s 的重立阈值）：理论上一帧要走 287px，
        // 但封顶只给 11.48px
        AutoScroller.Step step = s.advance(millis(1000), 0f, SPEED, 1_000_000f);
        float cap = SPEED * AutoScroller.MAX_STEP_SECONDS;
        check("距锚点 1s 仍被封顶", near(step.scrollY, cap, 0.6f));
    }

    // ==================== ⑤ 长时间离开不补位移 ====================

    /**
     * 切后台/熄屏超过 1.5s，回来**不许**把那段位移补上。
     *
     * <p>否则用户切个微信回来，画面已经飞出去几十页了。
     * 判据是「距锚点」而不是「距上一帧」，所以 1.2s 的普通卡顿仍会补（那是卡顿），
     * 1.6s 的离开不补（那是离开）。
     */
    static void testLongGapNoCatchUp() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);
        s.advance(millis(16), 0f, SPEED, 1_000_000f);
        float before = s.advance(millis(32), 0f, SPEED, 1_000_000f).scrollY;

        // 离开 1.6 秒（> 1.5s 阈值）：这一帧不位移，只重立锚点
        AutoScroller.Step step = s.advance(millis(1632), before, SPEED, 1_000_000f);
        check("离开 1.6s 回来不位移", step.scrollY == before);
        check("离开回来后继续跑", step.continueRunning);

        // 紧接着的正常帧按新锚点走，不会再补那 1.6s
        float next = s.advance(millis(1648), before, SPEED, 1_000_000f).scrollY;
        check("重立锚点后只走 16ms 的量", near(next - before, PER_FRAME_16MS, 0.6f));
    }

    /** 边界：恰好 1.5s 仍算「卡顿」要补，略超才不补 */
    static void testLongGapBoundary() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);
        AutoScroller.Step at = s.advance(millis(1_500_000_000L / 1_000_000L), 0f, SPEED, 1_000_000f);
        check("恰好 1.5s 不算长时间离开（仍推进）", at.scrollY > 0f);
    }

    // ==================== ⑥ 外部改动重立锚点 ====================

    /**
     * 位置被别人改过（重排 / 用户拖 / goPage），下一帧必须**以新位置为准重立锚点**，
     * 不许把旧目标盖回去。
     *
     * <p>不重立会怎样：重排把内容整体下移 50px，锚点还按旧位置算，下一帧写出
     * 「旧目标值」→ 画面被拽回 50px。密集重排时一秒好几次，看着就是「抽」。
     */
    static void testExternalChangeRebases() {
        AutoScroller s = new AutoScroller();
        s.start(1000f);
        s.advance(millis(0), 1000f, SPEED, 100_000f);        // 立锚
        float y = s.advance(millis(16), 1000f, SPEED, 100_000f).scrollY;

        // 用户拖了一下：位置变成 3000（跳了 2000px）
        AutoScroller.Step step = s.advance(millis(32), 3000f, SPEED, 100_000f);
        check("外部改动那帧不位移", step.scrollY == 3000f);

        // 下一帧从 3000 继续走，不回弹到 1000+ 附近
        float next = s.advance(millis(48), 3000f, SPEED, 100_000f).scrollY;
        check("重立锚点后从新位置继续（不回弹）", near(next - 3000f, PER_FRAME_16MS, 0.6f));
        check("没有退回旧锚点附近", next > 3000f);
    }

    /** 小于容差的抖动不算「被改过」，免得浮点噪声每帧都重立锚点 */
    static void testExternalChangeTolerance() {
        AutoScroller s = new AutoScroller();
        s.start(1000f);
        s.advance(millis(0), 1000f, SPEED, 100_000f);
        float y = s.advance(millis(16), 1000f, SPEED, 100_000f).scrollY;

        // 只差 0.3px（< 0.5 容差）：应当照常推进，而不是重立锚点
        AutoScroller.Step step = s.advance(millis(32), y + 0.3f, SPEED, 100_000f);
        check("0.3px 抖动不触发重立锚点（照常推进）", step.scrollY > y);
    }

    // ==================== ⑦ 重排平移锚点 ====================

    /**
     * 重排把位置换算平移了 Δ，锚点跟着平移同样的量 —— 画面保持同一条匀速直线，
     * 一帧都不丢。
     *
     * <p>这是 1.14.2 补的一条：不做这个，每开一次自动裁白边就白丢一帧。
     */
    static void testShiftAnchorKeepsLineStraight() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);
        float y = s.advance(millis(16), 0f, SPEED, 1_000_000f).scrollY;

        // 重排：内容整体下移 50px，位置从 y 变成 y+50
        float newY = y + 50f;
        s.shiftAnchor(50f, newY);

        // 下一帧：不该被判成「外部改动」，位移应当照常（而不是丢一帧）
        float next = s.advance(millis(32), newY, SPEED, 1_000_000f).scrollY;
        check("重排后不丢帧（位移照常）", near(next - newY, PER_FRAME_16MS, 0.6f));
    }

    // ==================== ⑧ 到底停下 ====================

    /** 走到位置上限就停，并告诉调用方「别续帧了」 */
    static void testReachEndStops() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);
        // 距锚点 200ms，理论上 57.4px，而上限只有 10px → 立刻到头
        AutoScroller.Step step = s.advance(millis(200), 0f, SPEED, 10f);
        check("到头时位置停在上限", step.scrollY == 10f);
        check("到头时要求停止（返回 false）", !step.continueRunning);
    }

    /** 上限为 0（整本书还没一屏高）也应立即停在上限，不产生负值 */
    static void testNegativeMaxSafe() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 0f);
        AutoScroller.Step step = s.advance(millis(100), 0f, SPEED, 0f);
        check("上限 0 时停在 0（不出负数）", step.scrollY == 0f);
        check("上限 0 时要求停止", !step.continueRunning);
    }

    /**
     * 内容被压得比单帧步长还短时的真实行为：**判到头、停下**，不是「夹住继续跑」。
     *
     * <p>本想在这里验「被上限夹住要重立锚点」，但写断言时发现那个分支**够不到**：
     * {@code target >= max - 容差} 已经先被判成「到底了」，只要上限小于等于
     * 单帧封顶量（40ms 的位移），任何一帧都必然先碰到「到底」。
     * 所以这里如实锁住真实行为，并说明那条夹住分支只是防御（见生产代码注释）。
     *
     * <p>⚠️ 这条断言的真正价值：**「内容变短」不能变成「自动阅读悄悄继续跑但画面不动」**。
     * 停下并通知宿主，用户才知道发生了什么。
     */
    static void testClampedAtMax() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 500f);      // 立锚（上限 500）

        // 重排把内容压到 5px（比单帧步长 11.48 还小）→ 必然判到底
        AutoScroller.Step step = s.advance(millis(400), 0f, SPEED, 5f);
        check("内容比一帧还短时位置就停在上限", step.scrollY == 5f);
        check("此时如实判「到底」（要求停止，不装作还在滚）", !step.continueRunning);
    }

    /**
     * 上限**大于**单帧步长时，位置不会一帧就跳到上限，而是逐帧逼近 —— 且不越界。
     *
     * <p>覆盖「重排后上限变小但还没到头」这段区间：目标仍能正常推进，
     * 但每一帧都被夹在 maxScrollY 之内，不产生越界值。
     */
    static void testMaxClampNeverExceeds() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 100f);

        float y = 0f;
        boolean neverExceeds = true;
        boolean reachedEnd = false;
        long t = 0;
        for (int i = 0; i < 60; i++) {
            t += 16;
            AutoScroller.Step step = s.advance(millis(t), y, SPEED, 100f);
            y = step.scrollY;
            if (y > 100.001f) neverExceeds = false;
            if (!step.continueRunning) { reachedEnd = true; break; }
        }
        check("逐帧逼近期间位置从不越界", neverExceeds);
        check("最终会判到头并停在 100", reachedEnd && y == 100f);
    }

    // ==================== ⑨ 生命周期 ====================

    /** reset 之后再 start，等价于第一次开：首帧只立锚点 */
    static void testResetBeforeStart() {
        AutoScroller s = new AutoScroller();
        s.start(0f);
        s.advance(millis(0), 0f, SPEED, 1_000_000f);
        s.advance(millis(16), 0f, SPEED, 1_000_000f);

        s.reset();
        check("reset 后不再是已立锚状态", !s.isAnchored());

        s.start(5000f);
        AutoScroller.Step step = s.advance(millis(100), 5000f, SPEED, 1_000_000f);
        check("重新 start 后首帧不位移", step.scrollY == 5000f);
    }

    /** 时间戳倒退（elapsed <= 0）不许产生负位移 */
    static void testElapsedZeroSafe() {
        AutoScroller s = new AutoScroller();
        s.start(100f);
        s.advance(millis(1000), 100f, SPEED, 10_000f);
        AutoScroller.Step step = s.advance(millis(1000), 100f, SPEED, 10_000f);
        check("同一时刻再推进（elapsed=0）不位移", step.scrollY == 100f);
        check("elapsed=0 时继续跑", step.continueRunning);
    }

    // ==================== 工具 ====================

    static long millis(long ms) {
        return ms * 1_000_000L;
    }

    static boolean near(float a, float b, float tol) {
        return Math.abs(a - b) <= tol;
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