import com.rita.pdftool.Util;

import java.io.File;

/**
 * 路径规范化（1.14.17）。
 *
 * <p>为什么测：书架的按书进度键是**路径字符串的 SHA-256**，
 * `/sdcard/Download/x.pdf` 和 `/storage/emulated/0/Download/x.pdf`
 * 是同一个文件却是两个键 —— 实测会写出两条同名记录（一条「读至 1%」、
 * 一条「已读」）。规范化只在「打开一本书」时做一次，所以它必须
 * **不抛异常、不把 null 变成空串、失败时原样返回**。
 *
 * <p>断言刻意都做成「平台无关」的：Windows 上 canonical 是 `D:\...`，
 * Android 上是 `/...`，所以只比语义（还有没有 `..`、null 是否还是 null）。
 */
public class CanonicalPathTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        testNullAndEmpty();
        testDotDot();
        testMissingFile();
        testStable();
        testRealFile();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /** null / 空串必须原样返回，绝不能变成 "null" 或当前目录 */
    static void testNullAndEmpty() {
        check("null 原样返回", Util.canonicalPath(null) == null);
        check("空串原样返回", "".equals(Util.canonicalPath("")));
    }

    /** `a/../a/f` 要被拆平 —— 这是「同文件两种写法」最典型的一种 */
    static void testDotDot() {
        String p = Util.canonicalPath("some/dir/../dir/file.pdf");
        check("结果里不再有 ..", !p.contains(".."));
        check("结果里保留 dir/file.pdf", p.contains("dir" + File.separator + "file.pdf")
                || p.contains("dir/file.pdf"));
    }

    /** 文件不存在也不能抛异常（书被删掉、路径打错都会走到这里） */
    static void testMissingFile() {
        String p = null;
        boolean threw = false;
        try {
            p = Util.canonicalPath("/definitely/not/here/nope.pdf");
        } catch (Throwable t) {
            threw = true;
        }
        check("不存在的路径不抛异常", !threw);
        check("不存在的路径返回非空", p != null && !p.isEmpty());
    }

    /** 同一个输入连续两次结果必须一致，否则去重会随机失效 */
    static void testStable() {
        String a = Util.canonicalPath("x/./y/../y/z.pdf");
        String b = Util.canonicalPath("x/./y/../y/z.pdf");
        check("同一输入两次结果一致", a == null ? b == null : a.equals(b));
    }

    /** 真实文件：规范化后必须仍然指向同一个文件 */
    static void testRealFile() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "canon-test-" + System.nanoTime());
        File sub = new File(dir, "sub");
        if (!sub.mkdirs()) { check("临时目录建不出来，跳过", true); return; }
        File f = new File(sub, "a.pdf");
        if (!f.createNewFile()) { check("临时文件建不出来，跳过", true); return; }
        String weird = new File(dir, "sub/../sub/a.pdf").getPath();
        String canon = Util.canonicalPath(weird);
        check("真实文件规范化后仍存在", new File(canon).isFile());
        check("真实文件规范化后等于 getCanonicalPath",
                canon.equals(f.getCanonicalPath()));
        // 清理
        f.delete();
        sub.delete();
        dir.delete();
    }

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  ✓ " + name); }
        else { failed++; System.out.println("  ✗ " + name); }
    }
}
