package com.rita.pdftool;

/**
 * 列表行无障碍描述的整句拼装（1.24.18）。
 *
 * <h3>为什么值得单独测</h3>
 * TalkBack 念错的时候界面看起来完全正常 —— 只有真正依赖它的人会碰到，
 * 写代码的人永远看不见。拼句规则、「✓」与「·」的替换、多选态是否念出
 * 「已选中」，全是纯字符串逻辑，在 PC 上几毫秒跑完，没有任何理由不守。
 *
 * <h3>被测的是生产代码</h3>
 * 直接调 {@link Util#rowDesc} 与 {@link Util#speakable}，不是复制一份规则。
 * 三个书架（PDF / 漫画 / 小说）的列表行都调这一处，所以这里红了就是三处一起红。
 *
 * <h3>PC 上验不了的一条（靠 code review 守）</h3>
 * 子控件必须标 {@code IMPORTANT_FOR_ACCESSIBILITY_NO}，否则 TalkBack 会把
 * 封面、书名、副标题逐个念一遍，整行描述形同虚设。那是 Android API，
 * 只能在真机上观察；本测试只负责句子的内容。
 *
 * <h3>怎么跑</h3>
 * <pre>
 *   bash tools/a11y_test/run.sh
 * </pre>
 */
public class A11yTextTest {

    private static int pass = 0, fail = 0;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail == null || detail.isEmpty() ? "" : "   " + detail));
        if (ok) pass++; else fail++;
    }

    private static void checkEq(String name, String expect, String got) {
        boolean ok = expect.equals(got);
        check(name, ok, ok ? "" : "期望「" + expect + "」实际「" + got + "」");
    }

    /** 缩写：把「书名 + 副标题 + 选中态」的拼装写短一点。 */
    private static String rowDesc(String path, CharSequence sub, boolean checked,
                                  boolean selecting) {
        return Util.rowDesc(Util.displayName(path), sub, checked, selecting);
    }

    public static void main(String[] args) {
        // ===== 1. 符号抹除 =====
        System.out.println("--- 1. speakable：符号与空白 ---");
        checkEq("已读的对勾被去掉", "53.6 KB 已读", Util.speakable("53.6 KB ✓ 已读"));
        checkEq("中点换成逗号", "PDF，63.8 KB", Util.speakable("PDF · 63.8 KB"));
        checkEq("中点两侧空格被抹平", "63.8 KB，2026-11-20",
                Util.speakable("63.8 KB · 2026-11-20"));
        checkEq("竖线换逗号", "已读，第 3 页", Util.speakable("已读 | 第 3 页"));
        checkEq("全角竖线换逗号", "已读，第 3 页", Util.speakable("已读 ｜ 第 3 页"));
        checkEq("连续分隔符并成一个逗号", "A，B", Util.speakable("A · | B"));
        checkEq("首尾逗号被去掉", "A，B", Util.speakable("· A · B ·"));
        checkEq("多余空白并成一个", "A B", Util.speakable("A    B"));
        checkEq("null 给空串", "", Util.speakable(null));
        checkEq("空串保持空串", "", Util.speakable(""));
        // 真机实测的那两种副标题（API 37 上取的实际文本），必须原样对得上
        checkEq("真机：在读进度",
                "63.8 KB，2026-11-20 08:54，读至 67%",
                Util.speakable("63.8 KB · 2026-11-20 08:54 · 读至 67%"));
        checkEq("真机：已读",
                "53.6 KB，2026-11-20 08:54，已读",
                Util.speakable("53.6 KB · 2026-11-20 08:54 · ✓ 已读"));

        // ===== 2. 整行拼句 =====
        System.out.println("--- 2. 整句拼装（书名 + 副标题 + 选中态）---");
        checkEq("非多选态：书名 + 副标题",
                "01-阅读器入门.pdf，63.8 KB，已读",
                rowDesc("/x/01-阅读器入门.pdf", "63.8 KB · ✓ 已读", false, false));
        checkEq("多选态已选中",
                "01-阅读器入门.pdf，63.8 KB，已读，已选中",
                rowDesc("/x/01-阅读器入门.pdf", "63.8 KB · ✓ 已读", true, true));
        checkEq("多选态未选中",
                "01-阅读器入门.pdf，63.8 KB，已读，未选中",
                rowDesc("/x/01-阅读器入门.pdf", "63.8 KB · ✓ 已读", false, true));
        checkEq("副标题为 null 时只剩书名",
                "01-阅读器入门.pdf",
                rowDesc("/x/01-阅读器入门.pdf", null, false, false));
        checkEq("副标题为空白时也只剩书名",
                "01-阅读器入门.pdf",
                rowDesc("/x/01-阅读器入门.pdf", "   ", false, false));
        checkEq("副标题只有符号时不留孤零零的逗号",
                "01-阅读器入门.pdf",
                rowDesc("/x/01-阅读器入门.pdf", "✓", false, false));

        // ===== 3. 不该被改坏的地方 =====
        System.out.println("--- 3. 不动的内容 ---");
        checkEq("书名里有数字不被改写", "第10话.cbz，12.4 MB",
                Util.speakable("第10话.cbz，12.4 MB"));
        checkEq("进度百分比保持", "读至 100%", Util.speakable("读至 100%"));
        checkEq("英文与中文混排", "PDF，3 页", Util.speakable("PDF · 3 页"));
        String weak = rowDesc("/x/弱点 1-5話.pdf", null, false, false);
        check("书名原样进入描述", "弱点 1-5話.pdf".equals(weak), weak);

        System.out.println();
        System.out.println("=== 汇总: PASS=" + pass + "  FAIL=" + fail + " ===");
        if (fail > 0) System.exit(1);
    }
}