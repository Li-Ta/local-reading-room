import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 「读完」判定与百分比的一致性（1.14.13）。
 *
 * <p>1.14.13 修的真 bug：{@code percent()} 与 {@code finished()} 各算各的，
 * 于是 2153 页的书停在第 2151 页会显示 100%，却进不了「已读」——
 * 用户看到「100%」和「已读 0」并存，当然认为坏了。
 *
 * <p>同时锁住「末页容差」的边界：末页比屏幕短时视口顶部到不了末页，
 * 老记录会停在倒数第 2~3 页，需要按页数给 1~3 页容差；但短文档
 * （20 页以下）不能放宽，否则一打开就误判已读。
 *
 * <p>直接测生产类 {@code Prefs.Progress}（不是复制一份逻辑）。它的构造器
 * 是包级可见，测试在默认包，所以走反射。
 */
public class ProgressTest {

    static int passed = 0;
    static int failed = 0;

    static Class<?> cls;
    static Constructor<?> ctor;
    static Method finished;
    static Method percent;
    static Method label;

    public static void main(String[] args) throws Exception {
        cls = Class.forName("com.rita.pdftool.Prefs$Progress");
        ctor = cls.getDeclaredConstructor(int.class, int.class);
        ctor.setAccessible(true);
        finished = cls.getDeclaredMethod("finished");
        finished.setAccessible(true);
        percent = cls.getDeclaredMethod("percent");
        percent.setAccessible(true);
        label = cls.getDeclaredMethod("label");
        label.setAccessible(true);

        testFinishedWithTolerance();
        testShortDocNotRelaxed();
        testPercentNeverShows100UnlessFinished();
        testUnknownTotal();
        testLabel();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /** 长文档：末页短导致的「停在倒数第 2~3 页」要算读完 */
    static void testFinishedWithTolerance() throws Exception {
        // 实测的两条老记录（升级前就存在的）
        check("161 页停在第 160 页（page 159）算读完", isFinished(159, 161));
        check("2153 页停在第 2151 页（page 2150）算读完", isFinished(2150, 2153));

        // 100 / 200 页档的容差边界
        check("100 页停在第 99 页（page 98）算读完", isFinished(98, 100));
        check("100 页停在第 98 页（page 97）不算", !isFinished(97, 100));
        check("200 页末页容差 2 页：197 算读完", isFinished(197, 200));
        check("200 页末页容差 2 页：196 不算", !isFinished(196, 200));
        check("1000 页容差封顶 3 页：996 算读完", isFinished(996, 1000));
        check("1000 页容差封顶 3 页：995 不算", !isFinished(995, 1000));

        // 正常位置不该被宽容
        check("1904 页读到 753 页不算", !isFinished(753, 1904));
        check("85 页读到 24 页不算", !isFinished(24, 85));
    }

    /** 短文档：一屏能看两三页，放宽会一打开就误判 */
    static void testShortDocNotRelaxed() throws Exception {
        check("3 页读到末页算读完", isFinished(2, 3));
        check("3 页停在第 2 页不算", !isFinished(1, 3));
        check("12 页第 10 页不算（不放宽）", !isFinished(10, 12));
        check("12 页第 11 页算读完", isFinished(11, 12));

        // 20 页是放宽门槛：19 页不放宽、20 页放 1 页
        check("19 页第 18 页算读完（末页）", isFinished(18, 19));
        check("19 页第 17 页不算（不放宽）", !isFinished(17, 19));
        check("20 页第 18 页算读完（放宽 1 页）", isFinished(18, 20));
        check("20 页第 17 页不算", !isFinished(17, 20));
    }

    /**
     * 核心不变量：**显示 100% 就一定是已读**。
     *
     * <p>这条比单个用例更重要——它是用户视角的「不自相矛盾」。
     * 反过来（已读但显示 99%）也不允许，一并锁住。
     */
    static void testPercentNeverShows100UnlessFinished() throws Exception {
        int violations = 0;
        for (int total = 1; total <= 400; total += 7) {
            for (int page = 0; page < total; page++) {
                boolean fin = isFinished(page, total);
                int pct = getPercent(page, total);
                if (pct == 100 && !fin) violations++;
                if (fin && pct != 100) violations++;
                if (pct < 0 || pct > 100) violations++;
            }
        }
        check("page/total 组合里 100% 与已读完全等价（0 违例）", violations == 0);

        // 具体那两条老记录
        check("161 页 page 159 显示 100%", getPercent(159, 161) == 100);
        check("2153 页 page 2150 显示 100%", getPercent(2150, 2153) == 100);
        check("1904 页 page 753 显示 40%", getPercent(753, 1904) == 40);
        check("85 页 page 24 显示 29%", getPercent(24, 85) == 29);
        check("12 页 page 10 显示 92%（不判已读就不给 100）", getPercent(10, 12) == 92);
    }

    /** 总页数未知：不能算已读，百分比返回 -1 交给调用方显示页码 */
    static void testUnknownTotal() throws Exception {
        check("total=0 不算已读", !isFinished(0, 0));
        check("total=0 百分比 -1", getPercent(0, 0) == -1);
        check("total=0 但 page>0 也不算已读", !isFinished(5, 0));
    }

    /**
     * 列表文案（1.21.4）：漫画列表靠这一行把「读到多少」显示出来。
     *
     * <p>三种形态必须都能出：没读过→null（调用方据此藏整行）、
     * 在读→百分比、读完→✓ 已读；老记录只有页码时退回「读到第 N 页」。
     */
    static void testLabel() throws Exception {
        check("没读过返回 null", getLabel(0, 0) == null);
        check("第 1 页 / 共 100 页 = 读至 1%", "读至 1%".equals(getLabel(0, 100)));
        check("第 63 页 / 共 100 页 = 读至 63%", "读至 63%".equals(getLabel(62, 100)));
        check("读完显示 ✓ 已读", "✓ 已读".equals(getLabel(99, 100)));
        check("末页容差内的也显示 ✓ 已读", "✓ 已读".equals(getLabel(98, 100)));
        check("只剩页码的老记录 = 读到第 6 页", "读到第 6 页".equals(getLabel(5, 0)));
        // 文案与百分比不许各说各话：显示 100% 的场合必须显示「已读」
        int mismatch = 0;
        for (int total = 1; total <= 300; total += 11) {
            for (int page = 0; page < total; page++) {
                String s = getLabel(page, total);
                if (s == null) mismatch++;
                else if (s.equals("✓ 已读") != (getPercent(page, total) == 100)) mismatch++;
            }
        }
        check("label 与 percent 在 100% / 已读上完全一致（0 违例）", mismatch == 0);
    }

    // ---------- 反射小工具 ----------

    static boolean isFinished(int page, int total) throws Exception {
        Object p = ctor.newInstance(page, total);
        return (Boolean) finished.invoke(p);
    }

    static int getPercent(int page, int total) throws Exception {
        Object p = ctor.newInstance(page, total);
        return (Integer) percent.invoke(p);
    }

    static String getLabel(int page, int total) throws Exception {
        Object p = ctor.newInstance(page, total);
        return (String) label.invoke(p);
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
