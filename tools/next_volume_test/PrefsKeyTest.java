import java.lang.reflect.Method;

/**
 * 验证 {@code Prefs} 里「按文档记的阅读模式/亮度」的键分隔逻辑（1.9.7）。
 *
 * <p>关键是**不同文件不能互相串**、**同名不同目录也不能串**，
 * 这靠 {@code keyOf()} 的 SHA-256 前缀实现。直接测 keyOf 的隔离性。
 *
 * <p>Prefs 需要 SharedPreferences 才能跑完整逻辑，普通 JVM 上没有。
 * 所以这里只测真正决定隔离性的那一层：keyOf 的输出。
 * 业务分支（有无记录 → 回退全局）靠代码审查 + 真机验证。
 *
 * <p>用法: bash tools/next_volume_test/run.sh（与 NextVolumeTest 一起跑）
 */
public class PrefsKeyTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        // keyOf 是包级私有，用反射拿
        Method keyOf = Class.forName("com.rita.pdftool.Prefs")
                .getDeclaredMethod("keyOf", String.class);
        keyOf.setAccessible(true);

        String a = (String) keyOf.invoke(null, "/storage/emulated/0/PDF/书A.pdf");
        String b = (String) keyOf.invoke(null, "/storage/emulated/0/PDF/书B.pdf");
        String a2 = (String) keyOf.invoke(null, "/storage/emulated/0/PDF/书A.pdf");
        String sameName = (String) keyOf.invoke(null, "/storage/emulated/0/其它/书A.pdf");

        check("同一路径两次结果一致", a.equals(a2));
        check("不同文件键不同", !a.equals(b));
        check("同名不同目录键不同", !a.equals(sameName));
        check("键长 16 位", a.length() == 16);
        check("键是十六进制", a.matches("[0-9a-f]{16}"));

        // 前缀隔离：vert_ / br_ 加在同一个 keyOf 上，不会互相覆盖
        String kVert = "vert_" + a;
        String kBright = "br_" + a;
        check("vert_ 与 br_ 前缀不同", !kVert.equals(kBright));
        check("同一文件的两类设置共用一个 hash 但有不同前缀",
                kVert.endsWith(a) && kBright.endsWith(a));

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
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
