package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/**
 * 底部/顶部条的面板容器：一段「不透明实色 + 发丝描边 + 可选圆角」的条。
 *
 * <h3>1.13.7：这里原来是一块毛玻璃</h3>
 * 1.11.0 ~ 1.13.6 这个类做的是 iOS 风格的背景模糊：把下层 View 画进一张
 * 缩小 1/8 的小位图 → 自己做 3 轮 box blur → 放大贴回来，再叠一层半透明
 * 渐变、顶部高光、底部内阴影和 0.75dp 描边。
 *
 * <p>2026-10-31 按用户要求整体去掉毛玻璃效果。做法是**保留本类与它的公开
 * API**（XML 里的 {@code <com.rita.pdftool.GlassPanel>} 标签、宿主的
 * {@code instanceof GlassPanel} 判断、入场动画、inset 处理全都不用改），
 * 只把「画什么」换成一块实色：模糊采样、渐变、高光、阴影全部删掉，
 * 剩下的只有不透明填充 + 一圈发丝描边。
 *
 * <h3>为什么继承 LinearLayout 而不是 View</h3>
 * 现有界面（activity_main.xml 的 nav_bar、activity_pdf.xml 的 top_bar /
 * bottom_bar）本身就是 LinearLayout 加 orientation + 子视图线性排布。
 * 继承 LinearLayout，才能「把 XML 里的标签一换就完成替换」，布局行为零差异。
 *
 * <h3>为什么还是不能在 XML 里写 android:background</h3>
 * 背景全部由 {@link #onDraw} 画（这样才能和圆角裁剪、描边走到同一条路径上）。
 * 再多垫一层 {@code android:background} 会出现「实色压实色」，圆角处露出
 * 直角色块 —— 两个 layout 里的注释都还保留着这条警告。
 */
public class GlassPanel extends LinearLayout {

    /** 实色填充；未显式 setTint 时跟随 Palette 的卡片色 */
    private int fillColor;
    private boolean tintSet;

    /** 圆角半径（像素）。<0 表示不裁圆角 */
    private int cornerPx = -1;

    /** null = 跟随 Palette（跟随系统/跟随设置）；非 null = 宿主强制指定 */
    private Boolean nightOverride;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF rectF = new RectF();
    private LiquidGlass.SurfaceDrawable liquidSurface;
    private boolean liquidLastNight;
    private int liquidLastCorner = Integer.MIN_VALUE;

    // ================== 构造 ==================

    public GlassPanel(Context c) {
        // 统一走三参，保证「代码 new」和「XML inflate」走的是同一套初始化
        this(c, null, 0);
    }

    public GlassPanel(Context c, AttributeSet a) {
        this(c, a, 0);
    }

    public GlassPanel(Context c, AttributeSet a, int defStyleAttr) {
        super(c, a, defStyleAttr);
        init();
    }

    private void init() {
        // 关键：ViewGroup 默认是 WILL_NOT_DRAW，不打开的话 onDraw 根本不会被调用
        setWillNotDraw(false);
        // ⚠️ 绝不能 setBackgroundColor/setBackgroundResource：背景全部由 onDraw 画
        fillColor = safeFill();
        applyOutline();
    }

    /** 取主题填充色；资源/主题异常时退回白色，构造期绝不抛 */
    private int safeFill() {
        try {
            return Palette.cardBg(getContext());
        } catch (Throwable t) {
            return 0xFFFFFFFF;
        }
    }

    // ================== 公开 API ==================

            /** 覆盖默认填充色（= 手动指定实色） */
    public void setTint(int color) {
        fillColor = color;
        tintSet = true;
        invalidate();
    }

    /**
     * 强制指定明/暗（null = 跟随 Palette）。只影响描边与高光的取色，
     * 填充色由 {@link #setTint} 决定。
     */
    public void setNight(Boolean night) {
        if (nightOverride == null ? night == null : nightOverride.equals(night)) return;
        nightOverride = night;
        invalidate();
    }

    /** 圆角半径（dp）。传 &lt;0 表示不裁圆角（贴边的条） */
    public void setCornerRadiusDp(float dp) {
        cornerPx = dp < 0 ? -1 : Math.max(0, Glass.dp(getContext(), dp));
        applyOutline();
        invalidate();
    }

                /**
     * 立即重绘一次。
     *
     * <p>宿主的主路径没变：面板出现、主题切换、页面切换完成后调一次即可。
     * 现在没有缓存内容，这个调用只是把「主题可能变了」的重取色和重绘合一。
     */
    public void refresh() {
        if (!tintSet) fillColor = safeFill();
        liquidSurface = null;
        invalidate();
    }

