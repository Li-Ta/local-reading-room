package com.rita.pdftool;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 把一条漫画**虚拟页**解码进 PdfView 给的位图。
 *
 * <h3>两条解码路径</h3>
 * <ul>
 *   <li><b>整图缓存</b>：源图 ≤ 6MP 时解一次、缓存住，同一张图的后续切片直接裁——
 *       避免一张图切 3 片就解 3 遍。</li>
 *   <li><b>区域解码</b>：更大的图落到临时文件，用 {@code BitmapRegionDecoder}
 *       只解当前这一片（800×24000 的条漫每片 2.2MP，内存稳态）。</li>
 * </ul>
 *
 * <p>临时文件只有一份：换图时删上一张的。顺序阅读时不会反复解压。
 *
 * <p>EXIF 旋转用 Canvas 的 translate/rotate 原地画，不复制位图。
 */
final class ComicPageDecoder {

    /** 单次区域解码允许的像素（ARGB 约 64MB）。 */
    private static final long MAX_DECODE_PIXELS = 16_000_000L;
    /** 整图缓存的上限（约 24MB）。超过就走区域解码。 */
    private static final long MAX_CACHED_IMAGE_PIXELS = 6_000_000L;
    /** 缩略图解码上限（约 16MB）。 */
    private static final long MAX_THUMB_PIXELS = 4_000_000L;
    /** 单图解压上限（128 MB），防压缩炸弹撑爆磁盘。 */
    private static final long MAX_EXTRACT_BYTES = 128L * 1024 * 1024;

