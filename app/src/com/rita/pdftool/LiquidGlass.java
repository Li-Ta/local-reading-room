package com.rita.pdftool;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.Switch;

/**
 * 原生 Android 液态玻璃（Liquid Glass）视觉材质与弹簧物理内核。
 *
 * <p>设计原则对齐 Liquid Glass UI：
 * <ul>
 *   <li><b>API 33+ AGSL GPU 着色器</b>：真实圆角弯月面法线折射高光、棱镜色散与触摸焦散；</li>
 *   <li><b>API 24–32 自动优雅降级</b>：多层晶透渐变 + 顶部高光弧 + 菲涅尔发丝描边，永不出现白块；</li>
 *   <li><b>静止零开销（Free at rest）</b>：阻尼谐振弹簧只在位置或速度未收敛时运行，归稳后立即停帧；</li>
 *   <li><b>严格遵循系统减弱动态效果</b>：关闭系统动画时立即瞬时到位。</li>
 * </ul>
 */
final class LiquidGlass {
    private LiquidGlass() { }

    /** 液态玻璃材质档位 */
    enum Material {
        /** 晶透悬浮层（导航胶囊、控件和预览卡片）。弹窗使用 AppDialogs 的磨砂底色。 */
        CLEAR,
        /** 主色调着墨玻璃（主按钮、选中标签、强调操作） */
        TINTED,
        /** 磨砂晶透卡片（书架卡、设置分组、输入框） */
        FROSTED,
        /** 透明透镜（底栏滑动放大镜、滑块拇指透镜、分段选中块） */
        LENS
    }

    // ==================== 真实阻尼谐振弹簧（纯数学，可独立单测） ====================

    /**
     * 二阶阻尼谐振弹簧：{@code a = -k * (x - target) - c * v}，其中 {@code c = 2 * zeta * sqrt(k)}。
     * 采用半隐式欧拉 + 子步积分，保证在 60/120Hz 或掉帧情况下都绝对数值稳定。
     */
    static final class Spring {
        float value;
        float velocity;
        float target;
        final float stiffness;
        final float dampingRatio;

        Spring(float initial, float stiffness, float dampingRatio) {
            this.value = initial;
            this.target = initial;
            this.stiffness = stiffness;
            this.dampingRatio = dampingRatio;
        }

        void snap(float v) {
            value = v;
            target = v;
            velocity = 0f;
        }

        void setTarget(float t) {
            target = t;
        }

        boolean isAtRest() {
            return Math.abs(target - value) < 0.0008f && Math.abs(velocity) < 0.004f;
        }

        /** 推进 {@code dtSec} 秒，返回是否仍在运动。 */
        boolean step(float dtSec) {
            if (isAtRest()) {
                value = target;
                velocity = 0f;
                return false;
            }
            float clamped = Math.min(Math.max(dtSec, 0.001f), 0.05f);
            float c = 2f * dampingRatio * (float) Math.sqrt(stiffness);
            int subSteps = clamped > 0.016f ? 3 : 2;
            float h = clamped / subSteps;
            for (int i = 0; i < subSteps; i++) {
                float force = -stiffness * (value - target) - c * velocity;
                velocity += force * h;
                value += velocity * h;
            }
            if (isAtRest()) {
                value = target;
                velocity = 0f;
                return false;
            }
            return true;
        }
    }

    /** 绑定到单个 View 的轻量级弹簧按压膨胀 + 触摸焦散驱动器（静止时自动注销 Choreographer）。 */
    static void bindSpringPress(View view) {
        if (view == null) return;
        view.setOnTouchListener(new SpringPressListener());
    }

    private static final class SpringPressListener implements View.OnTouchListener, Choreographer.FrameCallback {
        private View host;
        private final Spring scale = new Spring(1f, 380f, 0.44f);
        private final Spring hot = new Spring(0f, 260f, 0.72f);
        private boolean running;
        private long lastNs;
        private float touchX, touchY;

