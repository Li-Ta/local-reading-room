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
