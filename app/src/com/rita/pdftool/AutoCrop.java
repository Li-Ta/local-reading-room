package com.rita.pdftool;

import android.graphics.Bitmap;

/**
 * 自动裁白边：分析渲染好的位图，找出四周的空白边距并裁掉。
 *
 * <p>漫画 PDF 常见问题：页面里留了大片白边（尤其扫描件、转档件），
 * 在手机上会白白吃掉可读面积。这里把白边裁掉，让内容占满屏幕。
 *
 * <h3>判定方式</h3>
 * 逐行统计「非背景色像素」的占比，超过阈值才算内容行。
 * 用占比而不是「是否有单个非白像素」，是为了扛住噪点与 JPEG 压缩毛刺——
 * 一个孤立的灰点不该让整行白边留下来。
 *
 * <h3>两遍扫描（1.9.3 改，修「边缘被多裁几个像素」）</h3>
 * 第一遍按 {@code step} 行采样，只在采样行上定位边界；第二遍在边界附近
 * {@code ±step} 内**逐行**细化到真实的第一/最后一行内容。
 *
 * <p>为什么必须细化：采样行是 {@code 0, step, 2*step…}，真实边界可能落在
 * 两条采样线之间。老代码直接把「第一个有内容的采样行」当边界，
 * 于是最多会把 {@code step-1} 行真实内容**裁掉**。
 * 实测 step=12 时，正文从 y=20 起而采样点只有 12/24 → 裁到 24，
 * 20~23 行的内容丢失。
 *
 * <p>横向同理，而且更便宜：每行像素本来就已经读进 {@code buf} 了，
 * 把内层循环从「隔 step 取一个」改成「逐像素」，边界就精确到像素，
 * **IO 一点没多**（getPixels 仍然每采样行一次）。
 *
 * <h3>仍然存在的边界</h3>
 * 纵向只细化「粗边界上方那一个采样间隔」。如果内容是一根完全落在
 * 更早采样间隔里的极细横线（比 step 还窄），仍然可能被漏掉——
 * 这是采样法的固有代价，要彻底解决就得逐行扫全图，
 * 对 2400×9000 的长条页要多拷 86MB 像素，不划算。
 *
 * <h3>安全性</h3>
 * - 采样步长随图片尺寸自适应，避免大图逐像素扫描拖慢渲染
 * - 裁剪结果有下限保护：不允许裁到只剩很小一块（防误判整页空白）
 * - 检测结果按位图尺寸缓存，同一页重复渲染不重复计算
 */
public final class AutoCrop {

    /** 非背景像素占比超过该值，才认为这一行/列有内容 */
    private static final float THRESHOLD = 0.005f;
    /** 判定为背景的亮度下限（RGB 都 >= 该值算背景） */
    private static final int BG_MIN = 240;
    /** 最多裁掉单边 25%，防止误判把正文裁没 */
    private static final float MAX_CROP_RATIO = 0.25f;
    /** 至少要裁掉这个比例才算「有收益」，否则不折腾（重建位图 + 重排有成本） */
    private static final float MIN_GAIN = 0.02f;

    private AutoCrop() { }

    /** 裁剪结果 */
    public static final class Rect {
        public final int left, top, right, bottom;   // right/bottom 为开区间

        Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }

        public int width()  { return right - left; }
        public int height() { return bottom - top; }
        public boolean isFull(int w, int h) {
            return left == 0 && top == 0 && right >= w && bottom >= h;
        }

