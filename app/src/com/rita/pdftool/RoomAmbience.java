package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/** Slow background light behind the home cards. It neither receives input nor runs in readers. */
final class RoomAmbience extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix transform = new Matrix();
    private final RadialGradient green, warm, pointer;
    private final float density;
    private float pointerX, pointerY;
    private boolean pointerVisible;

    RoomAmbience(Context context) {
        super(context);
        boolean dark = Palette.dark(context);
        green = light(dark ? 0x20647a5e : 0x49b7c9a2);
        warm = light(dark ? 0x146c6749 : 0x43e4d3a8);
        pointer = light(dark ? 0x24bedcaa : 0x60fffce0);
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private static RadialGradient light(int color) {
        return new RadialGradient(0, 0, 1f, color, color & 0xffffff, Shader.TileMode.CLAMP);
    }

    void pointer(float x, float y, boolean visible) {
        pointerX = x;
        pointerY = y;
        pointerVisible = visible;
        if (isShown()) invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!PageMotion.animatorsEnabled(getContext())) return;
        float w = getWidth(), h = getHeight();
        if (w == 0f || h == 0f) return;
        // 仅保留柔和的环境光晕，移除易被误认为轮播点/脏点的漂浮尘点与 70ms 空转重绘。
        drawLight(canvas, green, w * .19f, h * .16f, w * .77f);
        drawLight(canvas, warm, w * .88f, h * .82f, w * .65f);
        if (pointerVisible) drawLight(canvas, pointer, pointerX, pointerY, 115f * density);
    }

    private void drawLight(Canvas canvas, RadialGradient gradient, float x, float y, float radius) {
        transform.setScale(radius, radius);
        transform.postTranslate(x, y);
        gradient.setLocalMatrix(transform);
        paint.setShader(gradient);
        canvas.drawCircle(x, y, radius, paint);
        paint.setShader(null);
    }
}
