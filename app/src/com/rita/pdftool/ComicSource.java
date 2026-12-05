package com.rita.pdftool;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedInputStream;
import java.util.Locale;

/**
 * 漫画容器抽象：把一个「图片集合」暴露成可按索引读取的条目序列。
 *
 * <p>不碰 Android 位图 API，只负责枚举与解压。这样 {@link ComicIndex} 与
 * 容器实现能在 PC 上单独测（JVM 里有 java.util.zip）。
 *
 * <p>线程约定与 {@link PdfEngine} 一致：实例只在 pdf-render 线程创建、使用、关闭。
 */
abstract class ComicSource implements Closeable {

    /** 支持的图片扩展名（小写，带点）。 */
    static final String[] IMAGE_EXT = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp"};

    /** 支持的容器扩展名（小写，带点）。 */
    static final String[] COMIC_EXT = {".cbz", ".zip", ".7z", ".cb7", ".rar", ".cbr"};

    abstract int count();

    abstract String name(int i);

    /** 未压缩大小；未知返回 -1。 */
    abstract long length(int i);

    abstract InputStream open(int i) throws IOException;

    /** 若条目本身已是本地磁盘文件，返回原文件供区域解码直读（绝不删除）。 */
    File directFile(int i) { return null; }

    abstract String kind();

    @Override
    public void close() throws IOException { }

    static boolean isImageName(String n) {
        if (n == null) return false;
        String s = n.toLowerCase(Locale.US);
        for (String e : IMAGE_EXT) if (s.endsWith(e)) return true;
        return false;
    }

    static boolean isComicName(String n) {
        return Util.isComicContainerName(n);
    }

    /** 压缩包里常见的垃圾条目：macOS 资源叉、隐藏文件、系统缩略图。 */
    static boolean isJunk(String path) {
        if (path == null) return true;
        String lower = path.toLowerCase(Locale.US);
        if (lower.startsWith("__macosx/") || lower.contains("/__macosx/")) return true;
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String base = slash >= 0 ? path.substring(slash + 1) : path;
        if (base.startsWith(".")) return true;
        if (base.equalsIgnoreCase("thumbs.db")) return true;
        if (base.equalsIgnoreCase("desktop.ini")) return true;
        if (lower.endsWith(".ds_store")) return true;
        return false;
    }

    /** 只看前 8 字节判断是不是漫画容器（zip / 7z / rar）。 */
    static boolean looksLikeComic(File f) {
        byte[] h = readHead(f, 8);
        if (h.length >= 4 && h[0] == 'P' && h[1] == 'K'
                && (h[2] == 3 || h[2] == 5 || h[2] == 7)
                && (h[3] == 4 || h[3] == 6 || h[3] == 8)) return true;
        if (h.length >= 6 && (h[0] & 0xFF) == 0x37 && (h[1] & 0xFF) == 0x7A
                && (h[2] & 0xFF) == 0xBC && (h[3] & 0xFF) == 0xAF
                && (h[4] & 0xFF) == 0x27 && (h[5] & 0xFF) == 0x1C) return true;
        return h.length >= 7 && h[0] == 'R' && h[1] == 'a' && h[2] == 'r'
                && h[3] == '!' && (h[4] & 0xFF) == 0x1A && h[5] == 0x07;
    }

    /**
     * 按**魔数**打开容器，扩展名只用于报错文案。
     *
     * <p>真实素材里 `.cbz` 是 PNG、`.zip` 其实是 7z 的情况都存在，按后缀分派
     * 会把「能读的文件」判成损坏。
     */
    static ComicSource open(File f, File cacheDir) throws IOException {
        // 1.21.0：图片文件夹也算容器，直接读目录里的图
        if (f != null && f.isDirectory()) return new FolderComicSource(f);
        if (f == null || !f.isFile()) throw new IOException("文件不存在");
        byte[] h = readHead(f, 8);
        if (h.length >= 4 && h[0] == 'P' && h[1] == 'K'
                && (h[2] == 3 || h[2] == 5 || h[2] == 7)
                && (h[3] == 4 || h[3] == 6 || h[3] == 8)) {
            return new ZipComicSource(f);
        }
        if (h.length >= 6 && (h[0] & 0xFF) == 0x37 && (h[1] & 0xFF) == 0x7A
                && (h[2] & 0xFF) == 0xBC && (h[3] & 0xFF) == 0xAF
                && (h[4] & 0xFF) == 0x27 && (h[5] & 0xFF) == 0x1C) {
            return new SevenZComicSource(f);
        }
        if (h.length >= 7 && h[0] == 'R' && h[1] == 'a' && h[2] == 'r'
                && h[3] == '!' && (h[4] & 0xFF) == 0x1A && h[5] == 0x07) {
            // RAR4（... 00）与 RAR5（... 01 00）都交给原生 UnRAR（1.15.2）
            return new RarComicSource(f, cacheDir);
        }
        throw new IOException("不是可识别的漫画压缩包");
    }

    private static byte[] readHead(File f, int n) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[n];
            int got = 0;
            while (got < n) {
                int r = in.read(b, got, n - got);
                if (r <= 0) break;
                got += r;
            }
            if (got == n) return b;
            byte[] out = new byte[got];
            System.arraycopy(b, 0, out, 0, got);
            return out;
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    static InputStream buffered(InputStream in) {
        return new BufferedInputStream(in, 8192);
    }
}
