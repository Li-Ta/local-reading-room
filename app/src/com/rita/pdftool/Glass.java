package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;

/**
 * 界面材质参数中心 + 纯数学内核。
 *
 * <h3>⚠️ 1.13.7 起毛玻璃已停用</h3>
 * 2026-10-31 按用户要求把「毛玻璃效果」整体去掉：{@link GlassPanel} 不再采样、
 * 不再模糊，只画不透明实色 + 发丝描边，App 里也没有任何地方再调
 * {@link #boxBlur}。本文件里模糊相关的常量（{@link #BLUR_RADIUS_DP}、
 * {@link #DOWNSAMPLE}、{@link #BLUR_PASSES}、{@link #REFRESH_MS}）与内核
 * 函数 {@link #boxBlur}/{@link #blurLine} **暂时保留**：
 * <ul>
 *   <li>{@code tools/glass_test/} 直接编译本文件来测 boxBlur，删了那套测试就编不过；</li>
 *   <li>以后若要把毛玻璃做回来，算法和已验证的参数都还在，不用从零重写。</li>
 * </ul>
 * 其余部分仍在用：{@link #dp}、{@link #withAlpha}、插值器（{@link #appear}、
 * {@link #press} 等）、{@link #NAV_BAR_DP}/{@link #navInsetPx}、描边常量。
 *
 * <h3>为什么当初不用 RenderEffect / Window blur</h3>
 * <ul>
 *   <li>{@code View.setRenderEffect(RenderEffect.createBlurEffect(...))} 要 <b>API 31</b>，
 *       本项目 minSdk 是 <b>24</b>，用不了；</li>
 *   <li>就算能用，RenderEffect 模糊的是 <b>View 自己画的内容</b>，
 *       而不是它<b>背后</b>的东西 —— 毛玻璃要的恰恰是「透出下层并模糊」，
 *       这是两件完全不同的事；</li>
 *   <li>{@code Window.setBackgroundBlurRadius()} 同样是 API 31+，而且依赖系统实现：
 *       多数非 Pixel 机型、以及打开了「减少动画/省电」的设备上会被直接忽略，
 *       实测在不少国产 ROM 上静默无效 —— 不能作为唯一实现路径。</li>
 * </ul>
 * 所以走「自己把下层画到一张小位图 → 自己模糊 → 自己贴回来」这条老路：
 * 兼容 API 24，行为在任何机型上都一致。
 *
 * <h3>为什么先降采样再模糊</h3>
 * 模糊的计算量是 O(像素数 × 轮数)。一块 1080×400 的面板是 43 万像素，
 * 直接做 3 轮双向 box blur 要几千万次加法，主线程一帧就掉了。
 * 而<b>模糊本身就是低通滤波</b>：先把图缩小 {@link #DOWNSAMPLE} 倍，
 * 高频细节本来就没了，模糊结果在视觉上与全分辨率几乎无法区分，
 * 但像素数只剩 1/64。模糊完再放大回去（{@link Paint} 的双线性过滤顺带再做一次平滑），
 * 观感反而更接近 iOS 那种「奶油感」。
 *
 * <h3>为什么用 box blur 而不是高斯</h3>
 * 一次 box blur 是 O(n)（滑动窗口），三次 box blur 在数学上已非常接近高斯
 * （中心极限定理），而「真高斯」要么预计算核（半径 24dp 时核就有上百个系数，
 * 每像素上百次乘加），要么用 FFT —— 在这个尺寸上完全不值得。
 *
 * <p>本类<b>不含任何绘图状态</b>：只放参数、颜色选择、插值器和纯数学，
 * 这样 {@link #boxBlur} 可以在普通 JVM 上被单元测试直接调用
 * （见 {@code tools/glass_test/}）。
 */
public final class Glass {

    private Glass() { }

    // ================== 可调参数（改这里即可整体调观感）==================

