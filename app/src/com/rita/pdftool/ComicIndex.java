package com.rita.pdftool;

import android.graphics.BitmapFactory;
import android.media.ExifInterface;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 漫画页索引：每张图的像素尺寸 + EXIF 方向，以及由尺寸推导出的**虚拟分页**。
 *
 * <h3>快速打开优化</h3>
 * <ul>
 *   <li><b>纯 Java 图片头快解</b>：优先通过 {@link ImageHeaderProbe} 单趟读取前几 KB 解析
 *       PNG/JPEG(+EXIF)/WebP/GIF/BMP 宽高，避免每页走 JNI BitmapFactory + ExifInterface；</li>
 *   <li><b>图片目录多线程并行探测</b>：本地目录按 CPU 核数并行读头，300 张图数十毫秒完成；</li>
 *   <li><b>RAR / 7z 延迟按需探测</b>：无缓存的大固实包首次打开仅探测前 6 页（非条漫时），
 *       其余页在渲染到时按需补齐尺寸，彻底消除打开卡顿。</li>
 * </ul>
 */
final class ComicIndex {

    private static final int MAGIC = 0x43494458;
    private static final int VERSION = 3;

    /** 每片目标像素（ARGB 下约 8.8 MB）。 */
    private static final long SLICE_PIXELS = 2_200_000L;
    /** 长宽比低于这个值就不切。 */
    private static final double SLICE_MIN_RATIO = 4.0;
    /** 慢速压缩包（RAR / 7z）超过该页数时启用首屏快开 + 按需补探 */
    private static final int LAZY_ARCHIVE_THRESHOLD = 16;
    private static final int LAZY_INITIAL_PROBE = 6;

    /** 图片张数 */
    final int n;
    /** w[i] == -1 表示延迟未探测，w[i] == 0 表示损坏，>0 表示已探测有效宽 */
    final int[] w;
    final int[] h;
    /** 0=正常 3=180° 6=90° 8=270° */
    final byte[] orient;
    /** 0=静态 1=GIF 2=动图 WebP */
    final byte[] anim;

    /** 每张图切成几页 */
    private final int[] slices;
    /** 前缀和：第 i 张图的第一页是 pageStart[i] */
    private final int[] pageStart;
    /** 总虚拟页数 */
    final int pageCount;
    /** 未探测页使用的默认宽高比（来自前几页样本） */
    private final float defaultRatio;
    /** 尚未探测的图片张数（降为 0 时补写 .cidx 缓存） */
    private int unprobedCount;
    private final File cacheTarget;

    private ComicIndex(int[] w, int[] h, byte[] orient, byte[] anim, float defaultRatio, int unprobedCount, File cacheTarget) {
        this.n = w.length;
        this.w = w;
        this.h = h;
        this.orient = orient;
        this.anim = anim;
        this.defaultRatio = defaultRatio > 0.05f ? defaultRatio : 1.414f;
        this.unprobedCount = unprobedCount;
        this.cacheTarget = cacheTarget;
        this.slices = new int[n];
        this.pageStart = new int[n + 1];
        int total = 0;
        for (int i = 0; i < n; i++) {
            pageStart[i] = total;
            slices[i] = slicesOf(w[i], h[i]);
            total += slices[i];
        }
        pageStart[n] = total;
        this.pageCount = total;
    }

    // ============================================================
    //  尺寸推导
    // ============================================================

    /** 一张图切几页。<=0（未探测或损坏图）占一页。 */
    static int slicesOf(int w, int h) {
        if (w <= 0 || h <= 0) return 1;
        if (h / (double) w < SLICE_MIN_RATIO) return 1;
        int sh = sliceHeightOf(w);
        if (sh >= h) return 1;
        return (h + sh - 1) / sh;
    }

    /** 切片高度：目标 2.2MP，且不薄于正方形。 */
    static int sliceHeightOf(int w) {
        long byPixels = SLICE_PIXELS / Math.max(1, w);
        return (int) Math.max(Math.max(720L, w), byPixels);
    }

    private int sliceH(int img) {
        return sliceHeightOf(w[img]);
    }

    // ============================================================
    //  页 → 图 映射
    // ============================================================

    boolean valid(int page) {
        if (page < 0 || page >= pageCount) return false;
        int img = imageOf(page);
        return w[img] > 0 && h[img] > 0;
    }