    private final ComicSource src;
    private final ComicIndex idx;
    private final File tmpDir;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);

    private int cachedImg = -1;
    private int cachedSample = Integer.MAX_VALUE;
    private Bitmap cachedBmp;

    private int regionImg = -1;
    private File regionFile;
    private BitmapRegionDecoder region;

    ComicPageDecoder(ComicSource src, ComicIndex idx, File tmpDir) {
        this.src = src;
        this.idx = idx;
        this.tmpDir = tmpDir;
        if (tmpDir != null) tmpDir.mkdirs();
    }

    /** 将视觉坐标系下的垂直切片 [0..visW, top..top+sh] 映射回未旋转位图的像素矩形。 */
    private static Rect mapVisualSliceToRaw(int rawW, int rawH, int visW, int visH,
                                            int top, int sh, byte ori) {
        if (rawW <= 0 || rawH <= 0 || visW <= 0 || visH <= 0) return null;
        if (ori == 6) {
            // 顺时针 90°：视觉 Y 沿原始 X 正向
            float fx = rawW / (float) visH;
            int x0 = Math.max(0, Math.round(top * fx));
            int x1 = Math.min(rawW, x0 + Math.max(1, Math.round(sh * fx)));
            return x1 > x0 ? new Rect(x0, 0, x1, rawH) : null;
        }
        if (ori == 8) {
            // 顺时针 270°：视觉 Y 沿原始 X 反向
            float fx = rawW / (float) visH;
            int x1 = Math.min(rawW, rawW - Math.round(top * fx));
            int x0 = Math.max(0, x1 - Math.max(1, Math.round(sh * fx)));
            return x1 > x0 ? new Rect(x0, 0, x1, rawH) : null;
        }
        if (ori == 3) {
            // 180°：视觉 Y 沿原始 Y 反向
            float fy = rawH / (float) visH;
            int y1 = Math.min(rawH, rawH - Math.round(top * fy));
            int y0 = Math.max(0, y1 - Math.max(1, Math.round(sh * fy)));
            return y1 > y0 ? new Rect(0, y0, rawW, y1) : null;
        }
        float fy = rawH / (float) visH;
        int y0 = Math.max(0, Math.round(top * fy));
        int y1 = Math.min(rawH, y0 + Math.max(1, Math.round(sh * fy)));
        return y1 > y0 ? new Rect(0, y0, rawW, y1) : null;
    }

    /** 整页渲染。返回 false = 这一页解不出来（交给 PdfView 的失败页名单）。 */
    boolean render(int page, Bitmap dst, int bgColor) {
        if (dst == null) return false;
        idx.ensureProbed(src, page);
        if (!idx.valid(page)) return false;
        int img = idx.imageOf(page);
        int sw = idx.width(page);
        int ih = idx.imageHeight(img);
        int top = idx.sliceTop(page);
        int sh = idx.sliceHeight(page);
        byte ori = idx.orient[img];
        int dw = dst.getWidth(), dh = dst.getHeight();

        Bitmap bm = null;
        Rect srcRect = null;
        boolean owned = false;
        try {
            if ((long) sw * ih <= MAX_CACHED_IMAGE_PIXELS) {
                bm = cachedFull(img, sw, ih, dw);
                if (bm == null) return false;
                srcRect = mapVisualSliceToRaw(bm.getWidth(), bm.getHeight(), sw, ih, top, sh, ori);
                if (srcRect == null) return false;
            } else {
                bm = regionSlice(img, sw, ih, top, sh, dw, dh, ori);
                if (bm == null) return false;
                owned = true;
            }
            Canvas c = new Canvas(dst);
            c.drawColor(bgColor);
            drawOriented(c, bm, srcRect, dw, dh, ori);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (owned && bm != null) {
                try { bm.recycle(); } catch (Throwable ignored) { }
            }
        }
    }

    /**
     * 缩略图：等比缩放到目标宽，取**顶部**一段填进 dst（尊重 EXIF 方向）。
     */
    boolean thumb(int page, Bitmap dst, int bgColor) {
        if (dst == null) return false;
        idx.ensureProbed(src, page);
        if (!idx.valid(page)) return false;
        int dw = dst.getWidth(), dh = dst.getHeight();
        if (dw <= 0 || dh <= 0) return false;
        int img = idx.imageOf(page);
        int sw = idx.width(page);
        int ih = idx.imageHeight(img);
        int top = idx.sliceTop(page);
        int sh = idx.sliceHeight(page);
        byte ori = idx.orient[img];
        float dstRatio = dh / (float) dw;
        int cropH = Math.min(sh, Math.max(1, (int) (sw * dstRatio)));

        int sample = 1;
        while (sw / (sample * 2) >= dw && cropH / (sample * 2) >= dh) sample *= 2;
        while ((long) (sw / sample) * (ih / sample) > MAX_THUMB_PIXELS) sample *= 2;

        Bitmap full = null;
        boolean croppedByRegion = false;
        // 超长本地条漫优先区域解码当前切片顶部，避免整张 24000px 长图全量解压
        if (ih > sw * 3 && src.directFile(img) != null) {
            full = decodeThumbRegion(img, sw, ih, top, cropH, dw, dh, ori);
            croppedByRegion = (full != null);
        }
        if (full == null) {
            full = decodeSampled(img, sample, Bitmap.Config.RGB_565);
        }
        if (full == null) return false;
        try {
            Canvas c = new Canvas(dst);
            c.drawColor(bgColor);
            Rect srcRect = croppedByRegion
                    ? new Rect(0, 0, full.getWidth(), full.getHeight())
                    : mapVisualSliceToRaw(full.getWidth(), full.getHeight(), sw, ih, top, cropH, ori);
            if (srcRect == null) return false;
            int rot = ori == 6 ? 90 : ori == 8 ? 270 : ori == 3 ? 180 : 0;
            float visW = (rot == 90 || rot == 270) ? srcRect.height() : srcRect.width();
            float visH = (rot == 90 || rot == 270) ? srcRect.width() : srcRect.height();
            float drawH = Math.min(dh, dw * (visH / Math.max(1f, visW)));
            drawOriented(c, full, srcRect, dw, Math.max(1, Math.round(drawH)), ori);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { full.recycle(); } catch (Throwable ignored) { }
        }
    }

    private Bitmap decodeThumbRegion(int img, int sw, int ih, int top, int cropH, int dw, int dh, byte ori) {
        ensureRegion(img);
        if (region == null) return null;
        Rect rawRect = mapVisualSliceToRaw(region.getWidth(), region.getHeight(), sw, ih, top, cropH, ori);
        if (rawRect == null) return null;
        int sample = 1;
        while (sw / (sample * 2) >= dw && cropH / (sample * 2) >= dh) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        o.inSampleSize = sample;
        try {
            return region.decodeRegion(rawRect, o);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ============================================================
    //  整图缓存
    // ============================================================

    private Bitmap cachedFull(int img, int sw, int ih, int dw) {
        int sample = 1;
        while (sw / (sample * 2) >= dw) sample *= 2;
        while ((long) (sw / sample) * (ih / sample) > MAX_CACHED_IMAGE_PIXELS) sample *= 2;
        // 放大后需要更高清晰度（更小 sample）时重新解码，避免复用模糊低清图
        if (cachedImg == img && cachedBmp != null && !cachedBmp.isRecycled() && cachedSample <= sample) {
            return cachedBmp;
        }
        releaseCache();
        Bitmap bm = decodeSampled(img, sample);
        if (bm == null) return null;
        cachedImg = img;
        cachedSample = sample;
        cachedBmp = bm;
        return bm;
    }

    private void releaseCache() {
        if (cachedBmp != null) {
            try { cachedBmp.recycle(); } catch (Throwable ignored) { }
            cachedBmp = null;
        }
        cachedImg = -1;
        cachedSample = Integer.MAX_VALUE;
    }

    // ============================================================
    //  区域解码
    // ============================================================

    private Bitmap regionSlice(int img, int sw, int ih, int top, int sh, int dw, int dh, byte ori) {
        ensureRegion(img);
        if (region == null) return fallbackSlice(img, sw, ih, top, sh, dw, dh, ori);
        Rect rawRect = mapVisualSliceToRaw(region.getWidth(), region.getHeight(), sw, ih, top, sh, ori);
        if (rawRect == null) return null;
        int sample = 1;
        while (sw / (sample * 2) >= dw && sh / (sample * 2) >= dh) sample *= 2;
        while ((long) (sw / sample) * (sh / sample) > MAX_DECODE_PIXELS) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inSampleSize = sample;
        try {
            return region.decodeRegion(rawRect, o);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 区域解码器不支持这种格式时的兜底：整图解一次再裁（受 16MP 限制）。 */
    private Bitmap fallbackSlice(int img, int sw, int ih, int top, int sh, int dw, int dh, byte ori) {
        int sample = 1;
        while (sw / (sample * 2) >= dw && sh / (sample * 2) >= dh) sample *= 2;
        while ((long) (sw / sample) * (ih / sample) > MAX_DECODE_PIXELS) sample *= 2;
        Bitmap full = decodeSampled(img, sample);
        if (full == null) return null;
        try {
            Rect r = mapVisualSliceToRaw(full.getWidth(), full.getHeight(), sw, ih, top, sh, ori);
            if (r == null) return null;
            return Bitmap.createBitmap(full, r.left, r.top, r.width(), r.height());
        } catch (Throwable t) {
            return null;
        } finally {
            try { full.recycle(); } catch (Throwable ignored) { }
        }
    }

    /** 把当前图落到临时文件并开区域解码器；本地图片文件夹直读原件且绝不删除。 */
    private void ensureRegion(int img) {
        if (regionImg == img && region != null) return;
        releaseRegion();
        File direct = src.directFile(img);
        if (direct != null && direct.isFile()) {
            try {
                region = BitmapRegionDecoder.newInstance(direct.getAbsolutePath(), false);
                regionImg = img;
                regionFile = null; // 绝不标记原件为临时文件
                return;
            } catch (Throwable t) {
                region = null;
                return;
            }
        }
        if (tmpDir == null) return;
        File f = new File(tmpDir, "img_" + img + ".bin");
        try {
            if (!f.isFile() || f.length() == 0) {
                if (!extractTo(img, f)) {
                    try { f.delete(); } catch (Throwable ignored) { }
                    return;
                }
            }
            region = BitmapRegionDecoder.newInstance(f.getAbsolutePath(), false);
            regionImg = img;
            regionFile = f;
        } catch (Throwable t) {
            region = null;
            try { f.delete(); } catch (Throwable ignored) { }
        }
    }

    private boolean extractTo(int img, File dst) {
        InputStream in = null;
        OutputStream os = null;
        File tmp = new File(dst.getAbsolutePath() + ".part");
        try {
            in = src.open(img);
            os = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            long total = 0;
            int r;
            while ((r = in.read(buf)) > 0) {
                total += r;
                if (total > MAX_EXTRACT_BYTES) {
                    throw new java.io.IOException("comic entry exceeds max extract limit");
                }
                os.write(buf, 0, r);
            }
            os.flush();
            os.close();
            os = null;
            if (!tmp.renameTo(dst)) {
                try { tmp.delete(); } catch (Throwable ignored) { }
                return dst.isFile() && dst.length() > 0;
            }
            return true;
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Throwable ignored) { }
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            try { if (os != null) os.close(); } catch (Throwable ignored) { }
        }
    }

    private void releaseRegion() {
        if (region != null) {
            try { region.recycle(); } catch (Throwable ignored) { }
            region = null;
        }
        if (regionFile != null) {
            try { regionFile.delete(); } catch (Throwable ignored) { }
            regionFile = null;
        }
        regionImg = -1;
    }

    // ============================================================
    //  基础解码
    // ============================================================

    /** OOM 时自动加大采样重试一次，避免一页大图把整本书打成失败页。 */
    private Bitmap decodeSampled(int img, int sample) {
        return decodeSampled(img, sample, Bitmap.Config.ARGB_8888);
    }

    private Bitmap decodeSampled(int img, int sample, Bitmap.Config config) {
        for (int attempt = 0; attempt < 2; attempt++) {
            InputStream in = null;
            try {
                in = src.open(img);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = config;
                o.inSampleSize = sample;
                Bitmap bm = BitmapFactory.decodeStream(in, null, o);
                if (bm != null) return bm;
                return null;
            } catch (OutOfMemoryError e) {
                sample *= 2;
                if (Debug.ON) Debug.log("comicDecode OOM, retry sample=" + sample);
            } catch (Throwable t) {
                return null;
            } finally {
                ComicIndex.closeQuietly(in);
            }
        }
        return null;
    }

    private void drawOriented(Canvas c, Bitmap bm, Rect src, int dw, int dh, byte ori) {
        float rawW = src == null ? bm.getWidth() : src.width();
        float rawH = src == null ? bm.getHeight() : src.height();
        int rot = ori == 6 ? 90 : ori == 8 ? 270 : ori == 3 ? 180 : 0;
        float visW = (rot == 90 || rot == 270) ? rawH : rawW;
        float visH = (rot == 90 || rot == 270) ? rawW : rawH;
        float s = Math.min(dw / visW, dh / visH);
        c.save();
        c.translate(dw / 2f, dh / 2f);
        if (rot != 0) c.rotate(rot);
        // Canvas 已按 rot 旋转，绘制目标矩形必须用未交换的 rawW / rawH，避免 90°/270° 拉伸裁切
        RectF r = new RectF(-rawW * s / 2f, -rawH * s / 2f, rawW * s / 2f, rawH * s / 2f);
        c.drawBitmap(bm, src, r, paint);
        c.restore();
    }

    void close() {
        releaseCache();
        releaseRegion();
        if (tmpDir != null) {
            File[] fs = tmpDir.listFiles();
            if (fs != null) {
                for (File f : fs) { try { f.delete(); } catch (Throwable ignored) { } }
            }
            // 只删自己这一层，别碰 comic_tmp 下别的引擎的目录
            try { tmpDir.delete(); } catch (Throwable ignored) { }
        }
    }
}