    /** 等效模糊半径（屏幕 dp）。28dp ≈ iOS 大号毛玻璃的强度 */
    public static final float BLUR_RADIUS_DP = 28f;
    /** 降采样倍数（越小越清晰越贵）。8 = 像素数降到 1/64，主线程也扛得住 */
    public static final int   DOWNSAMPLE     = 8;
    /** box blur 迭代次数，3 次近似高斯 */
    public static final int   BLUR_PASSES    = 3;

    // ---------- 玻璃填充：上亮下暗的极浅渐变 ----------
    //
    // ⚠️ 1.11.1 的一次返工就栽在这组颜色上：原来浅色是一块 65% 的纯白
    // （0xA6FFFFFF）。压在彩色漫画页上还行，压在纯白页面上就是「白上加白」，
    // 肉眼等于什么都没画 —— 而本项目的主要使用场景恰好是白底 PDF。
    // 现在改成「顶部冷白 + 底部淡灰白」的渐变：白底上能看出由上到下的明度差，
    // 彩色/深色底上又保留玻璃该有的乳白通透感。
    /** 浅色·上部（78% 冷白） */
    public static final int TINT_LIGHT_TOP    = 0xC8F5F6FA;
    /** 浅色·下部（74% 淡灰白）—— 白底上正是这一层把面板和纸张分开 */
    public static final int TINT_LIGHT_BOTTOM = 0xBDE3E7EF;
    /** 深色·上部（72% 暖黑） */
    public static final int TINT_DARK_TOP     = 0xB81A1712;
    /** 深色·下部（64% 更深一点的暖黑） */
    public static final int TINT_DARK_BOTTOM  = 0xA30D0B08;

    /** 兼容旧接口：单色 tint 取上部色 */
    public static final int   TINT_LIGHT      = TINT_LIGHT_TOP;
    public static final int   TINT_DARK       = TINT_DARK_TOP;

    // ---------- 阅读页专用：恒定墨色玻璃（1.13.6）----------
    //
    // ⚠️ 这个常量跟上面的 TINT_LIGHT/TINT_DARK 是**两套用途**，别合并：
    // 上面那套服务主界面（底栏、导航栏），要跟着 App 日夜主题走 ——
    // 白天浅玻璃、夜里深玻璃，那是「App 的界面」。
    //
    // 阅读页不是界面，是「看纸的地方」：背景恒为黑、栏内文字图标恒为白
    // （见 activity_pdf.xml 的 @color/white 与 applyEdgeToEdge 里固定的浅色状态栏图标）。
    // 1.13.5 及以前这里跟随主题 → 浅色主题下栏是 78% 的近白玻璃，
    // 压在纯白 PDF 页上就是「白底白字」，工具栏等于消失（实测像素 ≈ (250,250,251)）。
    //
    // 现在阅读页两套主题都走这块墨色：白页上够沉、黑页上仍是磨砂黑，
    // 也彻底消掉了「玻璃跟着主题变、栏内文字不变」这一整类错位。
    // 比 TINT_DARK 略不透明一档（0xE0 vs 0xB8），是为了给白页上的白字留够对比度；
    // 下端渐变仍由 GlassPanel 按「同色 88% alpha」自下而上化开，不必再给第二个常量。
    /**
     * 阅读页工具栏的实色（1.13.7）。
     *
     * <p>1.13.6 这里是 {@code 0xE01B1712}（88% 暖墨）—— 那 12% 的半透明
     * 就是「毛玻璃」的最后一点残留：没有模糊层时，它只会让底下的 PDF 纸面
     * 从条里透出来，白页上又变成栏和纸糊成一片。
     *
     * <p>去掉毛玻璃时把这个色**去掉 alpha**变成实色 {@code 0xFF1B1712}，
     * RGB 一位没动 —— 所以白页上的观感与 1.13.6 的墨玻璃几乎一致，
     * 只是不再透出下层的任何东西。
     */
    public static final int   READER_BAR_SOLID   = 0xFF1B1712;

    /**
     * @deprecated 1.13.7 起阅读页改用 {@link #READER_BAR_SOLID}（去毛玻璃）。
     *             留着是为了让 {@code tools/glass_test} 的常量护栏能继续编译。
     */
    @Deprecated
    public static final int   TINT_READER        = 0xE01B1712;

