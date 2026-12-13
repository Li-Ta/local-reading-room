package com.rita.pdftool;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 「图片文件夹」的枚举逻辑（1.21.0）。
 *
 * <p>为什么单独一个类：{@link FolderComicSource} 要继承 {@link ComicSource}，
 * 后者又牵着 zip/7z/rar 三个实现；而「列出目录里的图片并排好序」这件事
 * 只依赖 {@link Util#naturalCompare}，拆出来就能在 PC 上直接测。
 *
 * <p>口径（按主人 2026-11-17 的选择）：
 * <ul>
 *   <li>一个目录**直接**含图片 = 一本漫画；</li>
 *   <li>子目录也各自算一本，父子同时含图时会出现「父一本、子一本」；</li>
 *   <li>只列直接子文件，不递归——递归会让「第一卷/第二卷」被父目录吞掉。</li>
 * </ul>
 */
public final class ImageFolder {

    /** 少于这个数不当作漫画（避免把截图目录、图标缓存当成书）。 */
    public static final int MIN_IMAGES = 5;

    /** Android 明确标记「这里没有媒体」的哨兵文件。 */
    static final String NOMEDIA = ".nomedia";

    private ImageFolder() { }

    public static boolean isImageName(String name) {
        if (name == null || name.isEmpty()) return false;
        String s = name.toLowerCase(Locale.US);
        return s.endsWith(".jpg") || s.endsWith(".jpeg") || s.endsWith(".png")
                || s.endsWith(".webp") || s.endsWith(".gif") || s.endsWith(".bmp");
    }

    // 正常扫描、载入磁盘快照及部分删除后的核对都刷新总字节数；翻页和搜索不反复列目录。
    private static final java.util.Map<File, Long> FOLDER_BYTES = Collections.synchronizedMap(
            new java.util.LinkedHashMap<File, Long>(128, .75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<File, Long> entry) {
                    return size() > 2 * Util.SCAN_MAX_COUNT;
                }
            });

    static void rememberBytes(File dir, long bytes) { FOLDER_BYTES.put(dir, bytes); }

    static boolean hasSize(File dir) { return FOLDER_BYTES.containsKey(dir); }

    static long sortBytes(File dir) {
        Long bytes = FOLDER_BYTES.get(dir);
        return bytes != null ? bytes : totalBytes(dir);
    }

    static int totalImages(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            rememberBytes(dir, -1);
            return 0;
        }
        int count = 0;
        long total = 0;
        for (File f : files) if (isPage(f)) {
            count++;
            total += f.length();
        }
        rememberBytes(dir, total);
        return count;
    }

    public static long totalBytes(File dir) {
        File[] files = dir.listFiles();
        long total = files == null ? -1 : 0;
        if (files != null) for (File file : files) if (isPage(file)) total += file.length();
        rememberBytes(dir, total);
        return total;
    }

    private static boolean isPage(File f) {
        return f.isFile() && !f.getName().startsWith(".") && isImageName(f.getName());
    }

    /** 仅删除已确认的直接子图片；不删除目录、子目录或其他文件。 */
    static boolean deleteOriginals(File folder, List<File> confirmed) {
        if (confirmed.isEmpty()) return false;
        boolean complete = true;
        for (File f : confirmed) {
            if (!folder.equals(f.getParentFile()) || !isPage(f) || !f.delete()) complete = false;
        }
        return complete;
    }

    /** 目录里的图片，按自然序排好；目录不存在/不可读时返回空表。 */
    public static List<File> list(File dir) {
        List<File> out = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) return out;
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        for (File f : kids) {
            if (isPage(f)) out.add(f);
        }
        Collections.sort(out, (a, b) -> Util.naturalCompare(a.getName(), b.getName()));
        return out;
    }

    /**
     * 这个目录能不能当一本漫画。
     *
     * <p>三个条件：直接图片数 ≥ {@link #MIN_IMAGES}、没有 {@code .nomedia}、
     * 目录名不是系统媒体目录（相机/电影/音乐）。最后一条是防「相册被当成漫画」，
     * 真正放漫画的目录一般不会叫这些名字。
     */
    public static boolean isComicFolder(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        String name = dir.getName();
        if (name.startsWith(".")) return false;
        if (isSystemMediaDir(name)) return false;
        if (new File(dir, NOMEDIA).exists()) return false;
        return countImages(dir) >= MIN_IMAGES;
    }

    /** 便宜版本：只数数量，够 MIN_IMAGES 就提前返回。 */
    public static int countImages(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return 0;
        int n = 0;
        for (File f : kids) {
            if (!f.isFile()) continue;
            String nm = f.getName();
            if (nm.startsWith(".")) continue;
            if (!isImageName(nm)) continue;
            if (++n >= MIN_IMAGES) return n;
        }
        return n;
    }

    public static boolean isSystemMediaDir(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(Locale.US);
        return s.equals("dcim") || s.equals("movies") || s.equals("music")
                || s.equals("android") || s.equals("screenshots")
                || s.equals("thumbnails") || s.equals(".thumbnails");
    }

    /** 找自然序第一张图（O(N) 单趟，不排序整目录；给缩略图快速取封面用）。 */
    public static File firstImage(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        File best = null;
        for (File f : kids) {
            if (!isPage(f)) continue;
            if (best == null || Util.naturalCompare(f.getName(), best.getName()) < 0) {
                best = f;
            }
        }
        return best;
    }

    /** 封面：文件夹里第一张图；没有则 null。 */
    public static String coverOf(File dir) {
        File first = firstImage(dir);
        return first == null ? null : first.getAbsolutePath();
    }
}
