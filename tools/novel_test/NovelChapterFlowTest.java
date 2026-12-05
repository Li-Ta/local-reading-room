package com.rita.pdftool;

final class NovelChapterFlowTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("  ✓ " + message);
    }

    public static void main(String[] args) {
        float[] heights = {360, 60, 72, 48, 62, 500, 46, 48};
        NovelChapterFlow.Heights h = i -> heights[i];
        NovelChapterFlow.Position p = NovelChapterFlow.move(0, 350, 157, heights.length, 320, 20, 8, h);
        check(p.chapter == 2 && p.y == 47 && !p.end, "大位移穿过多个短章后保留剩余滚动量");
        NovelChapterFlow.Position back = NovelChapterFlow.move(p.chapter, p.y, -157, heights.length, 320, 20, 8, h);
        check(back.chapter == 0 && back.y == 350, "回滑可连续跨回上一章");
        NovelChapterFlow.Position step = NovelChapterFlow.move(0, 350, 80, heights.length, 320, 20, 8, h);
        step = NovelChapterFlow.move(step.chapter, step.y, 77, heights.length, 320, 20, 8, h);
        check(step.chapter == p.chapter && step.y == p.y, "惯性逐帧推进与一次推进的章位置相同");
        NovelChapterFlow.Position end = NovelChapterFlow.move(5, 0, 1000, heights.length, 320, 20, 8, h);
        check(end.chapter == 7 && end.end && end.y == -264, "末章短于视口时托住上文，不追加空白屏");
        NovelChapterFlow.Position endBack = NovelChapterFlow.move(end.chapter, end.y, -1, heights.length, 320, 20, 8, h);
        check(!endBack.end && endBack.chapter == 5 && endBack.y == 321, "短末章向回滑不发生画面跳动");
        check(NovelChapterFlow.showsBookEnd(end.chapter, end.y, heights.length, 320, 20, h),
                "顶到底部时视口包含全书末尾");
        check(NovelChapterFlow.showsBookEnd(endBack.chapter, endBack.y, heights.length, 320, 20, h),
                "短末章停在尾部留白内（未顶死）仍已看见全书末尾");
        check(NovelChapterFlow.showsBookEnd(5, 314, heights.length, 320, 20, h),
                "末行刚好全部露出即算看见全书末尾");
        check(!NovelChapterFlow.showsBookEnd(5, 310, heights.length, 320, 20, h),
                "末章仍有正文在视口外时不算看见全书末尾");
        check(!NovelChapterFlow.showsBookEnd(0, 0, heights.length, 320, 20, h),
                "正文靠前位置不算看见全书末尾");
        NovelChapterFlow.Position tiny = NovelChapterFlow.move(0, 0, 30, 3, 320, 20, 8, i -> 40f);
        check(tiny.chapter == 2 && tiny.y == -120 && tiny.end, "全书不到一屏也不会滚出章首之前的空白");
        check(NovelChapterFlow.showsBookEnd(0, 0, 3, 320, 20, i -> 40f), "全书不到一屏时首屏即可看见末尾");

        NovelChapterFlow.Position tinyBack = NovelChapterFlow.move(tiny.chapter, tiny.y, -3, 3, 320, 20, 8, i -> 40f);
        check(tinyBack.chapter == 2 && tinyBack.y == -120 && tinyBack.end,
                "不到一屏的书在末尾向回划不改变位置或完成状态");

        String text = "一二三四五六七八九十甲乙丙丁戊己庚辛";
        NovelPagerLayout.Result layout = NovelPagerLayout.paginate(text, 30, 40, 10, 0, 0, 15,
                (line, size) -> line.length() * size);
        check(layout.pages.get(0).lineLast == 1 && layout.pages.get(1).lineFirst == 2,
                "左右翻页首屏为章标题留位，后续页完整保留正文行");
        check(layout.lineAtChar(7) == 2, "切换模式可由字符锚点找回正文行");
    }
}