    // ---------- 边界与光感 ----------
    // 白底上「能不能看见玻璃」几乎全靠这三样：发丝描边、顶部高光、底部阴影。
    /** 发丝描边（浅色 20% 黑）：白纸上唯一能把面板边界划出来的东西 */
    public static final int   BORDER_LIGHT    = 0x33000000;
    /** 发丝描边（深色 25% 白） */
    public static final int   BORDER_DARK     = 0x40FFFFFF;
    /** 顶部内高光：玻璃的「厚度」 */
    public static final int   HILIGHT_LIGHT   = 0x8CFFFFFF;
    public static final int   HILIGHT_DARK    = 0x26FFFFFF;
    /** 底部内阴影 */
    public static final int   INNER_SHADOW_LIGHT = 0x16000000;
    public static final int   INNER_SHADOW_DARK  = 0x33000000;

    /** 面板投影高度（dp）。iOS 的材质是「浮」在内容上的，全靠这层影子托住 */
    public static final float SHADOW_DP       = 8f;
    /** 描边宽度（dp）。真正的发丝线，宽了会像边框而不是玻璃边缘 */
    public static final float BORDER_DP       = 0.75f;

    public static final int   DUR_APPEAR_MS  = 260;
    public static final int   DUR_SWITCH_MS  = 180;
    /** 按下：iOS 的按压是「几乎瞬时压下去」，90ms 足够，再慢就觉得手指被黏住 */
    public static final int   DUR_PRESS_MS   = 90;
    /** 松手：弹簧回弹，比按下慢得多——那点余韵才是拟物感的来源 */
    public static final int   DUR_RELEASE_MS = 260;

    /**
     * 按下时的缩放比例。
     *
     * <p>0.96 那套（1.11.0）在白底工具条上几乎看不出来：一个 40dp 的图标缩 4%
     * 只挪 0.8dp，肉眼分辨不出「按到了」。0.93 是这个尺寸下既明确又不突兀的比例。
     */
    public static final float PRESS_SCALE    = 0.93f;

    /** 自动重采样节流（毫秒）。低于这个间隔的重绘请求直接丢弃 */
    public static final int   REFRESH_MS     = 100;

    /** App navigation only; the root layout already reserves Android's system bars. */
    public static final float NAV_BAR_DP = 52f;
    public static final float NAV_MARGIN_DP = 6f;

    /** Use the same rounding as the two actual layout dimensions. */
    public static int navInsetPx(Context c) {
        return dp(c, NAV_BAR_DP) + dp(c, NAV_MARGIN_DP);
    }

    // ================== 颜色 ==================

