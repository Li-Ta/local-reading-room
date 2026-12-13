import com.rita.pdftool.Util;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

/**
 * 1.10.1 修的「转场/并发」三处问题的回归测试。
 *
 * <p>能真跑的是 {@code Util.siblingPdf} 对缓存副本的排除逻辑
 * （纯 File 运算，不碰 Android）。另外两处（thumbs 在途作废、
 * copyToCache 原子写）依赖 Activity/Context，用源码断言做护栏。
 */
public class CacheCopyTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        testIsCacheCopyName();
        testExternalCopiesChain();
        testRealFilesStillChain();
        testSourceGuards();
        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /** copyToCache 的命名规则：doc_<16位hex>.pdf */
    static void testIsCacheCopyName() {
        check("标准副本名识别为 true",
                Util.isCacheCopyName("doc_0123456789abcdef.pdf"));
        check("大写 hex 也认", Util.isCacheCopyName("doc_0123456789ABCDEF.pdf"));
        check("普通文件名不认", !Util.isCacheCopyName("弱點 1-5話.pdf"));
        check("位数不对不认", !Util.isCacheCopyName("doc_0123456789abcde.pdf"));
        check("非 hex 字符不认", !Util.isCacheCopyName("doc_0123456789abcdeg.pdf"));
        check("前缀不对不认", !Util.isCacheCopyName("tmp_0123456789abcdef.pdf"));
        // 1.24.0：后缀从「只有 .pdf」放开到 pdf / txt / epub 三种。
        // 原断言写的是「.txt 不认」——那是小说页还没有外部打开路径时的事实，
        // 现在 .txt / .epub 正是小说副本的合法命名，必须认，
        // 否则这些副本既不会在退出时删、也躲得过冷启动清理。
        check(".txt 后缀认（1.24.0 小说副本）",
                Util.isCacheCopyName("doc_0123456789abcdef.txt"));
        check(".epub 后缀认（1.24.0 小说副本）",
                Util.isCacheCopyName("doc_0123456789abcdef.epub"));
        check("漫画文件选择器副本可识别", Util.isCacheCopyName("doc_0123456789abcdef.cbz"));
        check("别的后缀仍不认", !Util.isCacheCopyName("doc_0123456789abcdef.log"));
        check("null 安全", !Util.isCacheCopyName(null));
    }

    /** 只有私有缓存里的副本才需要排除；书库里的同名原件是正常书籍。 */
    static void testExternalCopiesChain() throws Exception {
        File dir = Files.createTempDirectory("library").toFile();
        try {
            make(dir, "doc_aaaaaaaaaaaaaaaa.pdf");
            make(dir, "doc_bbbbbbbbbbbbbbbb.pdf");
            File a = new File(dir, "doc_aaaaaaaaaaaaaaaa.pdf");
            File b = new File(dir, "doc_bbbbbbbbbbbbbbbb.pdf");
            check("外部同名原件可以接下一卷", b.equals(Util.siblingPdf(a.getAbsolutePath(), true)));
            check("外部同名原件可以接上一卷", a.equals(Util.siblingPdf(b.getAbsolutePath(), false)));
        } finally {
            rm(dir);
        }
    }

    /** 排除了副本之后，真实文件之间的正常接续不能受影响 */
    static void testRealFilesStillChain() throws Exception {
        File dir = Files.createTempDirectory("realchain").toFile();
        try {
            make(dir, "示例A 1-5話.pdf");
            make(dir, "示例A 6-11話.pdf");
            String a = new File(dir, "示例A 1-5話.pdf").getAbsolutePath();
            String b = new File(dir, "示例A 6-11話.pdf").getAbsolutePath();
            File next = Util.siblingPdf(a, true);
            check("真实文件仍能正常接续", next != null
                    && next.getAbsolutePath().equals(b));
        } finally {
            rm(dir);
        }
    }

    /** 另两处依赖 Android，用源码断言锁住关键写法 */
    static void testSourceGuards() throws Exception {
        // 1.14.20：对话框（含缩略图总览那段）搬到了 ReaderDialogs，
        // 所以「阅读页」这份源码要两处一起看 —— 断言本身不因搬家而失效。
        String act = readAll(findSource("PdfActivity.java"))
                + readAll(findSource("ReaderDialogs.java"));
        String util = readAll(findSource("Util.java"));

        // 断言只认「先快照、再比对」这个写法，不认接收者前缀：
        // 代码从 `path` 变成 `a.path`（搬家到 ReaderDialogs）不该让断言失效。
        check("thumbs 加载时捕获了发起时的 path",
                act.contains("final String openedFor = "));
        check("thumbs 回调里比对了 path",
                act.contains("!openedFor.equals("));
        check("换书时清掉 thumbsLoading",
                act.contains("thumbsLoading = false;"));

        check("copyToCache 先写 .tmp 再 rename",
                util.contains(".tmp") && util.contains("tmp.renameTo(dst)"));
        check("失败路径删的是 tmp 不是 dst",
                util.contains("deleteQuietly(tmp)"));
        check("siblingPdf 排除缓存副本",
                util.contains("Prefs.isTransientPath(f.getAbsolutePath())"));
        check("siblingPdf 对当前路径本身也判副本",
                util.contains("Prefs.isTransientPath(cur.getAbsolutePath())"));
    }

    // ==================== 工具 ====================

    static File findSource(String name) {
        File p = new File(".").getAbsoluteFile();
        for (int i = 0; i < 6 && p != null; i++) {
            File f = new File(p, "app/src/com/rita/pdftool/" + name);
            if (f.isFile()) return f;
            p = p.getParentFile();
        }
        throw new RuntimeException("找不到 " + name + "，请在项目根目录运行");
    }

    static String readAll(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    static void make(File dir, String name) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(new byte[]{'%', 'P', 'D', 'F', '-', '1', '.', '4'});
        }
    }

    static void rm(File dir) {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dir.delete();
    }

    static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }
}
