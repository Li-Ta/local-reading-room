package com.rita.pdftool;

/**
 * 自动阅读（纵向连续滚动）的**时间轴**（1.14.23 从 {@code PdfView} 里抽出的纯类）。
 *
 * <h3>为什么抽</h3>
 *
 * <p>这段逻辑只有三十来行，但它是全工程**被真机反馈打磨得最狠**的一段：
 * 1.14.0 用 50ms 定时器 + 整数像素 → 「一抽一抽」；
 * 1.14.1 改逐帧推进 → 主线程一卡顿就把速度永久丢掉；
 * 1.14.2 改绝对时间轴 + 单帧封顶 → 才稳下来。
 *
 * <p>而它**一行测试都没有**。它藏在 {@code PdfView} 里，依赖 {@code View} /
 * {@code getResources()} / 渲染线程，PC 上跑不了，只能在真机上凭手感试
 * —— 这正是「改坏了要等主人读两分钟才发现」的典型。
 *
 * <p>抽成纯类后（零 android 依赖），{@code AutoScrollTest} 可以直接拨表验每一条规则，
 * 包括「卡 200ms 后欠的位移怎么还」「切后台回来不许补飞」这种真机很难复现的场景。
 *
 * <h3>三条必须同时成立的规则（互相制衡，改一条要想清另两条）</h3>
 *
 * <ol>
 *   <li><b>绝对时间轴</b>：{@code 目标 = 锚点位置 + 速度 × (now - 锚点时刻)}。
 *       不用「每帧累加增量」，否则主线程卡顿那帧的时间被**永久丢掉**，
 *       平均速度低于设定值，观感「又慢又抽」。</li>
 *   <li><b>单帧封顶</b>（{@code 40ms} 的量）：绝对时间轴解决了丢速度，
 *       代价是卡一下之后那一帧要把欠的位移一次补完 —— 画面猛地一窜。
 *       封顶把追赶摊到后面几帧，观感是「轻轻缓一下」。<b>封顶不改锚点</b>，
 *       所以长期平均速度仍严格等于设定值。</li>
 *   <li><b>外部改动就重立锚点</b>：重排、用户拖动、{@code goPage} 都会直接改
 *       滚动位置；锚点不跟着改的话，下一帧会把旧目标盖回去 —— 画面往回弹。</li>
 * </ol>
 *
 * <p>⚠️ 本类**不读系统时间、不碰任何 View**：时间由调用方传入（{@code System.nanoTime()}），
 * 位置与上限也由调用方给。这样测试可以把时间轴任意拨快拨慢。
 */
public final class AutoScroller {

    /** 离开太久就不补位移的阈值（纳秒）。见 {@link #advance} 里的说明 */
    public static final long LONG_GAP_NS = 1_500_000_000L;

    /** 「位置被人改过」的判定容差（像素）：小于它认为是浮点噪声，不算改过 */
    public static final float EXTERNAL_CHANGE_EPS = 0.5f;

    /** 单帧前进量的封顶基准（秒）：正常一帧 8~16ms，按 40ms 算平峰根本碰不到 */
    public static final float MAX_STEP_SECONDS = 0.040f;

    /**
     * 一次推进的结果。
     *
     * <p>{@code continueRunning=false} 表示「已经读到末尾、顺便停下了」，
     * 调用方不要再排下一帧（并且要负责通知宿主）。
     */
    public static final class Step {
        /** 这一帧结束时的滚动位置（调用方应原样写回 scrollY） */
        public final float scrollY;
        /** 是否还要继续跑 */
        public final boolean continueRunning;

        Step(float scrollY, boolean continueRunning) {
            this.scrollY = scrollY;
            this.continueRunning = continueRunning;
        }
    }

    /**
     * 是否已经立过锚点。
     *
     * <p>⚠️ 用**显式布尔**而不是「{@code anchorNs == 0} 当哨兵」：
     * 时刻为 0 在真实 {@code nanoTime()} 下不会出现，但那是「碰巧不会」，
     * 不是「不可能」—— 测试里从 t=0 起算就会撞上，一撞整条时间轴全乱。
     * 哨兵值依赖调用方的取值域，属于把正确性外包出去。
     */
    private boolean anchored;

    /** 锚点时刻（纳秒） */
    private long anchorNs;

    /** 锚点对应的位置 */
    private float anchorY;

    /**
     * 上一帧我们把位置设成了多少。
     *
     * <p>用来发现「位置被别人改了」：对不上就重立锚点、本帧不位移。
     */
    private float lastAppliedY;

