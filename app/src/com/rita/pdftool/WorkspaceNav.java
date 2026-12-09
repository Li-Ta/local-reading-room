package com.rita.pdftool;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Choreographer;
import android.view.View;
import android.widget.LinearLayout;

/** One moving highlight behind the real, stationary navigation buttons. */
final class WorkspaceNav extends LinearLayout implements Choreographer.FrameCallback {
    private final Paint indicator = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final float radius;
    private final int divider, primary, tint;
    private final boolean liquid;
    private final LiquidGlass.SurfaceDrawable liquidLens;
    private final LiquidGlass.Spring lensSpring;
    private final PageMotion.Sheen sheen;
    private final android.view.animation.Interpolator easing = Glass.press();
    private float light;
    private boolean forward;
    private int selected = -1;
    private float position;
    private ValueAnimator slide;
    private boolean springRunning;
    private long lastFrameNs;

    WorkspaceNav(Context c) {
        super(c);
        liquid = Palette.isLiquid(c);
        radius = Ui.dp(c, liquid ? 24 : 15);
        divider = Palette.divider(c);
        primary = Palette.primary(c);
        tint = Palette.tint(c);
        sheen = new PageMotion.Sheen(primary, Palette.dark(c));
        if (liquid) {
            liquidLens = LiquidGlass.surface(c, LiquidGlass.Material.LENS, 24);
            lensSpring = new LiquidGlass.Spring(0f, 300f, 0.58f);
            setBackground(LiquidGlass.surface(c, LiquidGlass.Material.CLEAR, 28));
            setElevation(Ui.dp(c, 6));
            setClipToOutline(true);
            setPaddingRelative(Ui.dp(c, 8), Ui.dp(c, 5), Ui.dp(c, 8), Ui.dp(c, 5));
        } else {
            liquidLens = null;
            lensSpring = null;
            setBackgroundColor(Palette.navigation(c));
            setPaddingRelative(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 8));
        }
    }

    void select(int index) {
        if (index == selected) return;
        int previous = selected;
        selected = index;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).setSelected(i == index);
        if (slide != null) slide.cancel();
        stopSpring();
        light = 0f;
        if (previous < 0 || !isLaidOut() || !isShown() || !PageMotion.animatorsEnabled()) {
            position = index;
            if (lensSpring != null) lensSpring.snap(index);
            applyLensMagnify(index);
            invalidate();
            return;
        }
        forward = (getChildAt(index).getLeft() >= getChildAt(previous).getLeft());
        if (liquid && lensSpring != null) {
            lensSpring.value = position;
            lensSpring.setTarget(index);
            springRunning = true;
            lastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
            return;
        }
        // ValueAnimator honors the platform animator duration scale.
        // https://developer.android.com/reference/android/animation/ValueAnimator
        float start = position;
        slide = ValueAnimator.ofFloat(0f, 1f);
        slide.setDuration(500);
        slide.setInterpolator(null);
        slide.addUpdateListener(animation -> {
            float t = animation.getAnimatedFraction();
            float travel = Math.min(1f, t / .68f);
            position = start + (index - start) * easing.getInterpolation(travel);
            light = Math.max(0f, (t - .46f) / .54f);
            invalidate();
        });
        slide.start();
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!springRunning || lensSpring == null || !isAttachedToWindow()) {
            springRunning = false;
            return;
        }
        float dt = lastFrameNs == 0L ? (1f / 60f) : (frameTimeNanos - lastFrameNs) / 1_000_000_000f;
        lastFrameNs = frameTimeNanos;
        boolean moving = lensSpring.step(dt);
        position = Math.max(0f, Math.min(Math.max(0, getChildCount() - 1), lensSpring.value));
        float speed = Math.min(1f, Math.abs(lensSpring.velocity) * 0.08f);
        light = moving ? Math.min(0.95f, 0.25f + speed * 0.7f) : 0f;
        applyLensMagnify(position);
        invalidate();
        if (moving) {
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            springRunning = false;
            position = selected;
            light = 0f;
            applyLensMagnify(selected);
            invalidate();
        }
    }

    /** 液态放大镜透镜滑过页签时，对靠近透镜中心的按钮产生微妙放大效果。 */
    private void applyLensMagnify(float pos) {
        if (!liquid) return;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            float dist = Math.abs(i - pos);
            float boost = Math.max(0f, 1f - dist);
            float scale = 1f + 0.055f * boost * boost;
            child.setScaleX(scale);
            child.setScaleY(scale);
        }
    }

    private void stopSpring() {
        if (!springRunning) return;
        springRunning = false;
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        // Draw the indicator before children; hit targets, ripple and focus stay where they are.
        // https://developer.android.com/reference/android/view/ViewGroup#dispatchDraw(android.graphics.Canvas)
        if (!liquid) {
            indicator.setColor(divider);
            canvas.drawRect(0, 0, getWidth(), Ui.dp(getContext(), 1), indicator);
        }
        if (selected >= 0 && getChildCount() > 0) {
            int last = getChildCount() - 1;
            int from = Math.max(0, Math.min((int) position, last));
            View a = getChildAt(from), b = getChildAt(Math.min(from + 1, last));
            float t = position - from;
            float left = mix(a.getLeft(), b.getLeft(), t), right = mix(a.getRight(), b.getRight(), t);
            if (liquid && liquidLens != null) {
                float vel = lensSpring != null ? Math.min(1f, Math.abs(lensSpring.velocity) * 0.07f) : 0f;
                float halfW = (right - left) * (0.45f + 0.08f * vel);
                float center = (left + right) * 0.5f;
                float padY = Ui.dp(getContext(), 3) + Ui.dp(getContext(), 2f) * vel;
                float l = Math.max(getPaddingLeft() + Ui.dp(getContext(), 2), center - halfW);
                float r = Math.min(getWidth() - getPaddingRight() - Ui.dp(getContext(), 2), center + halfW);
                bounds.set(l, getPaddingTop() + padY, r, getHeight() - getPaddingBottom() - padY);
                liquidLens.setBounds(Math.round(bounds.left), Math.round(bounds.top),
                        Math.round(bounds.right), Math.round(bounds.bottom));
                liquidLens.setHotspotGlow(bounds.width() * (forward ? 0.65f : 0.35f),
                        bounds.height() * 0.35f, 0.25f + 0.50f * vel);
                liquidLens.draw(canvas);
                if (light > 0f && light < 1f) sheen.draw(canvas, bounds, radius, forward ? light : 1f - light);
            } else {
                indicator.setColor(primary);
                canvas.drawRoundRect(left, -Ui.dp(getContext(), 2), right, Ui.dp(getContext(), 3),
                        Ui.dp(getContext(), 3), Ui.dp(getContext(), 3), indicator);
                float half = Math.min((right - left) * .45f, Ui.dp(getContext(), 22));
                float center = (left + right) * .5f;
                bounds.set(center - half, getPaddingTop() + Ui.dp(getContext(), 3),
                        center + half, getPaddingTop() + Ui.dp(getContext(), 32));
                indicator.setColor(tint);
                canvas.drawRoundRect(bounds, radius, radius, indicator);
                if (light > 0f && light < 1f) sheen.draw(canvas, bounds, radius, forward ? light : 1f - light);
            }
        }
        super.dispatchDraw(canvas);
    }

    private static float mix(int a, int b, float t) { return a + (b - a) * t; }

    @Override protected void onDetachedFromWindow() {
        if (slide != null) slide.cancel();
        stopSpring();
        light = 0f;
        position = selected;
        super.onDetachedFromWindow();
    }
}
