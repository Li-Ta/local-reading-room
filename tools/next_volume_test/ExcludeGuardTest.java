import com.rita.pdftool.Util;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 「排除这个目录会不会把书库排空」的判据（1.14.18）。
 *
 * <p>为什么单独测：这条判据决定**要不要弹确认框**。判松了（该弹没弹），
 * 用户长按一下就清空整个书库 —— 真机踩过，110 本瞬间全没；
 * 判紧了（不该弹却弹），每次排个小目录都要多点一次。
 *
 * <p>⚠️ 第一版用的是「总数 - 分组统计的本数」，真机上**漏弹了**：
 * 分组口径和统计口径不一致时那个减法会静默失效。现在直接数「不在这个
 * 目录下的文件」，本测试重点锁两件事：
 * <ol>
 *   <li>前缀不能误判：排除 `/a` 不能把 `/ab/x.pdf` 算成「在 /a 里面」；</li>
 *   <li>空库、部分排除都不能弹框。</li>
 * </ol>
 */
public class ExcludeGuardTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        testPrefixCollision();
        testPartialNoWarn();
        testWholeLibraryWarns();
        testEmptyLibraryNoWarn();
        testCountOutside();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /** 前缀误判是这类路径比较最经典的坑 */
    static void testPrefixCollision() {
        List<File> files = new ArrayList<>();
        files.add(new File("/lib/a/1.pdf"));
        files.add(new File("/lib/ab/2.pdf"));      // 名字以 a 开头，但不在 /lib/a 下
        check("排 /lib/a 不能把 /lib/ab 算进去", !Util.excludesAll(files, "/lib/a"));
        check("排 /lib/a 后还剩 1 本", Util.countOutside(files, "/lib/a") == 1);
    }

    /** 只排掉一部分：不该打扰用户 */
    static void testPartialNoWarn() {
        List<File> files = new ArrayList<>();
        for (int i = 0; i < 24; i++) files.add(new File("/lib/弱点/" + i + ".pdf"));
        for (int i = 0; i < 104; i++) files.add(new File("/lib/美丽新世界/" + i + ".pdf"));
        check("110 本里排掉 24 本 → 不弹确认", !Util.excludesAll(files, "/lib/弱点"));
        check("110 本里排掉 104 本 → 不弹确认", !Util.excludesAll(files, "/lib/美丽新世界"));
    }

    /** 整库都在这个目录里：必须拦一道 */
    static void testWholeLibraryWarns() {
        List<File> files = new ArrayList<>();
        for (int i = 0; i < 7; i++) files.add(new File("/lib/PDF/" + i + ".pdf"));
        check("7 本全在 /lib/PDF → 弹确认", Util.excludesAll(files, "/lib/PDF"));

        List<File> one = new ArrayList<>();
        one.add(new File("/lib/PDF/0.pdf"));
        check("只剩 1 本时排掉它 → 弹确认", Util.excludesAll(one, "/lib/PDF"));
    }

    /** 本来就没书：不该说「会被你清空」 */
    static void testEmptyLibraryNoWarn() {
        check("空列表 → 不弹确认", !Util.excludesAll(new ArrayList<File>(), "/lib/PDF"));
        check("null 列表 → 不弹确认", !Util.excludesAll(null, "/lib/PDF"));
    }

    /** 目录路径带不带尾斜杠，结果必须一致 */
    static void testCountOutside() {
        List<File> files = new ArrayList<>();
        files.add(new File("/lib/a/1.pdf"));
        files.add(new File("/lib/a/deep/2.pdf"));
        check("带尾斜杠/不带尾斜杠结果一致",
                Util.countOutside(files, "/lib/a") == Util.countOutside(files, "/lib/a/"));
        check("两层都在 /lib/a 下 → 剩下 0 本", Util.countOutside(files, "/lib/a") == 0);
        check("空目录路径 → 全部算「在外面」", Util.countOutside(files, "") == 2);
    }

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  ✓ " + name); }
        else { failed++; System.out.println("  ✗ " + name); }
    }
}
