package com.rita.pdftool;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link Util#siblingPdf} 的 PC 侧验证（1.9.7「读完自动接下一卷」的核心逻辑）。
 *
 * <p>不依赖 Android —— siblingPdf 只用 File + naturalCompare，
 * 所以能在普通 JVM 上真跑，不需要模拟器。
 *
 * <p>用法: bash tools/next_volume_test/run.sh
 */
public class NextVolumeTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        testNaturalOrderChain();
        testFirstAndLast();
        testNonPdfIgnored();
        testMixedShelf();
        testNovelVolumes();
        testHiddenSkipped();
        testSingleFile();
        testMissingFile();
        testEmptyDir();
        testChapterNumbers();
        testSortedBookChains();
        testReadOrderSnapshot();
        testVideoSortOrder();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    // ==================== 用例 ====================

    /** 分卷连载：1-5話 → 6-11話 → 12-17話，应该按自然序依次接续 */
    static void testNaturalOrderChain() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "示例A 1-5話.pdf");
            make(dir, "示例A 6-11話.pdf");
            make(dir, "示例A 12-17話.pdf");

            String p0 = new File(dir, "示例A 1-5話.pdf").getAbsolutePath();
            String p1 = new File(dir, "示例A 6-11話.pdf").getAbsolutePath();
            String p2 = new File(dir, "示例A 12-17話.pdf").getAbsolutePath();

            eq("第一本→下一本", p1, next(p0));
            eq("第二本→下一本", p2, next(p1));
            eq("第三本→下一本（无）", null, next(p2));

            eq("第三本→上一本", p1, prev(p2));
            eq("第二本→上一本", p0, prev(p1));
            eq("第一本→上一本（无）", null, prev(p0));
        } finally {
            rm(dir);
        }
    }

    /** 自然序的关键：第2话必须排在第10话前面（字典序会排反） */
    static void testChapterNumbers() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "第1话.pdf");
            make(dir, "第2话.pdf");
            make(dir, "第10话.pdf");
            make(dir, "第20话.pdf");

            String p1 = new File(dir, "第1话.pdf").getAbsolutePath();
            String p2 = new File(dir, "第2话.pdf").getAbsolutePath();
            String p10 = new File(dir, "第10话.pdf").getAbsolutePath();
            String p20 = new File(dir, "第20话.pdf").getAbsolutePath();

            eq("第1话→第2话", p2, next(p1));
            eq("第2话→第10话", p10, next(p2));
            eq("第10话→第20话", p20, next(p10));
        } finally {
            rm(dir);
        }
    }

    /** 首/末本的边界 */
    static void testFirstAndLast() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "a.pdf");
            make(dir, "b.pdf");

            String a = new File(dir, "a.pdf").getAbsolutePath();
            String b = new File(dir, "b.pdf").getAbsolutePath();

            eq("首本上一本为空", null, prev(a));
            eq("末本下一本为空", null, next(b));
        } finally {
            rm(dir);
        }
    }

    /** 非 PDF 文件不能混进接续链（否则会「下一本」跳到图片或 txt） */
    static void testNonPdfIgnored() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "a.pdf");
            make(dir, "b.txt");
            make(dir, "c.jpg");
            make(dir, "d.pdf");

            String a = new File(dir, "a.pdf").getAbsolutePath();
            String d = new File(dir, "d.pdf").getAbsolutePath();

            eq("跳过 txt/jpg，直接接 d.pdf", d, next(a));
        } finally {
            rm(dir);
        }
    }

    static void testMixedShelf() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "01.cbz");
            make(dir, "02.pdf");
            make(dir, "03.cbr");
            make(dir, "04.pdf");
            File imageBook = new File(dir, "05-images");
            if (!imageBook.mkdir()) throw new AssertionError("cannot make image folder");
            for (int i = 1; i <= 5; i++) make(imageBook, i + ".jpg");
            String first = new File(dir, "01.cbz").getAbsolutePath();
            String third = new File(dir, "03.cbr").getAbsolutePath();
            eq("PDF 接续跳过漫画", new File(dir, "04.pdf").getAbsolutePath(),
                    next(new File(dir, "02.pdf").getAbsolutePath()));
            eq("漫画接卷跳过 PDF", third, Util.siblingComic(first, true).getAbsolutePath());
            eq("漫画接卷纳入图片文件夹", imageBook.getAbsolutePath(),
                    Util.siblingComic(third, true).getAbsolutePath());
            eq("漫画向前接卷也不串类型", first, Util.siblingComic(third, false).getAbsolutePath());
        } finally {
            rm(dir);
        }
    }

    static void testNovelVolumes() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "第1卷.txt");
            make(dir, "第2卷.pdf");
            make(dir, "第3卷.epub");
            make(dir, "第10卷.txt");
            make(dir, "doc_0123456789abcdef.txt");
            String first = new File(dir, "第1卷.txt").getAbsolutePath();
            String third = new File(dir, "第3卷.epub").getAbsolutePath();
            String last = new File(dir, "第10卷.txt").getAbsolutePath();
            eq("小说可以从 TXT 接到 EPUB 并跳过 PDF", third, novelSibling(first, true));
            eq("小说分卷按数字自然序排列", last, novelSibling(third, true));
            eq("小说可以向前返回 TXT", first, novelSibling(third, false));
            eq("小说末卷之后没有缓存副本", null, novelSibling(last, true));
        } finally {
            rm(dir);
        }
    }

    static String novelSibling(String path, boolean forward) {
        File f = Util.siblingBook(path, forward, Prefs.SCOPE_NOVEL, file -> true);
        return f == null ? null : f.getAbsolutePath();
    }

    /** 隐藏文件要跳过（.nomedia、.DS_Store 等） */
    static void testHiddenSkipped() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "a.pdf");
            make(dir, ".hidden.pdf");
            make(dir, "b.pdf");

            String a = new File(dir, "a.pdf").getAbsolutePath();
            String b = new File(dir, "b.pdf").getAbsolutePath();

            eq("跳过 .hidden.pdf", b, next(a));
        } finally {
            rm(dir);
        }
    }

    /** 目录里只有一个 PDF：两边都没有邻居 */
    static void testSingleFile() throws Exception {
        File dir = mkTempDir();
        try {
            make(dir, "only.pdf");
            String p = new File(dir, "only.pdf").getAbsolutePath();
            eq("单文件→下一本为空", null, next(p));
            eq("单文件→上一本为空", null, prev(p));
        } finally {
            rm(dir);
        }
    }

    /** 文件已被删除（路径不存在）：不该抛异常，返回 null */
    static void testMissingFile() {
        eq("不存在的文件", null, next("/nonexistent/foo/bar.pdf"));
        eq("null 路径", null, next((String) null));
    }

    /** 空目录 */
    static void testEmptyDir() throws Exception {
        File dir = mkTempDir();
        try {
            eq("空目录", null, next(new File(dir, "a.pdf").getAbsolutePath()));
        } finally {
            rm(dir);
        }
    }

    /** PDF / 漫画 / 小说按时间、大小、格式排序后，上一卷/下一卷必须跟随所选顺序 */
    static void testSortedBookChains() throws Exception {
        File dir = mkTempDir();
        try {
            File pdfA = writeSized(dir, "A.pdf", 10, 1000L);
            File pdfB = writeSized(dir, "B.pdf", 30, 3000L);
            File pdfC = writeSized(dir, "C.pdf", 20, 2000L);
            // PDF 时间新→旧：B -> C -> A
            eq("PDF 时间序 第1→第2", pdfC.getAbsolutePath(), sibling(pdfB, true, Prefs.SCOPE_PDF, Prefs.SORT_TIME));
            eq("PDF 时间序 第2→第3", pdfA.getAbsolutePath(), sibling(pdfC, true, Prefs.SCOPE_PDF, Prefs.SORT_TIME));
            eq("PDF 时间序 末本为空", null, sibling(pdfA, true, Prefs.SCOPE_PDF, Prefs.SORT_TIME));
            // PDF 大小大→小：B(30) -> C(20) -> A(10)
            eq("PDF 大小序 第1→第2", pdfC.getAbsolutePath(), sibling(pdfB, true, Prefs.SCOPE_PDF, Prefs.SORT_SIZE));
            eq("PDF 大小序 第2→第1", pdfB.getAbsolutePath(), sibling(pdfC, false, Prefs.SCOPE_PDF, Prefs.SORT_SIZE));

            // 漫画：大小(1)大→小、同大小按自然序兜底；时间(2)新→旧
            File cbz10 = writeSized(dir, "10.cbz", 50, 1000L);
            File cbz2 = writeSized(dir, "2.cbz", 50, 3000L);
            File cbz1 = writeSized(dir, "1.cbz", 10, 2000L);
            // 大小序：2.cbz(50) -> 10.cbz(50) -> 1.cbz(10)
            eq("漫画 大小序同大小按名称自然序", cbz10.getAbsolutePath(), sibling(cbz2, true, Prefs.SCOPE_COMIC, 1));
            eq("漫画 大小序 第2→第3", cbz1.getAbsolutePath(), sibling(cbz10, true, Prefs.SCOPE_COMIC, 1));
            // 时间序：2.cbz(3000) -> 1.cbz(2000) -> 10.cbz(1000)
            eq("漫画 时间序 第1→第2", cbz1.getAbsolutePath(), sibling(cbz2, true, Prefs.SCOPE_COMIC, 2));
            eq("漫画 时间序 第2→第3", cbz10.getAbsolutePath(), sibling(cbz1, true, Prefs.SCOPE_COMIC, 2));

            // 小说：时间(1)新→旧；格式(2) epub 在 txt 之前
            File txtOld = writeSized(dir, "01.txt", 10, 1000L);
            File epubMid = writeSized(dir, "02.epub", 10, 2000L);
            File txtNew = writeSized(dir, "03.txt", 10, 3000L);
            eq("小说 时间序 第1→第2", epubMid.getAbsolutePath(), sibling(txtNew, true, Prefs.SCOPE_NOVEL, Prefs.NOVEL_SORT_TIME));
            eq("小说 时间序 第2→第3", txtOld.getAbsolutePath(), sibling(epubMid, true, Prefs.SCOPE_NOVEL, Prefs.NOVEL_SORT_TIME));
            // 格式序：02.epub -> 01.txt -> 03.txt
            eq("小说 格式序 第1→第2", txtOld.getAbsolutePath(), sibling(epubMid, true, Prefs.SCOPE_NOVEL, Prefs.NOVEL_SORT_FORMAT));
            eq("小说 格式序 第2→第3", txtNew.getAbsolutePath(), sibling(txtOld, true, Prefs.SCOPE_NOVEL, Prefs.NOVEL_SORT_FORMAT));
        } finally {
            rm(dir);
        }
    }

    /** 按「阅读」排序时的会话快照：顺序推进、跳过失效项、到末尾停止不回头 */
    static void testReadOrderSnapshot() throws Exception {
        File dir = mkTempDir();
        try {
            File f1 = writeSized(dir, "first.pdf", 10, 1000L);
            File f2 = writeSized(dir, "second.pdf", 10, 2000L);
            File f3 = writeSized(dir, "third.pdf", 10, 3000L);
            List<String> snapshot = java.util.Arrays.asList(
                    f3.getAbsolutePath(), f1.getAbsolutePath(), f2.getAbsolutePath());
            File n1 = Util.siblingFromSnapshot(snapshot, f3.getAbsolutePath(), true, f -> true);
            File n2 = Util.siblingFromSnapshot(snapshot, f1.getAbsolutePath(), true, f -> true);
            File n3 = Util.siblingFromSnapshot(snapshot, f2.getAbsolutePath(), true, f -> true);
            eq("快照顺序 第1→第2", f1.getAbsolutePath(), n1 == null ? null : n1.getAbsolutePath());
            eq("快照顺序 第2→第3", f2.getAbsolutePath(), n2 == null ? null : n2.getAbsolutePath());
            eq("快照顺序 末本不回绕", null, n3 == null ? null : n3.getAbsolutePath());
            // 中间项被排除时自动跳过
            File skipped = Util.siblingFromSnapshot(snapshot, f3.getAbsolutePath(), true,
                    f -> !f.getAbsolutePath().equals(f1.getAbsolutePath()));
            eq("快照跳过被排除项", f2.getAbsolutePath(), skipped == null ? null : skipped.getAbsolutePath());
        } finally {
            rm(dir);
        }
    }

    /** 视频排序比较：名称 / 时间 / 格式 / 大小 均与书库一致 */
    static void testVideoSortOrder() {
        // 名称序：2.mp4 < 10.mkv
        eq("视频 名称自然序", "true", String.valueOf(
                VideoDirectory.compareVideos("2.mp4", 100, 10, "10.mkv", 200, 20, 0) < 0));
        // 时间序（新→旧）：modified=300 在 modified=100 前
        eq("视频 时间新到旧", "true", String.valueOf(
                VideoDirectory.compareVideos("b.mp4", 300, 10, "a.mp4", 100, 99, 1) < 0));
        // 格式序：mkv 在 mp4 前
        eq("视频 格式分组", "true", String.valueOf(
                VideoDirectory.compareVideos("z.mkv", 100, 10, "a.mp4", 300, 99, 2) < 0));
        // 大小序（大→小）：bytes=500 在 bytes=100 前，同大小按自然序
        eq("视频 大小大到小", "true", String.valueOf(
                VideoDirectory.compareVideos("z.mp4", 100, 500, "a.mp4", 300, 100, 3) < 0));
        eq("视频 同大小按名称自然序", "true", String.valueOf(
                VideoDirectory.compareVideos("2.mp4", 100, 500, "10.mp4", 300, 500, 3) < 0));
    }

    static String sibling(File cur, boolean forward, int scope, int sortMode) {
        File f = Util.siblingBook(cur.getAbsolutePath(), forward, scope, sortMode, file -> true);
        return f == null ? null : f.getAbsolutePath();
    }

    static File writeSized(File dir, String name, int bytes, long modified) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(new byte[bytes]);
        }
        f.setLastModified(modified);
        return f;
    }

    // ==================== 工具 ====================

    static String next(String path) {
        File f = Util.siblingPdf(path, true);
        return f == null ? null : f.getAbsolutePath();
    }

    static String prev(String path) {
        File f = Util.siblingPdf(path, false);
        return f == null ? null : f.getAbsolutePath();
    }

    static void eq(String name, Object expect, Object actual) {
        // 路径比较要先归一化（不同平台的分隔符/大小写）
        String e = expect == null ? null : new File((String) expect).getAbsolutePath();
        String a = actual == null ? null : new File((String) actual).getAbsolutePath();
        boolean ok = (e == null) ? (a == null) : e.equals(a);
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
            System.out.println("      期望: " + e);
            System.out.println("      实际: " + a);
        }
    }

    static File mkTempDir() throws Exception {
        return Files.createTempDirectory("nextvol").toFile();
    }

    static void make(File dir, String name) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(new byte[]{'%', 'P', 'D', 'F', '-', '1', '.', '4'});
        }
    }

    static void rm(File dir) {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) {
            if (f.isDirectory()) rm(f);
            else f.delete();
        }
        dir.delete();
    }
}