    // ================== 轮廓（圆角要连子视图一起裁）==================

    /**
     * 圆角裁剪的两道保险：
     * <ol>
     *   <li>{@code canvas.clipPath}（onDraw 里）—— 裁的是面板本身；</li>
     *   <li>{@code ViewOutlineProvider + setClipToOutline} —— 作用于整棵子树，
     *       主要是为了<b>子视图</b>。面板里放 TextView 按钮时，按下反馈是矩形底色，
     *       只有 clipPath 的话它的四个角会从圆角处戳出来。</li>
     * </ol>
     *
     * <p>{@code invalidateOutline()} 必须调：Outline 是缓存对象，
     * 尺寸或半径变了不重建，裁剪还是按老形状来。
     */
    private void applyOutline() {
        if (cornerPx > 0) {
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth(), h = view.getHeight();
                    if (w <= 0 || h <= 0) return;
                    outline.setRoundRect(0, 0, w, h, cornerPx);
                }
            });
            setClipToOutline(true);
        } else {
            setOutlineProvider(null);
            setClipToOutline(false);
        }
        invalidateOutline();
    }

    // ================== 尺寸 / 生命周期 ==================

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        // 轮廓是缓存对象，尺寸变了要重建，否则圆角裁剪会按老矩形来
        invalidateOutline();
    }

    // ================== 绘制 ==================

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (Palette.isLiquid(getContext())) {
            boolean dark = isNight();
            int rPx = Math.max(0, cornerPx);
            if (liquidSurface == null || liquidLastNight != dark || liquidLastCorner != rPx) {
                liquidLastNight = dark;
                liquidLastCorner = rPx;
                UiPreset preset = Palette.preset(getContext());
                int card = preset.card(dark);
                int surf = preset.surface(dark);
                int top = LiquidGlass.withAlpha(dark ? LiquidGlass.lighten(card, 0.06f) : LiquidGlass.lighten(card, 0.5f), dark ? 0xE2 : 0xE6);
                int bot = LiquidGlass.withAlpha(dark ? card : surf, dark ? 0xD2 : 0xD8);
                liquidSurface = new LiquidGlass.SurfaceDrawable(rPx, Glass.dp(getContext(), 5.5f),
                        top, bot, preset.primary(dark), dark, 1.05f);
            }
            liquidSurface.setBounds(0, 0, w, h);
            liquidSurface.draw(canvas);
            return;
        }

        int save = canvas.save();

        // ---- 1. 圆角裁剪（本 View 自己的绘制）----
        // 注意：clipPath 不影响子视图，子视图靠 setClipToOutline 裁
        if (cornerPx > 0) {
            clipPath.reset();
            rectF.set(0, 0, w, h);
            clipPath.addRoundRect(rectF, cornerPx, cornerPx, Path.Direction.CW);
            canvas.clipPath(clipPath);
        }

        // ---- 2. 实色填充 ----
        // ⚠️ 强制 alpha = 255：宿主传进来的可能是带 alpha 的颜色（例如阅读页
        // 原来的 0xE01B1712），这里统一按不透明画，避免「去掉了毛玻璃却还留着
        // 一层半透明」的半成品观感。
        fillPaint.setShader(null);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(fillColor | 0xFF000000);
        canvas.drawRect(0, 0, w, h, fillPaint);

        // ---- 3. 一圈发丝描边（条与内容之间的分界）----
        // 不透明条不再靠「透出下层」跟内容分开，这条 0.75dp 的线就是唯一的分界：
        // 浅色主题 20% 黑、深色主题 25% 白。
        borderPaint.setShader(null);
        borderPaint.setColor(isNight() ? Glass.BORDER_DARK : Glass.BORDER_LIGHT);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(1f, Glass.dp(getContext(), Glass.BORDER_DP)));
        // 描边要往里缩半个线宽，否则会被 View 边界裁掉一半
        float inset = borderPaint.getStrokeWidth() / 2f;
        canvas.drawRect(inset, inset, w - inset, h - inset, borderPaint);

        canvas.restoreToCount(save);
    }

    /** 当前是否深色（与 Palette 同口径，但允许宿主用 setNight 强制指定） */
    private boolean isNight() {
        if (nightOverride != null) return nightOverride;
        return Palette.dark(getContext());
    }
}