        @Override
        public boolean onTouch(View view, MotionEvent e) {
            host = view;
            touchX = e.getX();
            touchY = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (!PageMotion.animatorsEnabled(view.getContext())) return false;
                    // Liquid Glass 按钮按下时微微膨胀或轻压聚光：小按钮微胀(1.035)，大卡片轻压(0.975)
                    boolean compact = Math.max(view.getWidth(), view.getHeight()) <= Ui.dp(view.getContext(), 96);
                    scale.setTarget(compact ? 1.035f : 0.978f);
                    hot.setTarget(1f);
                    updateDrawableHotspot(view, touchX, touchY, Math.max(0.25f, hot.value));
                    ensureRunning();
                    break;
                case MotionEvent.ACTION_MOVE:
                    updateDrawableHotspot(view, touchX, touchY, hot.value);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    scale.setTarget(1f);
                    hot.setTarget(0f);
                    ensureRunning();
                    break;
                default:
                    break;
            }
            return false;
        }

        private void ensureRunning() {
            if (running || host == null || !host.isAttachedToWindow()) return;
            running = true;
            lastNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (host == null || !host.isAttachedToWindow()) {
                running = false;
                return;
            }
            float dt = lastNs == 0L ? (1f / 60f) : (frameTimeNanos - lastNs) / 1_000_000_000f;
            lastNs = frameTimeNanos;
            boolean a = scale.step(dt);
            boolean b = hot.step(dt);
            host.setScaleX(scale.value);
            host.setScaleY(scale.value);
            updateDrawableHotspot(host, touchX, touchY, hot.value);
            if (a || b) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                running = false;
                host.setScaleX(1f);
                host.setScaleY(1f);
                updateDrawableHotspot(host, touchX, touchY, 0f);
            }
        }

        private static void updateDrawableHotspot(View v, float x, float y, float strength) {
            Drawable bg = v.getBackground();
            if (bg instanceof SurfaceDrawable) {
                ((SurfaceDrawable) bg).setHotspotGlow(x, y, strength);
            } else if (bg instanceof RippleDrawable) {
                RippleDrawable r = (RippleDrawable) bg;
                if (r.getNumberOfLayers() > 0 && r.getDrawable(0) instanceof SurfaceDrawable) {
                    ((SurfaceDrawable) r.getDrawable(0)).setHotspotGlow(x, y, strength);
                }
            }
        }
    }

    // ==================== 液态玻璃表面 Drawable（API 33+ AGSL / API 24-32 Canvas） ====================

    static SurfaceDrawable surface(Context c, Material material, float radiusDp) {
        return surface(c, material, radiusDp, Palette.dark(c), 0);
    }

    static SurfaceDrawable surface(Context c, Material material, float radiusDp, boolean dark, int customTint) {
        UiPreset preset = Palette.preset(c);
        int accent = preset.primary(dark);
        int cardBase = preset.card(dark);
        int surfaceBase = preset.surface(dark);
        int tintBase = preset.tint(dark);
        int top, bottom;
        float refraction;
        switch (material) {
            case TINTED: {
                int base = customTint != 0 ? customTint : accent;
                top = withAlpha(lighten(base, dark ? 0.16f : 0.14f), dark ? 0xE8 : 0xEB);
                bottom = withAlpha(darken(base, dark ? 0.09f : 0.08f), dark ? 0xD8 : 0xDC);
                refraction = 1.0f;
                break;
            }
            case LENS:
                top = dark ? withAlpha(lighten(accent, 0.25f), 0x56) : withAlpha(lighten(tintBase, 0.52f), 0xBC);
                bottom = dark ? withAlpha(accent, 0x34) : withAlpha(tintBase, 0x92);
                refraction = 1.18f;
                break;
            case CLEAR:
                top = dark ? withAlpha(lighten(cardBase, 0.06f), 0xB8) : 0xC2FFFFFF;
                bottom = dark ? withAlpha(cardBase, 0xA2) : withAlpha(lighten(surfaceBase, 0.62f), 0xA8);
                refraction = 1.08f;
                break;
            case FROSTED:
            default:
                if (customTint != 0) {
                    top = withAlpha(lighten(customTint, 0.12f), dark ? 0xAC : 0xB8);
                    bottom = withAlpha(customTint, dark ? 0x94 : 0x9E);
                } else {
                    top = dark ? withAlpha(lighten(cardBase, 0.05f), 0x9E) : 0xAEFFFFFF;
                    bottom = dark ? withAlpha(cardBase, 0x8A) : withAlpha(lighten(cardBase, 0.55f), 0x96);
                }
                refraction = 0.92f;
                break;
        }
        return new SurfaceDrawable(Ui.dp(c, radiusDp), Ui.dp(c, material == Material.LENS ? 4.5f : 5.5f),
                top, bottom, accent, dark, refraction);
    }

    /** 带按压涟漪与液态表面结合的通用背景。 */
    static Drawable interactiveSurface(Context c, Material material, float radiusDp, boolean dark, int customTint) {
        SurfaceDrawable bg = surface(c, material, radiusDp, dark, customTint);
        int accent = Palette.preset(c).primary(dark);
        int pressColor = withAlpha(dark ? lighten(accent, 0.25f) : accent, dark ? 0x38 : 0x22);
        return new RippleDrawable(ColorStateList.valueOf(pressColor), bg, Ui.rect(Color.WHITE, Ui.dp(c, radiusDp)));
    }

    /** 液态玻璃圆角表面 Drawable：在 API 33+ 自动使用 AGSL RuntimeShader，低版本无缝降级到多层 Canvas。 */
    static final class SurfaceDrawable extends Drawable {
        private final float radiusPx;
        private final float rimWidthPx;
        private final int tintTop, tintBottom, accent;
        private final boolean dark;
        private final float refraction;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF borderRect = new RectF();
        private final Path clip = new Path();

        private Object runtimeShader;
        private int lastW = -1, lastH = -1;
        private float hotX, hotY, hotStrength;
        private int drawableAlpha = 255;

        SurfaceDrawable(float radiusPx, float rimWidthPx, int tintTop, int tintBottom,
                        int accent, boolean dark, float refraction) {
            this.radiusPx = radiusPx;
            this.rimWidthPx = rimWidthPx;
            this.tintTop = tintTop;
            this.tintBottom = tintBottom;
            this.accent = accent;
            this.dark = dark;
            this.refraction = refraction;
            borderPaint.setStyle(Paint.Style.STROKE);
        }

        void setHotspotGlow(float x, float y, float strength) {
            float clamped = Math.max(0f, Math.min(1f, strength));
            if (Math.abs(clamped - hotStrength) < 0.008f && Math.abs(x - hotX) < 1f && Math.abs(y - hotY) < 1f) return;
            hotX = x;
            hotY = y;
            hotStrength = clamped;
            if (runtimeShader != null && lastW > 0 && lastH > 0) {
                LiquidGlassShader.surfaceShader(runtimeShader, lastW, lastH, radiusPx, rimWidthPx,
                        tintTop, tintBottom, accent, hotX, hotY, hotStrength, dark, refraction);
            }
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rect.set(bounds);
            int w = bounds.width(), h = bounds.height();
            if (w <= 0 || h <= 0) return;
            lastW = w;
            lastH = h;
            if (hotStrength <= 0f) {
                hotX = w * 0.35f;
                hotY = h * 0.25f;
            }
            Shader agsl = LiquidGlassShader.surfaceShader(runtimeShader, w, h, radiusPx, rimWidthPx,
                    tintTop, tintBottom, accent, hotX, hotY, hotStrength, dark, refraction);
            if (agsl != null) {
                runtimeShader = agsl;
                fillPaint.setShader(agsl);
            } else {
                runtimeShader = null;
                buildFallbackShaders(w, h);
            }
        }

        private void buildFallbackShaders(int w, int h) {
            fillPaint.setShader(new LinearGradient(0f, 0f, 0f, h, tintTop, tintBottom, Shader.TileMode.CLAMP));
            int topSpec = dark ? 0x42FFFFFF : 0xC6FFFFFF;
            highlightPaint.setShader(new LinearGradient(0f, 0f, 0f, h * 0.52f,
                    new int[]{topSpec, topSpec & 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            int borderTop = dark ? withAlpha(lighten(accent, 0.55f), 0x7A) : 0xEEFFFFFF;
            int borderBot = dark ? withAlpha(accent, 0x34) : withAlpha(accent, 0x46);
            borderPaint.setShader(new LinearGradient(0f, 0f, 0f, h, borderTop, borderBot, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas canvas) {
            if (rect.width() <= 0f || rect.height() <= 0f) return;
            float r = Math.min(radiusPx, Math.min(rect.width(), rect.height()) * 0.5f);
            if (runtimeShader != null) {
                fillPaint.setAlpha(drawableAlpha);
                int save = canvas.save();
                canvas.translate(rect.left, rect.top);
                canvas.drawRect(0f, 0f, rect.width(), rect.height(), fillPaint);
                canvas.restoreToCount(save);
                return;
            }
            // API 24–32 晶透 Canvas 降级路径
            int save = canvas.save();
            clip.reset();
            clip.addRoundRect(rect, r, r, Path.Direction.CW);
            canvas.clipPath(clip);
            fillPaint.setAlpha(drawableAlpha);
            canvas.drawRoundRect(rect, r, r, fillPaint);
            highlightPaint.setAlpha(drawableAlpha);
            canvas.drawRoundRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.52f, r, r, highlightPaint);
            if (hotStrength > 0.01f) {
                float rad = Math.max(24f, Math.min(rect.width(), rect.height()) * 0.9f);
                int c = withAlpha(dark ? accent : Color.WHITE, Math.round(hotStrength * (dark ? 78 : 115)));
                hotPaint.setShader(new RadialGradient(rect.left + hotX, rect.top + hotY, rad,
                        c, c & 0x00FFFFFF, Shader.TileMode.CLAMP));
                canvas.drawRect(rect, hotPaint);
            }
            canvas.restoreToCount(save);

            float sw = Math.max(1.2f, Math.min(2.2f, rimWidthPx * 0.09f));
            borderPaint.setStrokeWidth(sw);
            borderPaint.setAlpha(drawableAlpha);
            float half = sw * 0.5f;
            borderRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half);
            canvas.drawRoundRect(borderRect, Math.max(0f, r - half), Math.max(0f, r - half), borderPaint);
        }

        @Override
        public void getOutline(android.graphics.Outline outline) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float r = Math.min(radiusPx, Math.min(b.width(), b.height()) * 0.5f);
            outline.setRoundRect(b, r);
            // 降低硬件投影 alpha，避免半透明玻璃卡片下方透出脏灰阴影
            outline.setAlpha(dark ? 0.28f : 0.14f);
        }

        @Override public void setAlpha(int alpha) { drawableAlpha = alpha; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { fillPaint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ==================== 液态玻璃原生控件工厂 ====================

    /** 液态玻璃滑块：晶透轨道 + 流动光带进度 + 透明折射宽透镜拇指。 */
    static void styleSlider(SeekBar slider, int fill, int track, boolean dark) {
        Context c = slider.getContext();
        int railHeight = Ui.dp(c, 8);
        int surfaceBase = Palette.preset(c).surface(dark);
        Drawable bg = new SurfaceDrawable(railHeight * 0.5f, Ui.dp(c, 2.5f),
                withAlpha(surfaceBase, dark ? 0x80 : 0x98),
                withAlpha(surfaceBase, dark ? 0x60 : 0x7A),
                fill, dark, 0.7f);
        Drawable progress = new SurfaceDrawable(railHeight * 0.5f, Ui.dp(c, 2.5f),
                withAlpha(lighten(fill, 0.22f), 0xF0),
                withAlpha(fill, 0xE2),
                fill, dark, 0.95f);
        LayerDrawable rail = new LayerDrawable(new Drawable[]{
                bg, new ClipDrawable(progress, Gravity.START, ClipDrawable.HORIZONTAL)});
        rail.setId(0, android.R.id.background);
        rail.setId(1, android.R.id.progress);
        for (int i = 0; i < rail.getNumberOfLayers(); i++) {
            rail.setLayerHeight(i, railHeight);
            rail.setLayerGravity(i, Gravity.FILL_HORIZONTAL | Gravity.CENTER_VERTICAL);
        }
        slider.setProgressDrawable(rail);
        slider.setThumb(new LensThumbDrawable(c, fill, dark));
        slider.setSplitTrack(false);
    }

    /** 滑块液态透镜拇指：宽透明胶囊，带上下高光弧与边缘折射环。 */
    private static final class LensThumbDrawable extends Drawable {
        private final int width, height;
        private final SurfaceDrawable lens;
        private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        LensThumbDrawable(Context c, int accent, boolean dark) {
            width = Ui.dp(c, 26);
            height = Ui.dp(c, 18);
            lens = new SurfaceDrawable(height * 0.5f, Ui.dp(c, 3.5f),
                    dark ? withAlpha(lighten(accent, 0.35f), 0xD8) : 0xF2FFFFFF,
                    dark ? withAlpha(accent, 0xA6) : withAlpha(lighten(accent, 0.72f), 0xD2),
                    accent, dark, 1.15f);
            corePaint.setColor(withAlpha(accent, dark ? 0x58 : 0x3E));
        }

        @Override public int getIntrinsicWidth() { return width; }
        @Override public int getIntrinsicHeight() { return height; }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            lens.setBounds(bounds);
        }

        @Override
        public void draw(Canvas canvas) {
            lens.draw(canvas);
            Rect b = getBounds();
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, Math.min(b.width(), b.height()) * 0.17f, corePaint);
        }

        @Override public void setAlpha(int alpha) { lens.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { lens.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** 液态玻璃开关：清透玻璃轨道 + 饱满高光液滴滑块。 */
    static Switch toggle(Context c, boolean checked, CompoundButton.OnCheckedChangeListener cb) {
        boolean dark = Palette.dark(c);
        int accent = Palette.primary(c);
        Switch s = new Switch(c);
        StateListDrawable track = new StateListDrawable();
        Drawable on = new SizedDrawable(surface(c, Material.TINTED, 16, dark, accent), Ui.dp(c, 54), Ui.dp(c, 32));
        Drawable off = new SizedDrawable(surface(c, Material.FROSTED, 16, dark, 0), Ui.dp(c, 54), Ui.dp(c, 32));
        track.addState(new int[]{android.R.attr.state_checked}, on);
        track.addState(new int[0], off);
        s.setTrackDrawable(track);

        Drawable knob = new SizedDrawable(new SurfaceDrawable(Ui.dp(c, 13), Ui.dp(c, 3.5f),
                0xFAFFFFFF, dark ? withAlpha(lighten(accent, 0.65f), 0xE2) : 0xECF4F8FF, accent, false, 1.05f),
                Ui.dp(c, 26), Ui.dp(c, 26));
        s.setThumbDrawable(new android.graphics.drawable.InsetDrawable(knob, Ui.dp(c, 3)));
        s.setShowText(false);
        s.setSplitTrack(false);
        s.setSwitchMinWidth(Ui.dp(c, 54));
        s.setChecked(checked);
        s.setOnCheckedChangeListener(cb);
        return s;
    }

    private static final class SizedDrawable extends Drawable {
        private final Drawable delegate;
        private final int w, h;

        SizedDrawable(Drawable delegate, int w, int h) {
            this.delegate = delegate;
            this.w = w;
            this.h = h;
        }

        @Override public int getIntrinsicWidth() { return w; }
        @Override public int getIntrinsicHeight() { return h; }
        @Override protected void onBoundsChange(Rect bounds) { delegate.setBounds(bounds); }
        @Override public void draw(Canvas canvas) { delegate.draw(canvas); }
        @Override public void setAlpha(int alpha) { delegate.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { delegate.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ==================== 辅助色算子 ====================

    static int withAlpha(int color, int alpha255) {
        int a = Math.max(0, Math.min(255, alpha255));
        return (a << 24) | (color & 0x00FFFFFF);
    }

    static int lighten(int color, float amount) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        return Color.argb(Color.alpha(color),
                Math.min(255, Math.round(r + (255 - r) * amount)),
                Math.min(255, Math.round(g + (255 - g) * amount)),
                Math.min(255, Math.round(b + (255 - b) * amount)));
    }

    static int darken(int color, float amount) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        return Color.argb(Color.alpha(color),
                Math.max(0, Math.round(r * (1f - amount))),
                Math.max(0, Math.round(g * (1f - amount))),
                Math.max(0, Math.round(b * (1f - amount))));
    }
}