    /**
     * 当前主题下的玻璃填充色。
     *
     * <p>直接问 {@link Palette#dark}，不在这里再判一遍日夜 ——
     * App 有「跟随系统夜间」和「手动深色」两个开关，判定口径只能有一份，
     * 复制一份判定逻辑迟早会两边不一致（状态栏变黑了内容区还是白的，就是这种错）。
     */
    public static int tint(Context c) {
        return Palette.cardBg(c);
    }
    /**
     * 把颜色的 alpha 乘一个系数（{@code alpha} 取 0..1）。
     *
     * <p>⚠️ 这是全工程唯一一处 alpha 换算，只此一份。
     * 1.11.0 里 {@code clampAlpha} 的参数是 0..1 的系数，调用处却把
     * 「已经乘过 255 的 alpha 值」传了进去 —— 于是只要 alpha ≥ 0.5 就被夹到 255，
     * 玻璃在真机上直接变成不透明（也被这段逻辑拖成过「全透明」），
     * 白底上自然什么都看不见。签名里写清单位，就是为了不再犯第二次。
     *
     * @param color 源颜色
     * @param alpha 0..1 的系数（不是 0..255！）
     */
    public static int withAlpha(int color, float alpha) {
        if (alpha <= 0f) return color & 0x00FFFFFF;
        if (alpha >= 1f) return color;
        int a = (int) (Color.alpha(color) * alpha + 0.5f);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /** dp → px（本类是全静态的，不能用 BaseActivity 那个 protected 实例方法） */
    public static int dp(Context c, float v) {
        if (c == null) return (int) (v + 0.5f);
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    // ================== 插值器 ==================

    /**
     * 出现/展开：iOS 那种「快起、慢收、末尾微顿」的弹簧感。
     * cubic-bezier(0.32, 0.72, 0, 1)
     *
     * <p>必须兜底：{@code PathInterpolator} 构造时会校验控制点，
     * 万一以后有人把参数改成非法值（NaN、0.72 > 1 之类），
     * 抛异常会直接崩在动画启动的第一帧上 —— 宁可退回普通的减速曲线。
     */
    public static Interpolator appear() {
        try {
            return new PathInterpolator(0.32f, 0.72f, 0f, 1f);
        } catch (Throwable t) {
            return new DecelerateInterpolator();
        }
    }

        /** 按压/选中态：cubic-bezier(0.25, 0.1, 0.25, 1) */
    public static Interpolator press() {
        try {
            return new PathInterpolator(0.25f, 0.1f, 0.25f, 1f);
        } catch (Throwable t) {
            return new LinearInterpolator();
        }
    }

    /**
     * 松手回弹：cubic-bezier(0.34, 1.56, 0.64, 1)。
     *
     * <p>控制点 y 超过 1（1.56）就是「过冲」——插值会先冲过目标值再回落，
     * 这正是 iOS 弹簧的手感来源。只给松手用：按下时过冲会显得黏。
     */
    public static Interpolator spring() {
        try {
            return new PathInterpolator(0.34f, 1.56f, 0.64f, 1f);
        } catch (Throwable t) {
            return new DecelerateInterpolator();
        }
    }

    // ================== 位图 <-> 像素数组 ==================

    /**
     * Bitmap → ARGB int[]（副本）。
     * 拿不到位图时返回长度 0 的数组，调用方只需判 length，不用到处判 null。
     */
    public static int[] snapshotToArgb(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return new int[0];
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 0 || h <= 0) return new int[0];
        int[] px = new int[w * h];
        try {
            bmp.getPixels(px, 0, w, 0, 0, w, h);
        } catch (Throwable t) {
            return new int[0];
        }
        return px;
    }

        // ================== box blur ==================

    /**
     * 就地 box blur（纯 Java，零 Android 依赖，可被 PC 端单元测试直接调用）。
     *
     * <p>一轮 = 横向一次 + 纵向一次；共 {@code passes} 轮，3 轮已非常接近高斯。
     * 边缘用 clamp（取最近的有效像素），避免边缘被算暗。
     * 每个方向都用滑动窗口累加，复杂度 O(w·h)，<b>不是</b>每像素重扫窗口。
     *
     * <h3>为什么要先预乘 alpha</h3>
     * 直接把 R/G/B 和 A 四个通道各自独立模糊，会出现「alpha 已经是 0 了，
     * 但 rgb 还是白的」的脏像素（源像素是全透明白 0x00FFFFFF 时最明显），
     * 放大回去一叠加就是一圈白雾/白边。
     * 正确做法是<b>预乘</b>：先把 rgb 乘上自己的 alpha，模糊完再除回去。
     * 这样 alpha 为 0 的像素 rgb 必然也是 0，边缘只会「淡出」不会「发白」，
     * 半透明区域的颜色也不会被周围的不透明色带偏。
     *
     * @param px     ARGB_8888 像素数组，就地修改
     * @param w      宽
     * @param h      高
     * @param radius 模糊半径（像素，&lt;=0 直接返回）
     * @param passes 迭代轮数（&lt;=0 直接返回）
     */
    public static void boxBlur(int[] px, int w, int h, int radius, int passes) {
        if (px == null || w <= 0 || h <= 0) return;
        if (radius <= 0 || passes <= 0) return;
        if (px.length < w * h) return;

        final int n = w * h;

        // ---- 1. 预乘 alpha（a == 255 时 rgb 已经是「预乘后」的形态，跳过）----
        for (int i = 0; i < n; i++) {
            int c = px[i];
            int a = (c >>> 24) & 0xFF;
            if (a == 255) continue;
            if (a == 0) { px[i] = 0; continue; }
            int r = (((c >> 16) & 0xFF) * a + 127) / 255;
            int g = (((c >> 8) & 0xFF) * a + 127) / 255;
            int b = ((c & 0xFF) * a + 127) / 255;
            px[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }

        // 半径超过边长时，clamp 取样会让多出来的部分全是同一个边缘像素，
        // 只是白算 —— 顺手夹一下
        int r = Math.min(radius, Math.max(w, h));

        int[] tmp = new int[n];
        for (int p = 0; p < passes; p++) {
            blurLine(px, tmp, w, h, r, true);    // 横向：px -> tmp
            blurLine(tmp, px, w, h, r, false);   // 纵向：tmp -> px
        }

        // ---- 2. 反预乘，恢复成标准 ARGB ----
        for (int i = 0; i < n; i++) {
            int c = px[i];
            int a = (c >>> 24) & 0xFF;
            if (a == 255) continue;
            if (a == 0) { px[i] = 0; continue; }
            int pr = (c >> 16) & 0xFF;
            int pg = (c >> 8) & 0xFF;
            int pb = c & 0xFF;
            // 预乘后的分量必然 <= alpha，除回来不会超过 255；仍做一次夹取防浮点意外
            int r2 = Math.min(255, (pr * 255 + a / 2) / a);
            int g2 = Math.min(255, (pg * 255 + a / 2) / a);
            int b2 = Math.min(255, (pb * 255 + a / 2) / a);
            px[i] = (a << 24) | (r2 << 16) | (g2 << 8) | b2;
        }
    }

    /**
     * 单向模糊一趟：src → dst，沿一条线做滑动窗口均值。
     *
     * <p>窗口宽度固定 {@code 2r+1}，起点在 {@code -r}（越界 clamp 到边缘像素），
     * 每次右移一格就「减去离开窗口的那个、加上新进窗口的那个」，
     * 所以整趟只有常数次加法/像素。
     * 累加器用 int：窗口最大宽度 2·max(w,h)+1 个 255，最坏也就几十万，不会溢出。
     *
     * @param horizontal true = 沿行（x 方向），false = 沿列（y 方向）
     */
    private static void blurLine(int[] src, int[] dst, int w, int h, int r, boolean horizontal) {
        final int div = 2 * r + 1;
        final int half = div / 2;                 // 用于四舍五入
        final int len = horizontal ? w : h;       // 线上的像素个数
        final int lines = horizontal ? h : w;     // 线的条数
        final int step = horizontal ? 1 : w;      // 沿线的步长
        final int lineStep = horizontal ? w : 1;  // 换下一条线的步长

        for (int ln = 0; ln < lines; ln++) {
            final int base = ln * lineStep;
            int sa = 0, sr = 0, sg = 0, sb = 0;

            // 初始窗口 [-r, r]
            for (int k = -r; k <= r; k++) {
                int c = src[base + step * clamp(k, len)];
                sa += (c >>> 24) & 0xFF;
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }

            for (int i = 0; i < len; i++) {
                dst[base + step * i] = (((sa + half) / div) << 24)
                        | (((sr + half) / div) << 16)
                        | (((sg + half) / div) << 8)
                        | ((sb + half) / div);

                // 窗口右移一格：把 i-r 挪出去，把 i+r+1 挪进来
                int co = src[base + step * clamp(i - r, len)];
                int ci = src[base + step * clamp(i + r + 1, len)];
                sa += ((ci >>> 24) & 0xFF) - ((co >>> 24) & 0xFF);
                sr += ((ci >> 16) & 0xFF) - ((co >> 16) & 0xFF);
                sg += ((ci >> 8) & 0xFF) - ((co >> 8) & 0xFF);
                sb += (ci & 0xFF) - (co & 0xFF);
            }
        }
    }

    /** 把越界索引夹到 [0, len-1]（clamp 取样，边缘不会变暗） */
    private static int clamp(int v, int len) {
        if (v < 0) return 0;
        if (v >= len) return len - 1;
        return v;
    }
}
