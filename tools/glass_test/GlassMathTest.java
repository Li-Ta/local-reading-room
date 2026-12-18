package com.rita.pdftool;

/**
 * {@link Glass#boxBlur} 的纯数学验证（跑在 PC 的普通 JVM 上）。
 *
 * <h3>为什么能脱离 Android 跑</h3>
 * {@code Glass} 里除了 {@code tint()/dp()/snapshotToArgb()/argbToBitmap()}
 * 这几个必须碰 Context/Bitmap 的入口，核心的 {@code boxBlur} 只吃
 * {@code int[]}，一个 android 类型都不碰。所以只要编译期挂上
 * {@code android.jar} 补类型定义，运行期就是纯 Java。
 *
 * <p>⚠️ 本测试<b>直接编译生产代码</b>（{@code Glass.java}），不是复制一份算法来测。
 * 复制版在源码改动后会静默失效却依然显示 PASS，等于没测。
 *
 * <h3>怎么跑</h3>
 * <pre>
 *   bash tools/glass_test/run.sh
 * </pre>
 */
public class GlassMathTest {

    private static int pass = 0, fail = 0;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail.isEmpty() ? "" : "   " + detail));
        if (ok) pass++; else fail++;
    }

    private static int alpha(int c) { return (c >>> 24) & 0xFF; }
    private static int red(int c)   { return (c >> 16) & 0xFF; }
    private static int lum(int c)   { return red(c); }

    private static double linear(double channel) {
        double s = channel / 255;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static double luminance(int color, int behind) {
        double a = alpha(color) / 255.0, base = behind * (1 - a);
        return 0.2126 * linear(red(color) * a + base)
                + 0.7152 * linear(((color >>> 8) & 255) * a + base)
                + 0.0722 * linear((color & 255) * a + base);
    }

    private static void checkDialogs() {
        // 对比纯黑与纯白底图，甚至不计入外围遮罩和系统虚化带来的改善。
        boolean opaque = true, dense = true;
        double minimum = 21;
        String worst = "";
        for (UiPreset preset : UiPreset.values()) {
            for (boolean dark : new boolean[]{false, true}) {
                for (boolean blurred : new boolean[]{false, true}) {
                    for (int color : preset.dialogColors(dark, blurred)) {
                        if (!blurred || !preset.isLiquidGlass()) opaque &= alpha(color) == 255;
                        else dense &= alpha(color) >= 240 && alpha(color) < 255;
                        for (int behind : new int[]{0, 255}) {
                            double bg = luminance(color, behind);
                            for (int text : new int[]{preset.text(dark), preset.secondary(dark)}) {
                                double fg = luminance(text, 0);
                                double ratio = (Math.max(bg, fg) + 0.05) / (Math.min(bg, fg) + 0.05);
                                if (ratio < minimum) {
                                    minimum = ratio;
                                    worst = preset.id + (dark ? " 深色" : " 浅色");
                                }
                            }
                        }
                    }
                }
            }
        }
        check("弹窗未虚化时完全遮住底图，纸感始终不透明", opaque, "");
        check("玻璃弹窗开启虚化时不透明度至少 94%", dense, "");
        check("弹窗主次文字对比度至少 4.5:1", minimum >= 4.5, worst + " " + minimum);
    }

    /** 填满整张图 */
    private static int[] fill(int w, int h, int color) {
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, color);
        return px;
    }

    public static void main(String[] args) {
        checkDialogs();
        System.out.println("=== Glass.boxBlur 数学验证 ===");

        // ===== 用例 1：一个白点被摊开 =====
        // 模糊的定义就是「峰值下降、影响扩散」。总和会因边缘 clamp 略有出入，
        // 所以只断言「峰值确实降了」且「能量没有凭空消失（不为全黑）」。
        {
            int w = 64, h = 64;
            int[] px = fill(w, h, 0xFF000000);
            px[(h / 2) * w + (w / 2)] = 0xFFFFFFFF;

            int before = lum(px[(h / 2) * w + (w / 2)]);
            Glass.boxBlur(px, w, h, 4, 3);

            int peak = 0;
            long sum = 0;
            for (int c : px) { peak = Math.max(peak, lum(c)); sum += lum(c); }
            System.out.println("用例1  白点  峰值 " + before + " -> " + peak
                    + "  总亮度和 " + sum);
            check("白点扩散：峰值下降", peak < before, "peak=" + peak);
            check("白点扩散：能量仍存在", sum > 0, "sum=" + sum);
            // 扩散范围应该明显大于 1 像素
            int spread = 0;
            for (int x = 0; x < w; x++) if (lum(px[(h / 2) * w + x]) > 0) spread++;
            check("白点扩散：影响范围大于 1px", spread > 1, "spread=" + spread + "px");
        }

        // ===== 用例 2：radius = 0 必须完全不动 =====
        // 这是「关闭模糊」的路径（setBlurEnabled(false) 之外的低成本降级），
        // 一旦它偷偷改了像素，降级就会变成「没模糊但颜色也变了」。
        {
            java.util.Random rnd = new java.util.Random(42);
            int w = 37, h = 23;
            int[] px = new int[w * h];
            for (int i = 0; i < px.length; i++) px[i] = rnd.nextInt();
            int[] before = px.clone();

            Glass.boxBlur(px, w, h, 0, 3);
            boolean same = java.util.Arrays.equals(px, before);
            check("radius=0 数组不变", same, "");

            Glass.boxBlur(px, w, h, 5, 0);
            same = java.util.Arrays.equals(px, before);
            check("passes=0 数组不变", same, "");
        }

        // ===== 用例 3：均匀色模糊后必须还是那个色 =====
        // 这是最容易被写错的用例：边界 clamp 写反（取 0 而不是取边缘像素）
        // 会立刻把四周压暗，一眼就能看出来。
        {
            int w = 40, h = 31;
            int[] px = fill(w, h, 0xFF3366CC);
            Glass.boxBlur(px, w, h, 5, 3);

            int maxErr = 0;
            for (int c : px) {
                maxErr = Math.max(maxErr, Math.abs(red(c) - 0x33));
                maxErr = Math.max(maxErr, Math.abs(((c >> 8) & 0xFF) - 0x66));
                maxErr = Math.max(maxErr, Math.abs((c & 0xFF) - 0xCC));
                maxErr = Math.max(maxErr, Math.abs(alpha(c) - 0xFF));
            }
            System.out.println("用例3  均匀色 #3366CC  最大通道误差 " + maxErr);
            check("均匀色不变（含边缘）", maxErr <= 1, "maxErr=" + maxErr);
        }

        // ===== 用例 4：左右镜像对称 =====
        // 图形本身左右对称时，模糊结果也必须左右对称（误差 ≤1，舍入导致）。
        // 这条能抓出「滑动窗口没有对称处理」这类下标 off-by-one。
        {
            int w = 64, h = 16;
            int[] px = fill(w, h, 0xFFFFFFFF);
            // 中间一条竖黑条，严格居中
            for (int y = 0; y < h; y++)
                for (int x = 28; x < 36; x++)
                    px[y * w + x] = 0xFF000000;

            Glass.boxBlur(px, w, h, 3, 3);

            int maxErr = 0;
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    maxErr = Math.max(maxErr,
                            Math.abs(lum(px[y * w + x]) - lum(px[y * w + (w - 1 - x)])));
            System.out.println("用例4  居中竖条  左右对称最大误差 " + maxErr);
            check("竖条左右对称", maxErr <= 1, "maxErr=" + maxErr);

            // 上下也应对称（同一图形上下也对称）
            int maxErrV = 0;
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    maxErrV = Math.max(maxErrV,
                            Math.abs(lum(px[y * w + x]) - lum(px[(h - 1 - y) * w + x])));
            check("竖条上下对称", maxErrV <= 1, "maxErr=" + maxErrV);
        }

        // ===== 用例 5：透明与白相邻不能糊出「白雾」 =====
        // 根因：把 R/G/B/A 各自独立模糊，会出现 alpha 已经归零、
        // 但 rgb 还残留白色的像素（0x00FFFFFF 这类）。放大叠加时就是一圈白边。
        // 正确做法是预乘 alpha（Glass.boxBlur 已做）。
        {
            int w = 32, h = 8;
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    px[y * w + x] = x < w / 2 ? 0x00FFFFFF : 0xFFFFFFFF;

            Glass.boxBlur(px, w, h, 4, 3);

            int bad = 0, halfAlpha = 0;
            for (int c : px) {
                int a = alpha(c);
                if (a == 0 && (red(c) != 0 || ((c >> 8) & 0xFF) != 0 || (c & 0xFF) != 0)) bad++;
                if (a > 0 && a < 255) halfAlpha++;
            }
            System.out.println("用例5  透明|白  边界  脏像素 " + bad
                    + "  半透明过渡像素 " + halfAlpha);
            check("透明区糊完不留白色 rgb", bad == 0, "bad=" + bad);
            check("边界确实产生了渐变", halfAlpha > 0, "halfAlpha=" + halfAlpha);
        }

        // ===== 用例 6：常量取值落在合理区间 =====
        // 这些常量决定了整个 App 的观感与耗电，写错一个数量级（比如
        // 24 -> 240）会让主线程直接卡死。给它们一个区间护栏。
        {
            boolean ok = Glass.BLUR_RADIUS_DP > 0 && Glass.BLUR_RADIUS_DP <= 60
                    && Glass.DOWNSAMPLE >= 1 && Glass.DOWNSAMPLE <= 16
                    && Glass.BLUR_PASSES >= 1 && Glass.BLUR_PASSES <= 8
                    && Glass.NAV_BAR_DP >= 48 && Glass.NAV_BAR_DP <= 56
                    && Glass.navInsetPx(null) == Glass.dp(null, Glass.NAV_BAR_DP) + Glass.dp(null, Glass.NAV_MARGIN_DP)
                    && Glass.DUR_APPEAR_MS >= 80 && Glass.DUR_APPEAR_MS <= 600
                    && Glass.DUR_SWITCH_MS >= 80 && Glass.DUR_SWITCH_MS <= 600
                    && Glass.DUR_PRESS_MS >= 40 && Glass.DUR_PRESS_MS <= 300
                    && Glass.DUR_RELEASE_MS >= 40 && Glass.DUR_RELEASE_MS <= 600
                    && Glass.REFRESH_MS >= 16 && Glass.REFRESH_MS <= 500
                    && alpha(Glass.TINT_LIGHT) >= 0x40 && alpha(Glass.TINT_LIGHT) <= 0xE0
                    && alpha(Glass.TINT_DARK) >= 0x40 && alpha(Glass.TINT_DARK) <= 0xE0;
            System.out.println("用例6  R=" + Glass.BLUR_RADIUS_DP
                    + "  DS=1/" + Glass.DOWNSAMPLE
                    + "  passes=" + Glass.BLUR_PASSES
                    + "  navBar=" + Glass.NAV_BAR_DP + "+" + Glass.NAV_MARGIN_DP + "dp"
                    + "  时长=" + Glass.DUR_APPEAR_MS + "/" + Glass.DUR_SWITCH_MS
                    + "/" + Glass.DUR_PRESS_MS + "/" + Glass.DUR_RELEASE_MS
                    + "  refresh=" + Glass.REFRESH_MS);
            check("常量区间合理", ok, "");

            // 降采样后每帧要处理的像素数 = 面板像素 / DS²，粗算一下确保便宜
            int panelPx = 1080 * 160;                    // 一条 1080 宽的导航栏
            int work = panelPx / (Glass.DOWNSAMPLE * Glass.DOWNSAMPLE);
            System.out.println("       1080x160 面板降采样后只处理 " + work + " 像素（"
                    + Glass.BLUR_PASSES + " 轮）");
            check("模糊工作量在主线程可接受范围", work < 12000, "work=" + work);
        }

        System.out.println();
        System.out.println("汇总: PASS=" + pass + "  FAIL=" + fail);
        if (fail == 0) {
            System.out.println("✓ 全部通过");
        } else {
            System.out.println("✗ 有失败");
            System.exit(1);
        }
    }
}
