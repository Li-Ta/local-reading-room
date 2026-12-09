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
    private final RadialGradient green, warm, pointer, liquidOrb;
    private final boolean liquid;
    private final float density;
    private float pointerX, pointerY;
    private boolean pointerVisible;

    RoomAmbience(Context context) {
        super(context);
        boolean dark = Palette.dark(context);
        UiPreset preset = Palette.preset(context);
        liquid = preset.isLiquidGlass();
        if (liquid) {
            green = light(preset.orb1(dark));
            warm = light(preset.orb2(dark));
            int orb3 = preset.orb3(dark);
            liquidOrb = orb3 != 0 ? light(orb3) : null;
            pointer = light(dark ? LiquidGlass.withAlpha(preset.primary(true), 0x44) : 0x78FFFFFF);
        } else {
            green = light(dark ? 0x20647a5e : 0x49b7c9a2);
            warm = light(dark ? 0x146c6749 : 0x43e4d3a8);
            liquidOrb = null;
            pointer = light(dark ? 0x24bedcaa : 0x60fffce0);
        }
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
        // 液态玻璃模式下全屏极光由 WorkspaceView 根背景无缝承载，此处仅绘指针柔光避免双重叠加。
        if (!liquid) {
            drawLight(canvas, green, w * .19f, h * .16f, w * .77f);
            drawLight(canvas, warm, w * .88f, h * .82f, w * .65f);
        }
        if (pointerVisible) drawLight(canvas, pointer, pointerX, pointerY, 115f * density);
    }

    /** 液态玻璃全屏无接缝极光画布：从顶栏平滑延伸至底部悬浮胶囊，静止零空转开销。 */
    static android.graphics.drawable.Drawable backdrop(Context context) {
        boolean dark = Palette.dark(context);
        UiPreset preset = Palette.preset(context);
        int bg = preset.background(dark);
        RadialGradient o1 = light(preset.orb1(dark));
        RadialGradient o2 = light(preset.orb2(dark));
        int c3 = preset.orb3(dark);
        RadialGradient o3 = c3 != 0 ? light(c3) : null;
        return new android.graphics.drawable.Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Matrix m = new Matrix();

            @Override public void draw(Canvas canvas) {
                android.graphics.Rect b = getBounds();
                float w = b.width(), h = b.height();
                if (w <= 0f || h <= 0f) return;
                p.setShader(null);
                p.setColor(bg);
                canvas.drawRect(b, p);
                orb(canvas, o1, b.left + w * .14f, b.top + h * .10f, w * .86f);
                orb(canvas, o2, b.left + w * .90f, b.top + h * .76f, w * .80f);
                if (o3 != null) {
                    orb(canvas, o3, b.left + w * .84f, b.top + h * .22f, w * .64f);
                    orb(canvas, o3, b.left + w * .10f, b.top + h * .88f, w * .58f);
                }
            }

            private void orb(Canvas canvas, RadialGradient g, float x, float y, float r) {
                m.setScale(r, r);
                m.postTranslate(x, y);
                g.setLocalMatrix(m);
                p.setShader(g);
                canvas.drawCircle(x, y, r, p);
                p.setShader(null);
            }

            @Override public void setAlpha(int alpha) { }
            @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) { }
            @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
        };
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
