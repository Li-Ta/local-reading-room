package com.rita.pdftool;

final class ReaderChromeTest {
    public static void main(String[] args) {
        ReaderChapters chapters = new ReaderChapters();
        equal("第 1 / 12 页", chapters.location(0, 12));
        chapters.add(8, 0, "后记", 12);
        chapters.add(2, 0, "第一章", 12);
        chapters.add(2, 1, "序\n 曲", 12);
        chapters.add(2, 0, "上一层", 12);
        chapters.add(5, 1, "第二节", 12);
        chapters.add(6, 0, "(无标题)", 12);
        chapters.add(7, 0, " \t ", 12);
        chapters.add(-1, 0, "外部链接", 12);
        chapters.add(12, 0, "越界", 12);
        equal("第 2 / 12 页", chapters.location(1, 12));
        equal("序 曲", chapters.location(4, 12));
        equal("第二节", chapters.location(7, 12));
        equal("后记", chapters.location(11, 12));
        equal("", chapters.location(12, 12));
        equal("第 1 / 1 页", new ReaderChapters().location(0, 1));

        equal(0, Prefs.NovelPosition.percentAt(0, 2, 0f, false));
        equal(12, Prefs.NovelPosition.percentAt(0, 2, .25f, false));
        equal(50, Prefs.NovelPosition.percentAt(1, 2, 0f, false));
        equal(99, Prefs.NovelPosition.percentAt(1, 2, .999f, false));
        equal(100, Prefs.NovelPosition.percentAt(1, 2, 1f, true));
        equal(-1, Prefs.NovelPosition.percentAt(0, 0, 0f, false));
        equal(new Prefs.NovelPosition(1, 3, 10, .3f, false).percent(),
                Prefs.NovelPosition.percentAt(1, 3, .3f, false));
        equal("全书 50%", new Prefs.NovelPosition(0, 2, 10, 1f, true).label());
        Prefs.NovelPosition done = new Prefs.NovelPosition(1, 2, 123, .93f, true, 2);
        equal("✓ 已读", done.label());
        Prefs.NovelPosition reading = done.withoutCompletion();
        equal(false, reading.finished);
        equal(done.character, reading.character);
        equal(done.illustration, reading.illustration);
        equal(done.chapterFraction, reading.chapterFraction);
        equal(99, VideoCompletion.percent(59_990, 60_000, false));
        equal(99, VideoCompletion.percent(60_000, 60_000, false));
        equal(100, VideoCompletion.percent(0, 60_000, true));
        equal(false, VideoCompletion.reachedEnd(60_000, 30_000));
        equal(false, VideoCompletion.reachedEnd(60_000, -1));
        equal(false, VideoCompletion.reachedEnd(0, 0));
        equal(true, VideoCompletion.reachedEnd(0, 15_000));
        equal(true, VideoCompletion.reachedEnd(60_000, 59_500));
        equal(true, VideoCompletion.reachedEnd(2_000, 1_810));
        System.out.println("ReaderChromeTest: PASS");
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