    /**
     * 开启自动阅读：从 {@code scrollY} 处起算。
     *
     * <p>锚点时刻置 0 —— 第一帧只立锚点不位移，否则「从点开到第一帧」那段空档
     * 会被算进去，一开就窜一小段。
     */
    public void start(float scrollY) {
        anchored = false;
        anchorNs = 0L;
        anchorY = scrollY;
        lastAppliedY = scrollY;
    }

    /** 停下（下次 {@link #start} 重新起算） */
    public void reset() {
        anchored = false;
        anchorNs = 0L;
    }

    /** 是否已经立过锚点（排查/测试用） */
    public boolean isAnchored() {
        return anchored;
    }

    /**
     * 位置被换算过（重排把 scrollY 从旧排版换到新排版）时，锚点跟着平移同样的量。
     *
     * <p>不这么做的话，下一帧会发现「位置和上一帧我设的值对不上」→ 重立锚点、
     * 本帧不位移。每开一次自动裁白边就白丢一帧，密集滚动时一秒能丢好几次，
     * 看着就是「抽」。
     *
     * @param delta 位置被平移了多少（新位置 − 旧位置）
     * @param newScrollY 平移后的位置（写进 {@code lastAppliedY}）
     */
    public void shiftAnchor(float delta, float newScrollY) {
        anchorY += delta;
        lastAppliedY = newScrollY;
    }

    /**
     * 推进一帧。
     *
     * @param nowNs     当前时刻（{@code System.nanoTime()}，只用于求差）
     * @param scrollY   当前滚动位置
     * @param pxPerSec  每秒前进多少**屏幕像素**（已含 density，且**不含 scale**）
     * @param maxScrollY 位置上限（{@code 内容高 × scale − 视口高}，已夹到 >= 0）
     */
    public Step advance(long nowNs, float scrollY, float pxPerSec, float maxScrollY) {
        // ① 第一帧只立锚点
        if (!anchored) {
            rebase(nowNs, scrollY);
            return new Step(scrollY, true);
        }

        // ② 位置被别人改过（重排 / 用户拖 / goPage / 切模式）：以新位置为准重立锚点。
        //    不重立的话，绝对时间轴算出的目标按旧锚点来，下一帧把画面拽回去。
        if (Math.abs(scrollY - lastAppliedY) > EXTERNAL_CHANGE_EPS) {
            rebase(nowNs, scrollY);
            return new Step(scrollY, true);
        }

        final long elapsedNs = nowNs - anchorNs;
        if (elapsedNs <= 0L) return new Step(scrollY, true);

        // ③ 离开太久（切后台、熄屏、被别的东西压住）：不补位移。
        //
        // 判的不是「距上一帧」而是「距锚点」，所以只有真的长时间没跑才会命中。
        // 阈值 1.5s：正常一帧 8~16ms，卡到 1.5 秒已经不属于「卡顿」而是「期间根本没画」。
        if (elapsedNs > LONG_GAP_NS) {
            rebase(nowNs, scrollY);
            return new Step(scrollY, true);
        }

        // ⚠️ 不乘 scale：速度是「屏幕上的观感速度」。放大到 2 倍还按内容像素走，
        //    屏幕上的字会跑得比 1 倍时快一倍。
        float target = anchorY + pxPerSec * (elapsedNs / 1_000_000_000f);

        // ④ 单帧封顶（与绝对时间轴是一对，见类注释第 2 条）
        final float maxStep = pxPerSec * MAX_STEP_SECONDS;
        if (target - lastAppliedY > maxStep) {
            target = lastAppliedY + maxStep;
        }

        // ⑤ 到底了：停在底部并告诉调用方「别续帧了」
        if (target >= maxScrollY - EXTERNAL_CHANGE_EPS) {
            float bottom = Math.max(0f, maxScrollY);
            lastAppliedY = bottom;
            return new Step(bottom, false);
        }

        float applied = clamp(target, 0f, maxScrollY);
        // 防御性分支（正常情况下够不到）：target 已经被上面第 ⑤ 条挡掉，
        // 所以只有 maxScrollY 在两次计算之间变化才可能走到这里。留着是因为
        // 一旦真被夹住而没重立锚点，后续每帧 target 都会超出上限、永远贴着底走，
        // 等排版恢复再「嗖」地追一截 —— 那正是要除掉的回跳。
        if (applied < target - EXTERNAL_CHANGE_EPS) {
            rebase(nowNs, applied);
        }
        lastAppliedY = applied;
        return new Step(applied, true);
    }

    private void rebase(long nowNs, float scrollY) {
        anchored = true;
        anchorNs = nowNs;
        anchorY = scrollY;
        lastAppliedY = scrollY;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}