package com.rita.pdftool;

/**
 * {@link AutoCrop} 边界算法的验证（纯 JVM，跑在 PC 上）。
 *
 * <h3>为什么能脱离 Android 跑</h3>
 * {@code AutoCrop} 依赖 {@code android.graphics.Bitmap}，但那只被
 * {@code detect(Bitmap)} 用到。真正做数学的是包内可见的
 * {@code detect(int, int, RowSource)} —— 它只碰 {@code int[]}，
 * 编译时挂上 {@code android.jar} 就能在普通 JVM 上跑。
 *
 * <p>⚠️ 这个测试**直接调用生产代码**，不是复制一份算法来测。
 * 第一版我就是复制了一份 —— 那种测试在代码改动后会静默失效、
 * 却依然显示 PASS，等于没测。
 *
 * <h3>怎么跑</h3>
 * <pre>
 *   bash tools/autocrop_test/run.sh
 * </pre>
 */
public class AutoCropTest {

    private static final int WHITE = 0xFFFFFFFF;
    private static final int BLACK = 0xFF000000;

    private static int pass = 0, fail = 0;

    /** 合成一张白底图，内容矩形 [x0,x1) × [y0,y1) 涂黑 */
    private static AutoCrop.RowSource canvas(int w, int h,
                                             int x0, int y0, int x1, int y1) {
        return (y, out) -> {
            boolean inRow = y >= y0 && y < y1;
            for (int x = 0; x < w; x++) {
                out[x] = (inRow && x >= x0 && x < x1) ? BLACK : WHITE;
            }
        };
    }

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail.isEmpty() ? "" : "   " + detail));
        if (ok) pass++; else fail++;
    }

    private static String s(AutoCrop.Rect r) {
        return r == null ? "null" : r.toString();
    }

    public static void main(String[] args) {
        // ===== 用例 1：四边都要精确到像素 =====
        // 800x2400 → step = max(1, min(800,2400)/200) = 4
        {
            int w = 800, h = 2400, x0 = 100, y0 = 20, x1 = 700, y1 = 2000;
            int step = Math.max(1, Math.min(w, h) / 200);
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, x0, y0, x1, y1));
            System.out.println("用例1  step=" + step + "  真值 [x " + x0 + "-" + x1
                    + ", y " + y0 + "-" + y1 + "]  ->  " + s(r));
            check("四边精确", r != null && r.left == x0 && r.top == y0
                    && r.right == x1 && r.bottom == y1, "");
        }

        // ===== 用例 2：正文从 y=21 起，采样行是 20/24 =====
        // 老算法会把 top 定在 24，丢掉 21~23 三行；新算法必须回到 21。
        {
            int w = 800, h = 2400, x0 = 100, y0 = 21, x1 = 700, y1 = 2000;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, x0, y0, x1, y1));
            System.out.println("用例2  真 top=" + y0 + "（采样行 20/24）  ->  " + s(r));
            check("top 找回非采样行的真实边界", r != null && r.top == y0,
                    "top=" + (r == null ? "null" : r.top));
        }

        // ===== 用例 3：底边落在非采样行 =====
        {
            int w = 800, h = 2400, x0 = 100, y0 = 20, x1 = 700, y1 = 1999;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, x0, y0, x1, y1));
            System.out.println("用例3  真 bottom=" + y1 + "  ->  " + s(r));
            check("bottom 精确（开区间 +1）", r != null && r.bottom == y1,
                    "bottom=" + (r == null ? "null" : r.bottom));
        }

        // ===== 用例 4：横向右边界落在非采样列 =====
        {
            int w = 2000, h = 4000;      // step = 10
            int x0 = 503, y0 = 50, x1 = 1512, y1 = 3900;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, x0, y0, x1, y1));
            System.out.println("用例4  step=10  真 [x " + x0 + "-" + x1 + "]  ->  " + s(r));
            // x0=503 会被 MAX_CROP_RATIO(=2000*0.25=500) 夹到 500，那是安全上限不是误差；
            // right=1512 > w-maxX=1500，不会被夹，可用来精确验证。
            check("right 精确到像素", r != null && r.right == x1,
                    "right=" + (r == null ? "null" : r.right));
            check("left 被裁剪上限夹住（安全行为）", r != null && r.left == 500,
                    "left=" + (r == null ? "null" : r.left));
        }

        // ===== 用例 5：全幅内容 → 不裁 =====
        {
            int w = 600, h = 1200;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, 0, 0, w, h));
            check("全幅内容返回 null", r == null, "得到 " + s(r));
        }

        // ===== 用例 6：全白 → 不裁 =====
        {
            int w = 600, h = 1200;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, 0, 0, 0, 0));
            check("全白返回 null", r == null, "得到 " + s(r));
        }

        // ===== 用例 7：step=1 的小图，首尾精确保留 =====
        {
            int w = 100, h = 150, x0 = 10, y0 = 7, x1 = 90, y1 = 140;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, x0, y0, x1, y1));
            check("step=1 时四边精确", r != null && r.left == x0 && r.top == y0
                            && r.right == x1 && r.bottom == y1,
                    "得到 " + s(r));
        }

        // ===== 用例 8：横向边界落在非采样列（验证逐像素扫描）=====
        //
        // ⚠️ 这条用例我改了三版，三版都是测试设计的问题，记下来免得再犯：
        //   ① 3px 宽竖线 → detect 返回 null。真因是 needRow = max(1, w*0.005)
        //      = 4 > 3，行阈值不达标。那是**正确行为**（细线不该算整行有内容）。
        //   ② 内容从 x=402 起、w=900 → left 被 maxX=225 夹住。
        //   ③ 内容从 x=602 起、w=1200 → left 又被 maxX=300 夹住。
        //
        // ②③ 暴露了我对这个上限的误解：`left = min(真实left, w*25%)` 意思是
        // 「最多往左只裁 25%」，所以**任何 left 超过 25% 的内容都会被夹到 25%**。
        // 这是有意为之的安全保护（防误判把正文裁没），不是 bug。
        //
        // 所以要验证横向精度，必须让 left 落在 25% **以内**，
        // 同时又不落在采样列上：下面用 w=1200（maxX=300，step=6，
        // 采样列 0/6/12…），内容从 x=203 起 —— 203 < 300（不被夹），
        // 且 203 不是 6 的整数倍（不在采样列上）。
        {
            int w = 1200, h = 2400;
            int x0 = 203, x1 = 1000, y0 = 50, y1 = 2350;
            AutoCrop.Rect r = AutoCrop.detect(w, h, canvas(w, h, x0, y0, x1, y1));
            System.out.println("用例8  左边界 203，采样列是 6 的倍数，maxX=300  ->  " + s(r));
            check("左边界精确到像素（老算法只能落在 204）",
                    r != null && r.left == x0, "left=" + (r == null ? "null" : r.left));
        }

        // ===== 用例 9：采样行之间有孤立噪点，边界不能被它带跑（1.12.6）=====
        //
        // 场景：真实正文从 y=600 起（600 正好是 4 的倍数 = 采样行），
        // 但 y=602 这一行撒了一整行深色噪点（≥ needRow 个像素），
        // 而 602 落在 600 与 604 两个采样行之间、不会被采样到。
        //
        // 老 refineTop 正着从 lo=max(0,600-3)=597 扫到 599 就停，
        // 返回 597（其实 597~599 是白的，正确边界是 600）。
        // 新实现按「从 coarse 往回找第一个空白行」收敛，必须给出 600。
        {
            int w = 800, h = 2400;
            final int bodyY = 600;
            AutoCrop.RowSource noisy = (y, out) -> {
                boolean body = y >= bodyY && y < 2000;
                boolean speck = (y == 602);
                for (int x = 0; x < w; x++) {
                    boolean in = x >= 100 && x < 700;
                    out[x] = ((body || speck) && in) ? BLACK : WHITE;
                }
            };
            AutoCrop.Rect r = AutoCrop.detect(w, h, noisy);
            System.out.println("用例9  真 top=" + bodyY + "，y=602 有整行噪点  ->  " + s(r));
            check("top 不被采样间隙里的噪点带跑", r != null && r.top == bodyY,
                    "top=" + (r == null ? "null" : r.top));
        }

        System.out.println();
        System.out.println("=== 汇总: PASS=" + pass + "  FAIL=" + fail + " ===");
        if (fail > 0) System.exit(1);
    }
}
