package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * 图片压缩包阅读引擎：把 zip / 7z / rar 里的图片序列伪装成「页」。
 *
 * <p>接入点是 {@link PdfEngine}：{@code PdfView}、{@code ThumbLoader}、
 * {@code PageThumbStore}、{@code PdfActivity} 全部不用知道下面是什么容器。
 *
 * <p>1.15.1 起长图会在 {@link ComicIndex} 里切成虚拟页；同一张图的相邻切片
 * 通过 {@link #pageGapBefore(int)} 返回 0 贴紧，滚动时看不出接缝。
 *
 * <p>线程约定照抄现有规矩：实例只在 pdf-render 线程创建、使用、关闭。
 */
final class ComicEngine extends PdfEngine {

    private final ComicSource src;
    private final ComicIndex idx;
    private final ComicPageDecoder dec;
    private boolean closed;

    private ComicEngine(ComicSource s, ComicIndex i, File tmpDir) {
        this.src = s;
        this.idx = i;
        this.dec = new ComicPageDecoder(s, i, tmpDir);
    }

    static ComicEngine openComic(File f) throws IOException {
        File cache = cacheDir();
        ComicSource s = ComicSource.open(f, cache);
        try {
            ComicIndex idx = ComicIndex.loadOrBuild(s, f, cache);
            if (idx.pageCount <= 0) {
                throw new IOException("folder".equals(s.kind())
                        ? "文件夹里没有可读图片" : "压缩包里没有可读图片");
            }
            // 整包一张都解不出来：加密 ZIP 的典型表现（java.util.zip 不报错，
            // 直接把密文当图片喂给 BitmapFactory），也可能是整包损坏。
            if (idx.validCount() == 0) {
                // 整本都解不出来时，再单独开一页把容器的真实原因问出来：
                // 加密 7z/RAR 在这一步才会抛「加密的 … 暂不支持」，直接
                // 报「可能已加密」等于让用户猜。
                String detail = null;
                try { s.open(0).close(); } catch (IOException e) { detail = e.getMessage(); }
                catch (Throwable ignored) { }
                if (detail != null && detail.contains("加密")) throw new IOException(detail);
                throw new IOException("folder".equals(s.kind())
                        ? "文件夹里的图片都解不出来（可能已损坏）"
                        : "压缩包里的图片都解不出来（可能已加密或损坏）");
            }
            int bad = idx.badCount();
            if (bad > 0) {
                PdfEngine.setWarning("有 " + bad + " 张图片无法解码，已留空页");
            }
            // ⚠️ 每个引擎一个独立临时目录（1.15.1 实测踩到）：
            // 换书时旧引擎的 close() 在渲染线程收尾，会删「comic_tmp 下所有文件」，
            // 正好把新引擎刚解出来的临时图删掉 → 那一页变成失败占位。
            File tmp = null;
            if (cache != null) {
                File base = new File(cache, "comic_tmp");
                base.mkdirs();
                tmp = new File(base, "t" + Long.toHexString(System.nanoTime()));
            }
            if (Debug.ON) {
                Debug.log("comicOpen: " + f.getName() + " kind=" + s.kind()
                        + " images=" + idx.n + " pages=" + idx.pageCount);
            }
            return new ComicEngine(s, idx, tmp);
        } catch (Throwable t) {
            try { s.close(); } catch (Throwable ignored) { }
            if (t instanceof IOException) throw (IOException) t;
            throw new IOException("打开压缩包失败：" + t);
        }
    }

    private static File cacheDir() {
        try {
            Context c = Prefs.appContext();
            return c == null ? null : c.getCacheDir();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 该页动图类型（0=静态 1=GIF 2=动图 WebP）；未探测的懒加载页会先补探。 */
    byte animatedPageType(int page) {
        if (closed || page < 0 || page >= idx.pageCount) return ImageHeaderProbe.ANIM_NONE;
        idx.ensureProbed(src, page);
        return idx.animType(page);
    }

    /** 是否适合在漫画阅读页内联直接播放（动图且未被切成长图切片）。 */
    boolean canInlineAnimate(int page) {
        return animatedPageType(page) != ImageHeaderProbe.ANIM_NONE && !idx.isSliced(page);
    }

    String gifPageName(int page) {
        if (animatedPageType(page) == ImageHeaderProbe.ANIM_NONE) return null;
        return src.name(idx.imageOf(page));
    }

    byte[] gifPage(int page) {
        if (animatedPageType(page) == ImageHeaderProbe.ANIM_NONE) return null;
        int image = idx.imageOf(page);
        try (java.io.InputStream stream = src.open(image)) {
            byte[] bytes = ReaderImageViewer.readLimited(stream, src.length(image));
            return ImageHeaderProbe.isAnimated(bytes) ? bytes : null;
        } catch (IOException ignored) { return null; }
    }

    /** 导出当前漫画页对应的原图字节（供保存到手机相册用）。 */
    byte[] pageImageBytes(int page) {
        if (closed || page < 0 || page >= idx.pageCount) return null;
        int image = idx.imageOf(page);
        try (java.io.InputStream stream = src.open(image)) {
            return ReaderImageViewer.readLimited(stream, src.length(image));
        } catch (IOException ignored) { return null; }
    }

    String pageImageName(int page) {
        if (closed || page < 0 || page >= idx.pageCount) return null;
        return src.name(idx.imageOf(page));
    }

    @Override public int pageCount() { return idx.pageCount; }

    @Override public float pageRatio(int i) { return idx.ratio(i); }

    @Override public int[] pageSize(int i) {
        if (!idx.valid(i)) return null;
        return new int[]{idx.width(i), idx.sliceHeight(i)};
    }

    @Override public boolean render(int i, Bitmap bmp) {
        if (closed) return false;
        return dec.render(i, bmp, 0xFFFFFFFF);
    }

    @Override public boolean renderThumb(int i, Bitmap bmp) {
        if (closed) return false;
        return dec.thumb(i, bmp, 0xFFFFFFFF);
    }

    /** 源图像素宽：让 PdfView 不要为了放大而解码超过原图的分辨率。 */
    @Override public int sourceWidth(int i) { return idx.width(i); }

    /**
     * 同一张长图的相邻切片之间不留缝（1.15.1）。
     *
     * <p>其它页返回 -1 = 用 PdfView 的全局页间距档位。
     */
    @Override public int pageGapBefore(int i) {
        return idx.sliceIndex(i) > 0 ? 0 : -1;
    }

    /** 漫画没有 PDF 大纲；返回 null 表示「本引擎不支持」，界面据此隐藏入口。 */
    @Override public List<OutlineEntry> outline() { return null; }

    @Override public String name() { return "漫画/" + src.kind(); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { dec.close(); } catch (Throwable ignored) { }
        try { src.close(); } catch (Throwable ignored) { }
    }
}
