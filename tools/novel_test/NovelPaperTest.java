package com.rita.pdftool;

/** 固定主题在纯色背景下的正文与小号章名都必须清晰。 */
final class NovelPaperTest {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("  ✓ " + label);
    }

    public static void main(String[] args) {
        check(NovelPaper.fromKey(null) == NovelPaper.AUTO, "旧安装默认跟随应用");
        check(NovelPaper.fromKey("UNKNOWN") == NovelPaper.AUTO, "未知颜色键安全回退");
        for (NovelPaper paper : NovelPaper.values()) {
            check(NovelPaper.fromKey(paper.name()) == paper, paper.label + "保存后可以恢复");
            if (paper == NovelPaper.AUTO) continue;
            check((paper.background >>> 24) == 255, paper.label + "背景不透明");
            check(contrast(paper.background, paper.text) >= 7, paper.label + "正文对比度至少 7:1");
            check(contrast(paper.background, paper.secondary) >= 4.5, paper.label + "小号章名对比度至少 4.5:1");
            check(paper.dark == (luminance(paper.background) < luminance(paper.text)),
                    paper.label + "状态栏图标配色方向正确");
        }
    }

    private static double contrast(int a, int b) {
        double first = luminance(a), second = luminance(b);
        return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * linear((color >> 16) & 255)
                + 0.7152 * linear((color >> 8) & 255) + 0.0722 * linear(color & 255);
    }

    private static double linear(int channel) {
        double s = channel / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
