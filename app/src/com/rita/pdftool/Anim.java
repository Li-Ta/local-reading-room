package com.rita.pdftool;

import android.view.MotionEvent;
import android.view.View;

/**
 * 动效小工具箱（全静态，无状态）。
 *
 * <h3>设计取向</h3>
 * <ul>
 *   <li><b>只用 View.animate()</b>：它是对 View 属性的「隐式动画」，
 *       不用自己算插值、不用管 Choreographer，也没有第三方依赖；
 *       {@code ObjectAnimator} 要额外管生命周期（不 cancel 会泄漏/幽灵回调），
 *       在这个规模上不值得。</li>
 *   <li><b>属性组合固定</b>：iOS 那种「东西弹出来」的感觉 = 透明度 + 轻微缩放 + 一点点位移。
 *       只做其中一项（比如纯淡入）会显得干瘪；全上又显得花。
 *       这里把比例定死在 0.98 / 0.995 这种「几乎看不出来但确实有」的量级上，
 *       因为用户不该注意到动效本身，只该觉得「顺」。</li>
 *   <li><b>时长统一走 {@link Glass} 的常量</b>：动效时长散落在各处是 UI 不一致的头号来源。</li>
 * </ul>
 *
 * <h3>⚠️ 调用时机</h3>
 * 所有方法都在调用那一刻<b>立即</b>把 View 设成起始态再开始动画。
 * 所以必须在 View 已经挂到窗口之后调（{@code addView} 之后、或在
 * {@code onAttachedToWindow} 里），否则第一帧可能看不到起始态。
 */
public final class Anim {

    private Anim() { }

    /** 出现动画里那点位移（dp） */
    private static final float APPEAR_SHIFT_DP = 8f;

    /**
     * 「弹出来」：淡入 + 从 0.98 放大到 1 + 从下方 8dp 归位。
     *
     * <p>位移取 8dp 而不是 24dp：这类小面板（导航条、工具条）本来就在屏幕边缘，
     * 位移大了会像整块飞进来，反而显廉价。
     */
    public static void appearIn(View v) {
        if (v == null) return;
        final float shift = Glass.dp(v.getContext(), APPEAR_SHIFT_DP);

        // 先 cancel：宿主可能正在做别的动画（比如翻页带来的 translationY），
        // 不取消会两条动画抢同一个属性，表现为抖动
        v.animate().cancel();

        v.setAlpha(0f);
        v.setScaleX(0.98f);
        v.setScaleY(0.98f);
        v.setTranslationY(shift);

        v.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(Glass.DUR_APPEAR_MS)
                .setInterpolator(Glass.appear())
                .start();
    }

        /**
     * 给 View 挂「按下缩一点」的反馈。
     *
     * <p>注意两件事：
     * <ol>
     *   <li><b>返回 false 不消费触摸</b>。onTouch 拿到 DOWN 只用来缩一下，
     *       立刻把事件还回去，View 自己的点击处理照常走 ——
     *       如果 return true，OnClickListener 就永远不会被触发（这是最常见的坑）。</li>
     *   <li><b>会覆盖 View 已有的 OnTouchListener</b>（View 没有公开的
     *       getOnTouchListener，没法读出旧的再串联）。宿主如果自己也设过监听，
     *       请把缩放逻辑并进你自己的监听里，不要两边都设。</li>
     * </ol>
     *
     * <p>另外：这里挂的是<b>输入框自身的</b>触摸事件。
     * 对 ViewGroup（比如整条导航栏）调用时，手指落在子视图上不会冒泡到这里，
     * 只有在空白区域按下才有反应 —— 想要每个子按钮都有反馈，
     * 就对每个子按钮单独 {@code bindPress}。
     */
    public static void bindPress(View v) {
        if (v == null) return;
        if (Palette.isLiquid(v.getContext())) {
            LiquidGlass.bindSpringPress(v);
            return;
        }
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        // cancel 先停掉上一条（可能还在回弹的）动画，
                        // 否则连点时两条动画抢 scaleX 会看到抖动
                        view.animate().cancel();
                        view.animate()
                                .scaleX(Glass.PRESS_SCALE)
                                .scaleY(Glass.PRESS_SCALE)
                                .setDuration(Glass.DUR_PRESS_MS)
                                .setInterpolator(Glass.press())
                                .start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        view.animate().cancel();
                        view.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                // 回弹比按下慢（260 vs 90）：松手后那点「弹回去」的余韵
                                // 才是拟物感的来源；反过来会显得急躁。
                                // 曲线用 overshoot 而不是 press()：0.93 → 1.0 之间多冲出去一点
                                // 再收回来，就是 iOS 那种「橡皮筋」手感。
                                .setDuration(Glass.DUR_RELEASE_MS)
                                .setInterpolator(Glass.spring())
                                .start();
                        break;
                    default:
                        break;
                }
                // 永远不消费：点击、长按、按压涟漪（如果有）都交给 View 自己
                return false;
            }
        });
    }

    // ==================== 横向滑入（1.16.0） ====================

        /**
     * 滑入起点相对页宽的比例。
     *
     * <p>0.34 而不是 1.0：整页宽的位移在 260ms 内跑完，速度过快会糊成一片、
     * 也更容易和列表的首次绘制抢帧。三分之一页宽足够看出「是从侧面来的」，
     * 又不会让新页面的头几帧是空白的。
     */
    private static final float SLIDE_EDGE = 0.34f;
}
