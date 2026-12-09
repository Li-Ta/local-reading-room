package com.rita.pdftool;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOverlay;
import android.view.animation.OvershootInterpolator;

/** Original, short-lived feedback drawn entirely inside the existing controls. */
final class PageMotion {
    private PageMotion() { }

    static boolean animatorsEnabled() {
        // API 24–25 still use ValueAnimator's platform duration scaling.
        // https://developer.android.com/reference/android/animation/ValueAnimator#areAnimatorsEnabled()
        return Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
    }

    static boolean animatorsEnabled(android.content.Context context) {
        if (Build.VERSION.SDK_INT >= 26) return animatorsEnabled();
        return android.provider.Settings.Global.getFloat(context.getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
    }

    static void enter(View view, float horizontalDp, float verticalDp, long delay) {
        if (!animatorsEnabled() || !view.isAttachedToWindow()) return;
        view.setAlpha(0f);
        view.setTranslationX(Ui.dp(view.getContext(), horizontalDp));
        view.setTranslationY(Ui.dp(view.getContext(), verticalDp));
        view.animate().alpha(1f).translationX(0f).translationY(0f)
                .setStartDelay(delay).setDuration(340).setInterpolator(Glass.appear()).start();
    }

    static void stagger(ViewGroup parent, int first) {
        int end = Math.min(parent.getChildCount(), first + 7);
        for (int i = first; i < end; i++) enter(parent.getChildAt(i), 0, 14, 32L * (i - first));
    }

    static void rotate(View icon) {
        if (!animatorsEnabled() || !icon.isAttachedToWindow()) return;
        icon.setRotation(0f);
        ObjectAnimator spin = ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 180f, 360f);
        spin.setInterpolator(Glass.appear());
        spin.setDuration(460);
        spin.start();
    }

    static void pop(View icon) {
        if (!animatorsEnabled() || !icon.isAttachedToWindow()) return;
        icon.animate().cancel();
        icon.setScaleX(.78f);
        icon.setScaleY(.78f);
        icon.animate().scaleX(1f).scaleY(1f).setDuration(330).setStartDelay(0)
                .setInterpolator(new OvershootInterpolator(2.1f)).start();
    }

