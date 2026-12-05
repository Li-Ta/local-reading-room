package com.rita.pdftool;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.widget.LinearLayout;

/** One moving highlight behind the real, stationary navigation buttons. */
final class WorkspaceNav extends LinearLayout {
    private final Paint indicator = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final float radius;
    private final int divider, primary, tint;
    private final PageMotion.Sheen sheen;
    private final android.view.animation.Interpolator easing = Glass.press();
    private float light;
    private boolean forward;
    private int selected = -1;
    private float position;
    private ValueAnimator slide;

    WorkspaceNav(Context c) {
        super(c);
        radius = Ui.dp(c, 15);
        divider = Palette.divider(c);
        primary = Palette.primary(c);
        tint = Palette.tint(c);
        sheen = new PageMotion.Sheen(primary, Palette.dark(c));
        setBackgroundColor(Palette.navigation(c));
        setPaddingRelative(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 8));
    }

    void select(int index) {
        if (index == selected) return;
        int previous = selected;
        selected = index;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).setSelected(i == index);
        if (slide != null) slide.cancel();
        light = 0f;
        if (previous < 0 || !isLaidOut() || !isShown() || !PageMotion.animatorsEnabled()) {
            position = index;
            invalidate();
            return;
        }
        // ValueAnimator honors the platform animator duration scale.
        // https://developer.android.com/reference/android/animation/ValueAnimator
        float start = position;
        forward = (getChildAt(index).getLeft() >= getChildAt(previous).getLeft());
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

    @Override protected void dispatchDraw(Canvas canvas) {
        // Draw the indicator before children; hit targets, ripple and focus stay where they are.
        // https://developer.android.com/reference/android/view/ViewGroup#dispatchDraw(android.graphics.Canvas)
        indicator.setColor(divider);
        canvas.drawRect(0, 0, getWidth(), Ui.dp(getContext(), 1), indicator);
        if (selected >= 0 && getChildCount() > 0) {
            int from = Math.max(0, Math.min((int) position, getChildCount() - 1));
            View a = getChildAt(from), b = getChildAt(Math.min(from + 1, getChildCount() - 1));
            float t = position - from;
            float left = mix(a.getLeft(), b.getLeft(), t), right = mix(a.getRight(), b.getRight(), t);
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
        super.dispatchDraw(canvas);
    }

    private static float mix(int a, int b, float t) { return a + (b - a) * t; }

    @Override protected void onDetachedFromWindow() {
        if (slide != null) slide.cancel();
        light = 0f;
        position = selected;
        super.onDetachedFromWindow();
    }
}