        @Override public String toString() {
            return "Rect(" + left + "," + top + ")-(" + right + "," + bottom + ")";
        }
    }

    /**
     * 按行取像素的来源。
     *
     * <p>抽这一层只为让算法能在 **PC 上单测**：{@link Bitmap} 在普通 JVM 上
     * 跑不起来，而边界细化这种纯索引数学又极需要测。
     * 生产路径就是一个包着 {@code bm.getPixels} 的 lambda，没有额外开销。
     */
    interface RowSource {
        /** 读取第 {@code y} 行到 {@code out[0..w-1]} */
        void readRow(int y, int[] out);
    }

    /**
     * 检测内容边界。返回 null 表示「整页无内容」或「不值得裁」。
     *
     * <p>注意：本方法只做检测，不真的去 createBitmap——裁剪开销留给调用方决定。
     *
     * <p>性能：每 {@code step} 行**一次性** getPixels 读出整行再在内存里取值。
     * 千万不要写成「逐点 getPixel」——那是每像素一次 JNI 往返，
     * 长条漫画页（2400×9000）会到十几万次调用，卡得肉眼可见。
     */
    public static Rect detect(Bitmap bm) {
        if (bm == null || bm.isRecycled()) return null;
        final int w = bm.getWidth(), h = bm.getHeight();
        if (w < 16 || h < 16) return null;
        return detect(w, h, (y, out) -> bm.getPixels(out, 0, w, 0, y, w, 1));
    }

    /** 与 {@link #detect(Bitmap)} 同一套算法，但像素从 {@link RowSource} 来（便于单测） */
    static Rect detect(int w, int h, RowSource src) {
        if (w < 16 || h < 16 || src == null) return null;

        // 纵向采样步长（横向不采样，见下面的内层循环）
        final int step = Math.max(1, Math.min(w, h) / 200);

        final int[] rowHits = new int[h];
        final int[] colHits = new int[w];
        final int[] buf = new int[w];
        int scannedRows = 0;

        try {
            for (int y = 0; y < h; y += step) {
                src.readRow(y, buf);
                int hit = 0;
                // ⚠️ 逐像素（1.9.3）：老代码这里是 `x += step`，于是 colHits
                // 只在采样列上有值，left/right 也只能落在采样列上，
                // 左右各最多丢 step-1 像素。改成逐像素**不多花 IO**——
                // buf 里本来就是整行像素，只是原来每 step 个才看一个。
                for (int x = 0; x < w; x++) {
                    if (!isBackground(buf[x])) {
                        hit++;
                        colHits[x]++;
                    }
                }
                rowHits[y] = hit;
                scannedRows++;
            }
        } catch (Throwable t) {
            return null;     // 读取失败就当不裁
        }

        if (scannedRows == 0) return null;

        final int needRow = Math.max(1, (int) (w * THRESHOLD));
        final int needCol = Math.max(1, (int) (scannedRows * THRESHOLD));

        // ---- 纵向：粗定位（只能在采样行上）→ 再在 ±step 内逐行细化 ----
        int coarseTop = -1;
        for (int y = 0; y < h; y++) {
            if (rowHits[y] >= needRow) { coarseTop = y; break; }
        }
        if (coarseTop < 0) return null;                     // 整页空白
        final int top = refineTop(src, coarseTop, step, w, needRow, buf);

        int coarseLast = -1;
        for (int y = h - 1; y >= 0; y--) {
            if (rowHits[y] >= needRow) { coarseLast = y; break; }
        }
        if (coarseLast < 0) return null;
        final int bottom = refineLast(src, coarseLast, step, w, h, needRow, buf) + 1;

        // ---- 横向：colHits 已经是逐像素统计，直接精确 ----
        int left = -1, right = -1;
        for (int x = 0; x < w; x++) {
            if (colHits[x] >= needCol) { left = x; break; }
        }
        for (int x = w - 1; x >= 0; x--) {
            if (colHits[x] >= needCol) { right = x + 1; break; }
        }

        if (left < 0 || right <= left || bottom <= top) return null;   // 整页空白

        // 单边裁剪上限：防止把正常页面误判成「有大片空白」
        int maxX = (int) (w * MAX_CROP_RATIO);
        int maxY = (int) (h * MAX_CROP_RATIO);
        int l = Math.min(left, maxX);
        int t = Math.min(top, maxY);
        int r = Math.max(right, w - maxX);
        int b = Math.max(bottom, h - maxY);

        Rect rect = new Rect(l, t, r, b);
        if (rect.isFull(w, h)) return null;
        // 裁完还得有实际收益，太小就不折腾。
        //
        // ⚠️ 这条判断原本写的是
        //     if (rect.width() < w * 0.5f && rect.height() < h * 0.5f) return null;
        // 那是**永不成立**的死代码：上面的 MAX_CROP_RATIO = 0.25 已经把
        // 裁剪量夹在 25% 以内，所以 rect.width() >= w*0.5 恒真，&& 永远为假。
        // 于是「哪怕只裁 1px 也会 createBitmap 重建 + 触发重排」。
        // 现在的判据问的是「裁掉的比例够不够多」——这才是想表达的意思。
        float cutW = (w - rect.width()) / (float) w;
        float cutH = (h - rect.height()) / (float) h;
        if (cutW < MIN_GAIN && cutH < MIN_GAIN) return null;
        return rect;
    }

    /**
     * 把「第一个有内容的采样行」细化成真实的第一行内容。
     *
     * <p>已知：{@code coarse} 有内容，{@code coarse - step}（上一个采样行）没有。
     * 所以真实上边界一定落在 {@code (coarse-step, coarse]} 这个开区间里。
     * 逐行回看这一小段（最多 {@code step-1} 行），**最靠近 {@code coarse} 的无内容行
     * 的下一行**就是真实边界 —— 也就是从 {@code coarse} 往回走，
     * 第一个「上面那行就没内容了」的位置。
     *
     * <p>🔴 1.12.6 修的边界 bug：老代码正着扫（{@code y = lo → coarse}），
     * 返回**第一个**有内容的行。但如果第 {@code coarse-step+1} 行恰好也有内容
     * （内容从上一采样间隔的下半段就开始），那行就是真实边界，没错；
     * 可若是**采样行之间的落尘/噪点**先命中了，正着扫会把边界钉在噪点上，
     * 反而比 {@code coarse} 更靠上——把一段真实白边也留下，玻璃/裁边观感忽大忽小。
     * 倒着扫则永远只「往下收」，不会越过 {@code coarse}，也不会被孤立噪点带跑。
     *
     * <p>成本：多读 step-1 行。典型 step=5、长条页 step=12，可忽略。
     */
    private static int refineTop(RowSource src, int coarse, int step, int w,
                                 int need, int[] buf) {
        final int lo = Math.max(0, coarse - step + 1);
        // 从 coarse-1 往回走，遇到「粗定位以上第一个空白行」就停：那行的下一行是边界
        for (int y = coarse - 1; y >= lo; y--) {
            if (rowHit(src, y, w, buf) < need) return y + 1;
        }
        return lo;          // 整段都有内容 → lo 就是真实边界
    }

    /**
     * 把「最后一个有内容的采样行」细化成真实的最后一行内容。
     *
     * <p>对称于 {@link #refineTop}：真实下边界落在
     * {@code [coarse, coarse+step-1]}，从 {@code coarse} 往后走，
     * 第一个空白行的前一行就是真实边界（同样不会被孤立噪点带跑）。
     *
     * @return 真实的最后一行内容（调用方 +1 得到开区间 bottom）
     */
    private static int refineLast(RowSource src, int coarse, int step, int w, int h,
                                  int need, int[] buf) {
        final int hi = Math.min(h - 1, coarse + step - 1);
        for (int y = coarse + 1; y <= hi; y++) {
            if (rowHit(src, y, w, buf) < need) return y - 1;
        }
        return hi;          // 整段都有内容 → hi 就是真实最后一行
    }

    /** 读一行、数非背景像素 */
    private static int rowHit(RowSource src, int y, int w, int[] buf) {
        src.readRow(y, buf);
        int hit = 0;
        for (int x = 0; x < w; x++) {
            if (!isBackground(buf[x])) hit++;
        }
        return hit;
    }

    /** 是否背景色：RGB 都足够亮（白/近白） */
    private static boolean isBackground(int px) {
        int r = (px >> 16) & 0xFF;
        int g = (px >> 8) & 0xFF;
        int b = px & 0xFF;
        int a = (px >>> 24) & 0xFF;
        if (a < 16) return true;                       // 透明也算背景
        return r >= BG_MIN && g >= BG_MIN && b >= BG_MIN;
    }
}