    /** 若该页尚未探测尺寸（RAR/7z 懒加载模式），立即单页探测并补齐。 */
    void ensureProbed(ComicSource src, int page) {
        if (src == null || page < 0 || page >= pageCount) return;
        int img = imageOf(page);
        if (w[img] >= 0) return;
        int[] dim = probeOne(src, img);
        w[img] = dim[0];
        h[img] = dim[1];
        orient[img] = (byte) dim[2];
        anim[img] = (byte) dim[3];
        if (unprobedCount > 0 && --unprobedCount == 0 && cacheTarget != null && validCount() > 0) {
            save(this, cacheTarget);
        }
    }

    /** 该页所属图片的动图类型（0=静态 1=GIF 2=动图 WebP）。 */
    byte animType(int page) {
        if (page < 0 || page >= pageCount) return ImageHeaderProbe.ANIM_NONE;
        int img = imageOf(page);
        return (w[img] > 0 && h[img] > 0) ? anim[img] : ImageHeaderProbe.ANIM_NONE;
    }

    /** 该页所属图片是否被切成了多张虚拟页。 */
    boolean isSliced(int page) {
        if (page < 0 || page >= pageCount) return false;
        return slices[imageOf(page)] > 1;
    }

    /** 这一页属于第几张图（二分前缀和）。 */
    int imageOf(int page) {
        if (page <= 0) return 0;
        if (page >= pageCount) return n - 1;
        int lo = 0, hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (pageStart[mid] <= page) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    /** 这一页是所属图片的第几片（0 起）。 */
    int sliceIndex(int page) {
        int img = imageOf(page);
        return page - pageStart[img];
    }

    /** 这一页在源图里的 y 起点。 */
    int sliceTop(int page) {
        int img = imageOf(page);
        return sliceIndex(page) * sliceH(img);
    }

    /** 这一页在源图里的高度（最后一片可能短）。 */
    int sliceHeight(int page) {
        int img = imageOf(page);
        int top = sliceTop(page);
        return Math.min(sliceH(img), Math.max(1, h[img] - top));
    }

    /** 源图像素宽（所有切片相同）。 */
    int width(int page) {
        return w[imageOf(page)];
    }

    int imageHeight(int img) {
        return (img >= 0 && img < n) ? h[img] : -1;
    }

    float ratio(int page) {
        if (page < 0 || page >= pageCount) return defaultRatio;
        int img = imageOf(page);
        if (w[img] <= 0 || h[img] <= 0) return defaultRatio;
        return sliceHeight(page) / (float) w[img];
    }

    /** 已确认有效的图片张数。全 0 = 整包都读不出图（加密 / 损坏）。 */
    int validCount() {
        int c = 0;
        for (int i = 0; i < n; i++) if (w[i] > 0 && h[i] > 0) c++;
        return c;
    }

    /** 明确探测失败（损坏）的图片张数（不把尚未探测的懒加载页误算作坏图）。 */
    int badCount() {
        int c = 0;
        for (int i = 0; i < n; i++) if (w[i] == 0 || h[i] == 0) c++;
        return c;
    }

    // ============================================================
    //  构建 / 读写
    // ============================================================

    static ComicIndex loadOrBuild(ComicSource src, File sourceFile, File cacheDir) throws IOException {
        File cache = cacheFile(sourceFile, cacheDir);
        ComicIndex cached = load(cache, src.count());
        if (cached != null) {
            if (Debug.ON) Debug.log("comicIndex: 命中缓存 " + cache.getName()
                    + " images=" + cached.n + " pages=" + cached.pageCount);
            return cached;
        }
        long t0 = System.currentTimeMillis();
        ComicIndex idx = build(src, cache);
        long ms = System.currentTimeMillis() - t0;
        if (Debug.ON) {
            Debug.log("comicIndex: 构建完成 images=" + idx.n + " pages=" + idx.pageCount
                    + " unprobed=" + idx.unprobedCount + " 耗时=" + ms + "ms");
        }
        if (idx.unprobedCount == 0 && idx.validCount() > 0) save(idx, cache);
        return idx;
    }

    /** 缓存键必须包含「路径 + 大小 + 修改时间」，否则换包后会读到旧尺寸。 */
    private static File cacheFile(File f, File dir) {
        if (dir == null || f == null) return null;
        try {
            String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified() + "|v4";
            File sub = new File(dir, "comic_idx");
            if (!sub.isDirectory() && !sub.mkdirs()) return null;
            return new File(sub, Util.shortHash(key) + ".cidx");
        } catch (Throwable t) {
            return null;
        }
    }

    private static ComicIndex build(ComicSource src, File cacheTarget) {
        int n = src.count();
        int[] w = new int[n];
        int[] h = new int[n];
        byte[] o = new byte[n];
        byte[] a = new byte[n];

        // 1) 本地图片目录：多线程并行读头（ImageHeaderProbe 仅读前几 KB）
        if (n >= 12 && src.directFile(0) != null) {
            int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
            AtomicInteger next = new AtomicInteger(0);
            CountDownLatch done = new CountDownLatch(threads);
            for (int t = 0; t < threads; t++) {
                Thread worker = new Thread(() -> {
                    try {
                        while (true) {
                            int i = next.getAndIncrement();
                            if (i >= n) break;
                            int[] dim = probeOne(src, i);
                            w[i] = dim[0];
                            h[i] = dim[1];
                            o[i] = (byte) dim[2];
                            a[i] = (byte) dim[3];
                        }
                    } finally {
                        done.countDown();
                    }
                }, "comic-probe-" + t);
                worker.setDaemon(true);
                worker.start();
            }
            try { done.await(); } catch (InterruptedException ignored) { }
            return new ComicIndex(w, h, o, a, medianRatio(w, h, n), 0, cacheTarget);
        }

        // 2) RAR / 7z 大压缩包：首屏仅探测前 6 页；非条漫时其余页按需探测，实现秒开
        String kind = src.kind();
        boolean slowArchive = "rar".equals(kind) || "7z".equals(kind);
        if (slowArchive && n > LAZY_ARCHIVE_THRESHOLD) {
            int initial = Math.min(n, LAZY_INITIAL_PROBE);
            boolean hasWebtoon = false;
            int validInitial = 0;
            for (int i = 0; i < initial; i++) {
                int[] dim = probeOne(src, i);
                w[i] = dim[0];
                h[i] = dim[1];
                o[i] = (byte) dim[2];
                a[i] = (byte) dim[3];
                if (w[i] > 0 && h[i] > 0) {
                    validInitial++;
                    if (h[i] / (double) w[i] >= SLICE_MIN_RATIO) hasWebtoon = true;
                }
            }
            if (validInitial > 0 && !hasWebtoon) {
                for (int i = initial; i < n; i++) {
                    w[i] = -1;
                    h[i] = -1;
                }
                return new ComicIndex(w, h, o, a, medianRatio(w, h, initial), n - initial, cacheTarget);
            }
            // 条漫或前几页全坏：继续补齐剩余页，保持切片/错误诊断准确
            for (int i = initial; i < n; i++) {
                int[] dim = probeOne(src, i);
                w[i] = dim[0];
                h[i] = dim[1];
                o[i] = (byte) dim[2];
                a[i] = (byte) dim[3];
            }
            return new ComicIndex(w, h, o, a, medianRatio(w, h, n), 0, cacheTarget);
        }

        // 3) ZIP / 小包：单趟纯 Java 图片头快解
        for (int i = 0; i < n; i++) {
            int[] dim = probeOne(src, i);
            w[i] = dim[0];
            h[i] = dim[1];
            o[i] = (byte) dim[2];
            a[i] = (byte) dim[3];
            if (Debug.ON && i > 0 && i % 500 == 0) {
                Debug.log("comicIndex: " + i + "/" + n);
            }
        }
        return new ComicIndex(w, h, o, a, medianRatio(w, h, n), 0, cacheTarget);
    }

    private static float medianRatio(int[] w, int[] h, int limit) {
        float[] valid = new float[Math.min(limit, w.length)];
        int count = 0;
        for (int i = 0; i < valid.length; i++) {
            if (w[i] > 0 && h[i] > 0) {
                valid[count++] = h[i] / (float) w[i];
            }
        }
        if (count == 0) return 1.414f;
        java.util.Arrays.sort(valid, 0, count);
        return valid[count / 2];
    }

    /** 探测单张图片宽高、EXIF 方向与动图标记：优先纯 Java 读头，失败再回退 BitmapFactory + ExifInterface。 */
    private static int[] probeOne(ComicSource src, int i) {
        File direct = src.directFile(i);
        if (direct != null) {
            ImageHeaderProbe.Info fast = ImageHeaderProbe.probe(direct);
            if (fast != null) {
                return new int[]{fast.width, fast.height, fast.orient, fast.anim};
            }
            return probeFileFallback(direct);
        }

        // 压缩包条目：优先纯 Java 单趟流式解析（仅读前几 KB）
        InputStream fastIn = null;
        try {
            fastIn = src.open(i);
            ImageHeaderProbe.Info fast = ImageHeaderProbe.probe(fastIn);
            if (fast != null) {
                return new int[]{fast.width, fast.height, fast.orient, fast.anim};
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(fastIn);
        }

        return probeStreamFallback(src, i);
    }

    private static int[] probeFileFallback(File f) {
        int pw = 0, ph = 0;
        byte ori = 0;
        try {
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
            pw = opt.outWidth;
            ph = opt.outHeight;
            String nm = f.getName().toLowerCase(Locale.US);
            if (pw > 0 && (nm.endsWith(".jpg") || nm.endsWith(".jpeg"))) {
                ori = readExifOriFile(f.getAbsolutePath());
            }
        } catch (Throwable ignored) { }
        if (ori == 6 || ori == 8) { int t = pw; pw = ph; ph = t; }
        return new int[]{pw, ph, ori, ImageHeaderProbe.ANIM_NONE};
    }

    private static int[] probeStreamFallback(ComicSource src, int i) {
        String nm = src.name(i);
        boolean jpeg = nm != null && (nm.toLowerCase(Locale.US).endsWith(".jpg")
                || nm.toLowerCase(Locale.US).endsWith(".jpeg"));
        int pw = 0, ph = 0;
        byte ori = 0;
        InputStream in = null;
        boolean exifDone = false;
        try {
            in = src.open(i);
            BufferedInputStream bis = in instanceof BufferedInputStream
                    ? (BufferedInputStream) in : new BufferedInputStream(in, 65536);
            in = bis;
            if (jpeg) bis.mark(512 * 1024);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(bis, null, opt);
            pw = opt.outWidth;
            ph = opt.outHeight;
            if (jpeg && pw > 0) {
                try {
                    bis.reset();
                    ori = readExifOri(bis);
                    exifDone = true;
                } catch (IOException ignored) { }
            }
        } catch (Throwable t) {
            if (Debug.ON) Debug.log("comicProbe " + i + " failed: " + t);
        } finally {
            closeQuietly(in);
        }
        if (jpeg && pw > 0 && !exifDone) {
            InputStream in2 = null;
            try {
                in2 = src.open(i);
                ori = readExifOri(in2);
            } catch (Throwable ignored) {
            } finally {
                closeQuietly(in2);
            }
        }
        if (ori == 6 || ori == 8) { int t = pw; pw = ph; ph = t; }
        return new int[]{pw, ph, ori, ImageHeaderProbe.ANIM_NONE};
    }

    private static byte readExifOriFile(String path) {
        try {
            ExifInterface ex = new ExifInterface(path);
            return exifToCode(ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static byte readExifOri(InputStream in) throws IOException {
        ExifInterface ex = new ExifInterface(in);
        return exifToCode(ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
    }

    private static byte exifToCode(int v) {
        if (v == ExifInterface.ORIENTATION_ROTATE_90) return 6;
        if (v == ExifInterface.ORIENTATION_ROTATE_180) return 3;
        if (v == ExifInterface.ORIENTATION_ROTATE_270) return 8;
        return 0;
    }

    private static ComicIndex load(File f, int expect) {
        if (f == null || !f.isFile() || f.length() < 12) return null;
        DataInputStream in = null;
        try {
            in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 32768));
            if (in.readInt() != MAGIC) return null;
            if (in.readInt() != VERSION) return null;
            int n = in.readInt();
            if (n != expect || n < 0) return null;
            int[] w = new int[n];
            int[] h = new int[n];
            byte[] o = new byte[n];
            byte[] a = new byte[n];
            for (int i = 0; i < n; i++) {
                w[i] = in.readInt();
                h[i] = in.readInt();
                o[i] = in.readByte();
                a[i] = in.readByte();
            }
            return new ComicIndex(w, h, o, a, medianRatio(w, h, n), 0, f);
        } catch (Throwable t) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    private static void save(ComicIndex idx, File dst) {
        if (dst == null) return;
        File tmp = new File(dst.getAbsolutePath() + ".tmp");
        DataOutputStream out = null;
        try {
            out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 32768));
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(idx.n);
            for (int i = 0; i < idx.n; i++) {
                out.writeInt(idx.w[i]);
                out.writeInt(idx.h[i]);
                out.writeByte(idx.orient[i]);
                out.writeByte(idx.anim[i]);
            }
            out.flush();
            out.close();
            out = null;
            if (!tmp.renameTo(dst)) {
                if (!dst.isFile()) { /* keep tmp */ }
            }
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Throwable ignored) { }
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) { } }
        }
    }

    static void closeQuietly(java.io.Closeable c) {
        if (c != null) { try { c.close(); } catch (Throwable ignored) { } }
    }
}