    static void count(android.widget.TextView view, int from, int to, java.util.function.IntFunction<String> label) {
        Object prior = view.getTag();
        if (prior instanceof ValueAnimator) ((ValueAnimator) prior).cancel();
        if (!animatorsEnabled() || !view.isAttachedToWindow() || from == to) {
            view.setText(label.apply(to));
            return;
        }
        ValueAnimator animator = ValueAnimator.ofInt(from, to);
        view.setTag(animator);
        animator.setDuration(520);
        animator.setInterpolator(Glass.appear());
        animator.addUpdateListener(a -> view.setText(label.apply((Integer) a.getAnimatedValue())));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (view.getTag() == animation) view.setTag(null);
            }
        });
        animator.start();
    }

    /** Mouse and hovering stylus only. Touch uses the control's own ripple. */
    static void coverHover(View card, float tilt) {
        card.setOnHoverListener(new View.OnHoverListener() {
            Glow spotlight;

            @Override public boolean onHover(View view, MotionEvent event) {
                if (!animatorsEnabled() || event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
                    if (spotlight != null) view.getOverlay().remove(spotlight);
                    spotlight = null;
                    view.setRotationX(0f);
                    view.setRotationY(0f);
                    view.setTranslationZ(0f);
                    return false;
                }
                int tool = event.getToolType(0);
                if (tool != MotionEvent.TOOL_TYPE_MOUSE && tool != MotionEvent.TOOL_TYPE_STYLUS) return false;
                if (spotlight == null) {
                    spotlight = new Glow(Ui.dp(view.getContext(), 138),
                            Palette.dark(view.getContext()) ? 0x18dcebc8 : 0x44fffce6);
                    spotlight.setBounds(0, 0, view.getWidth(), view.getHeight());
                    view.getOverlay().add(spotlight);
                    tap(view);
                }
                spotlight.move(event.getX(), event.getY());
                view.setRotationX((.5f - event.getY() / Math.max(1, view.getHeight())) * tilt);
                view.setRotationY((event.getX() / Math.max(1, view.getWidth()) - .5f) * tilt);
                view.setTranslationZ(Ui.dp(view.getContext(), 2));
                return false;
            }
        });
    }

    static void themeGlow(View view) {
        if (!animatorsEnabled() || !view.isAttachedToWindow() || view.getWidth() == 0 || view.getHeight() == 0) return;
        Glow glow = new Glow(view.getWidth(), Palette.dark(view.getContext()) ? 0x339dbe93 : 0x99fffce6);
        glow.setBounds(0, 0, view.getWidth(), view.getHeight());
        glow.move(view.getWidth() * .5f, view.getHeight() * .18f);
        glow.setAlpha(0);
        view.getOverlay().add(glow);
        ValueAnimator pulse = ValueAnimator.ofFloat(0f, 1f);
        pulse.setDuration(610);
        pulse.addUpdateListener(a -> glow.setAlpha(Math.round((float) Math.sin(Math.PI * a.getAnimatedFraction()) * 255)));
        pulse.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) { view.getOverlay().remove(glow); }
        });
        pulse.start();
    }

    /** A low-frequency glint over the featured artwork. */
    static final class CoverGleam extends View {
        private final Sheen sheen;
        private final RectF bounds = new RectF();
        private final Rect visible = new Rect();
        private final ValueAnimator glide = ValueAnimator.ofFloat(0f, 1f);
        private final Runnable sweep = this::sweep;
        private float progress;

        CoverGleam(android.content.Context context) {
            super(context);
            sheen = new Sheen(Palette.dark(context) ? 0x42dfedcf : 0x64fff8db);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            glide.setDuration(1230);
            glide.setInterpolator(Glass.appear());
            glide.addUpdateListener(a -> {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            });
        }

        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            stop();
            if (visible && animatorsEnabled(getContext())) postDelayed(sweep, 2400);
        }

        @Override protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        private void stop() {
            removeCallbacks(sweep);
            glide.cancel();
            progress = 0f;
        }

        private void sweep() {
            if (!isShown() || getWindowVisibility() != VISIBLE || !animatorsEnabled(getContext())) return;
            if (getLocalVisibleRect(visible)) glide.start();
            postDelayed(sweep, 6800);
        }

        @Override protected void onDraw(Canvas canvas) {
            bounds.set(0, 0, getWidth(), getHeight());
            sheen.draw(canvas, bounds, Ui.dp(getContext(), 10), progress);
        }
    }

    private static final class Glow extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix matrix = new Matrix();
        private final RadialGradient gradient;

        Glow(float radius, int color) {
            gradient = new RadialGradient(0, 0, Math.max(1, radius), color, color & 0xffffff, Shader.TileMode.CLAMP);
            paint.setShader(gradient);
        }

        void move(float x, float y) {
            matrix.setTranslate(x, y);
            gradient.setLocalMatrix(matrix);
            invalidateSelf();
        }

        @Override public void draw(Canvas canvas) { canvas.drawRect(getBounds(), paint); }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A progress bar that can grow and sweep without affecting layout or recorded progress. */
    static final class Progress extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF fill = new RectF();
        private final Sheen sheen;
        private final int trackColor, fillColor;
        private final boolean shimmer;
        private float value;
        private long started;
        private ValueAnimator transition;
        private float target;

        Progress(android.content.Context context, int trackColor, int fillColor, boolean shimmer) {
            super(context);
            this.trackColor = trackColor;
            this.fillColor = fillColor;
            this.shimmer = shimmer;
            sheen = new Sheen(fillColor, Palette.dark(context));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setFraction(float fraction) {
            value = Math.max(0f, Math.min(1f, fraction));
            invalidate();
        }

        void easeTo(float fraction) {
            if (target == fraction) return;
            target = fraction;
            if (transition != null) transition.cancel();
            if (!isAttachedToWindow() || !animatorsEnabled(getContext())) {
                setFraction(fraction);
                return;
            }
            if (transition == null) {
                transition = new ValueAnimator();
                transition.setDuration(120);
                transition.setInterpolator(new android.view.animation.LinearInterpolator());
                transition.addUpdateListener(a -> setFraction((Float) a.getAnimatedValue()));
            }
            transition.setFloatValues(value, fraction);
            transition.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (transition != null) transition.cancel();
            super.onDetachedFromWindow();
        }

        void grow() {
            if (animatorsEnabled()) started = android.os.SystemClock.uptimeMillis();
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float radius = getHeight() * .5f;
            paint.setColor(trackColor);
            canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
            boolean animate = started > 0 && animatorsEnabled(getContext())
                    && isShown() && getWindowVisibility() == View.VISIBLE;
            float elapsed = animate ? (android.os.SystemClock.uptimeMillis() - started) / 900f : 1f;
            float remaining = 1f - Math.min(1f, elapsed);
            float width = getWidth() * value * (1f - remaining * remaining * remaining);
            if (width <= 0f) {
                if (animate && value > 0f) postInvalidateDelayed(38);
                return;
            }
            fill.set(0, 0, width, getHeight());
            paint.setColor(fillColor);
            canvas.drawRoundRect(fill, radius, radius, paint);
            if (Palette.isLiquid(getContext()) && getHeight() >= 4) {
                paint.setColor(0x55FFFFFF);
                canvas.drawRoundRect(0f, 0f, width, getHeight() * .42f, radius, radius, paint);
            }
            if (animate && shimmer) {
                float sweep = (elapsed * .3f) % 1f;
                sheen.draw(canvas, fill, radius, Math.max(0f, (sweep - .55f) / .4f), 140);
            }
            if (animate && (elapsed < 1f || shimmer && elapsed < 7f)) postInvalidateDelayed(38);
        }
    }

    /** A narrow gradient band translated across the same rounded rect as the navigation indicator. */
    static final class Sheen {
        private final Matrix transform = new Matrix();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final LinearGradient gradient;

        Sheen(int accent, boolean dark) {
            this(dark ? (accent & 0xffffff) | 0x68_000000 : 0xca_ffffff);
        }

        private Sheen(int bright) {
            gradient = new LinearGradient(0f, 0f, 1f, .35f,
                    new int[]{0x00ffffff, bright, 0x00ffffff}, new float[]{0f, .46f, 1f}, Shader.TileMode.CLAMP);
            paint.setShader(gradient);
        }

        void draw(Canvas canvas, RectF bounds, float radius, float progress) {
            draw(canvas, bounds, radius, progress, 255);
        }

        void draw(Canvas canvas, RectF bounds, float radius, float progress, int alpha) {
            if (alpha == 0 || progress <= 0f || progress >= 1f || bounds.isEmpty()) return;
            float band = bounds.width() * .62f;
            // https://developer.android.com/reference/android/graphics/Shader#setLocalMatrix(android.graphics.Matrix)
            transform.setScale(band, bounds.height());
            transform.postTranslate(bounds.left - band + (bounds.width() + band) * progress, bounds.top);
            gradient.setLocalMatrix(transform);
            paint.setAlpha(Math.round(alpha * (float) Math.sin(Math.PI * progress)));
            canvas.drawRoundRect(bounds, radius, radius, paint);
        }
    }

    static void click(View view, View.OnClickListener action) {
        click(view, Palette.primary(view.getContext()), action);
    }

    static void click(View view, int color, View.OnClickListener action) {
        view.setOnClickListener(v -> {
            tap(v, color);
            action.onClick(v);
        });
    }

    static void tap(View view) { tap(view, Palette.primary(view.getContext())); }

    static void tapAfterLayout(View view) { tapAfterLayout(view, Palette.primary(view.getContext())); }

    static void tapAfterLayout(View view, int color) {
        if (!animatorsEnabled()) return;
        if (view.isLaidOut()) {
            tap(view, color);
            return;
        }
        // A filter click rebuilds the row; the effect belongs to the newly laid-out selection.
        // https://developer.android.com/reference/android/view/View#addOnLayoutChangeListener(android.view.View.OnLayoutChangeListener)
        view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                v.removeOnLayoutChangeListener(this);
                tap(v, color);
            }
        });
    }

    static void tap(View view, int color) {
        if (!animatorsEnabled() || !view.isAttachedToWindow() || !view.isShown()
                || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        Object previous = view.getTag(R.id.page_motion_sweep);
        if (previous instanceof Sweep) ((Sweep) previous).animator.cancel();
        new Sweep(view, color).start();
    }

    /** Visual overlay only: does not animate the text, move the hit target or consume gestures. */
    private static final class Sweep extends Drawable implements View.OnAttachStateChangeListener {
        private final View view;
        private final ViewOverlay overlay;
        private final Sheen sheen;
        private final RectF shape = new RectF();
        private final float radius;
        private final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        private float progress;
        private int alpha = 255;

        Sweep(View view, int color) {
            this.view = view;
            overlay = view.getOverlay();
            sheen = new Sheen((color & 0xffffff) | 0x64_000000);
            radius = Ui.dp(view.getContext(), Palette.controlRadius(view.getContext()));
            int border = Ui.dp(view.getContext(), 3);
            setBounds(0, 0, view.getWidth(), view.getHeight());
            shape.set(getBounds());
            shape.inset(border, border);
        }

        void start() {
            // https://developer.android.com/reference/android/view/ViewOverlay
            view.setTag(R.id.page_motion_sweep, this);
            view.addOnAttachStateChangeListener(this);
            overlay.add(this);
            animator.setDuration(320);
            animator.setInterpolator(null);
            animator.addUpdateListener(a -> { progress = a.getAnimatedFraction(); invalidateSelf(); });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    overlay.remove(Sweep.this);
                    view.removeOnAttachStateChangeListener(Sweep.this);
                    if (view.getTag(R.id.page_motion_sweep) == Sweep.this) view.setTag(R.id.page_motion_sweep, null);
                }
            });
            animator.start();
        }

        @Override public void draw(Canvas canvas) {
            float t = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 1f - progress : progress;
            sheen.draw(canvas, shape, radius, t, alpha);
        }
        @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
        @Override public int getAlpha() { return alpha; }
        @Override public void setColorFilter(ColorFilter filter) { sheen.paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void onViewAttachedToWindow(View attached) { }
        @Override public void onViewDetachedFromWindow(View detached) { animator.cancel(); }
    }

    static final class Favorite implements View.OnAttachStateChangeListener {
        private final View button;
        private final boolean bounce;
        private final Ring ring;
        private ValueAnimator animator;
        private ViewOverlay overlay;

        Favorite(View button, int accent, boolean bounce) {
            this.button = button;
            this.bounce = bounce;
            ring = new Ring(accent, button.getResources().getDisplayMetrics().density);
        }

        void play() {
            stop();
            if (!animatorsEnabled() || !button.isAttachedToWindow() || !button.isShown() || button.getWidth() <= 0 || button.getHeight() <= 0) return;
            // A drawable overlay is visual only; the underlying control still owns input and accessibility.
            // https://developer.android.com/reference/android/view/ViewOverlay
            ring.setBounds(0, 0, button.getWidth(), button.getHeight());
            ring.progress = 0f;
            overlay = button.getOverlay();
            overlay.add(ring);
            button.addOnAttachStateChangeListener(this);
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(340);
            animator.setInterpolator(null);
            animator.addUpdateListener(a -> {
                float t = a.getAnimatedFraction();
                ring.progress = t;
                ring.invalidateSelf();
                if (bounce) {
                    float amount = t < .34f ? t / .34f : (1f - t) / .66f;
                    button.setScaleX(1f + .13f * amount);
                    button.setScaleY(1f + .13f * amount);
                }
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) { if (animation == animator) clear(); }
            });
            animator.start();
        }

        void stop() {
            if (animator != null) animator.cancel();
            clear();
        }

        private void clear() {
            animator = null;
            if (overlay == null) return;
            overlay.remove(ring);
            overlay = null;
            button.removeOnAttachStateChangeListener(this);
            if (bounce) { button.setScaleX(1f); button.setScaleY(1f); }
        }

        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) { stop(); }
    }

    static final class Ring extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private int opacity = 255;
        float progress;

        Ring(int color, float density) {
            paint.setColor(color);
            this.density = density;
        }

        @Override public void draw(Canvas canvas) {
            float t = progress;
            if (t <= 0f || t >= 1f) return;
            float room = Math.min(getBounds().width(), getBounds().height()) * .5f;
            if (room <= 4f * density) return;
            float x = getBounds().exactCenterX(), y = getBounds().exactCenterY();
            float ease = 1f - (1f - t) * (1f - t);
            float radius = room * (.48f + .36f * ease);
            int strength = Math.round(opacity * .77f * Math.min(1f, t * 7f) * (1f - t));
            paint.setAlpha(strength);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(density * (2f - t));
            canvas.drawCircle(x, y, radius, paint);
            paint.setStyle(Paint.Style.FILL);
            float orbit = room * (.64f + .28f * ease);
            float dot = density * (1.65f - .6f * t);
            canvas.drawCircle(x + orbit * .71f, y - orbit * .71f, dot, paint);
            canvas.drawCircle(x - orbit * .93f, y - orbit * .37f, dot * .83f, paint);
            canvas.drawCircle(x + orbit * .36f, y + orbit * .93f, dot * .70f, paint);
        }

        @Override public void setAlpha(int alpha) { opacity = alpha; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
