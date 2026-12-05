package com.rita.pdftool;

/** 纵向画布以章为坐标块：滚动只换坐标原点，不丢弃还占着视口的章节。 */
final class NovelChapterFlow {
    interface Heights { float height(int chapter); }

    static final class Position {
        final int chapter;
        final float y;
        final boolean end;
        Position(int chapter, float y, boolean end) {
            this.chapter = chapter;
            this.y = y;
            this.end = end;
        }
    }

    private NovelChapterFlow() { }

    static float span(float height, float gap) { return Math.max(1f, height + gap); }

    /** y 是相对章首的视口顶部；全书末尾可为负，以继续画出屏幕上方的前几章。 */
    static Position move(int chapter, float y, float delta, int count, float viewport,
                         float gap, float tail, Heights heights) {
        y += delta;
        while (y < 0 && chapter > 0) y += span(heights.height(--chapter), gap);
        y = Math.max(0, y);
        while (chapter + 1 < count) {
            float span = span(heights.height(chapter), gap);
            if (y < span) break;
            y -= span;
            chapter++;
        }

        // 预览一直延伸到视口底，而不是写死「只画下一章」。
        int last = chapter;
        float start = 0;
        float height = heights.height(last);
        while (last + 1 < count && start + height < y + viewport) {
            start += span(height, gap);
            height = heights.height(++last);
        }
        if (last != count - 1) return new Position(chapter, y, false);

        float limit = start + height + tail - viewport;
        if (limit < 0) {
            float before = 0;
            for (int i = chapter - 1; i >= 0 && before < -limit; i--) before += span(heights.height(i), gap);
            limit = Math.max(limit, -before);
        }
        if (y > limit) y = limit;
        boolean end = y >= limit;
        if (end) return new Position(last, y - start, true);
        while (y < 0 && chapter > 0) y += span(heights.height(--chapter), gap);
        return new Position(chapter, Math.max(0, y), end);
    }

    /** 视口底部是否已经看见全书最后一行（含末章短于视口、尚未顶进尾部留白的情形）。 */
    static boolean showsBookEnd(int chapter, float y, int count, float viewport,
                                float gap, Heights heights) {
        if (count <= 0 || viewport <= 0f) return false;
        int index = Math.max(0, Math.min(chapter, count - 1));
        float offset = -y;
        while (index < count) {
            float h = heights.height(index);
            if (index == count - 1) return offset + h <= viewport + 1f;
            offset += span(h, gap);
            if (offset >= viewport + 1f) return false;
            index++;
        }
        return false;
    }
}
