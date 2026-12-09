package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/** Play-button glow painted without moving the control or its accessibility bounds. */
final class ControlPulse extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int diameter;
    private final float corner;
    private final long period;
    private final long started = SystemClock.uptimeMillis();

    ControlPulse(Context context, int color, int diameter, float corner, long period) {
        super(context);
        this.diameter = Ui.dp(context, diameter);
        this.corner = Ui.dp(context, corner);
        this.period = period;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(context, 1.5f));
        paint.setColor(color);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!PageMotion.animatorsEnabled(getContext()) || !isShown() || getWindowVisibility() != VISIBLE) return;
        long elapsed = SystemClock.uptimeMillis() - started;
        float phase = (elapsed % period) / (float) period;
        float amount = Math.min(1f, phase / .74f);
        paint.setAlpha(Math.round(84 * (1f - amount)));
        float half = diameter * (.5f + .22f * amount);
        float x = getWidth() * .5f, y = getHeight() * .5f;
        float radius = corner * (1f + .44f * amount);
        canvas.drawRoundRect(x - half, y - half, x + half, y + half, radius, radius, paint);
        if (Palette.isLiquid(getContext())) {
            float innerHalf = diameter * (.5f + .11f * amount);
            paint.setAlpha(Math.round(110 * (1f - amount)));
            canvas.drawRoundRect(x - innerHalf, y - innerHalf, x + innerHalf, y + innerHalf, radius, radius, paint);
        }
        postInvalidateDelayed(55);
    }
}
