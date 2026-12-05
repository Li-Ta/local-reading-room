package com.rita.pdftool;

import java.util.List;

/** Shared by the three Recent pages so a filter never changes their totals or resume target. */
final class VideoHistorySnapshot {
    final List<VideoHistory.Entry> entries;
    final int[] counts = new int[ShelfSwipeOrder.RECENT_ALL + 1];
    final VideoHistory.Entry resume;

    VideoHistorySnapshot(List<VideoHistory.Entry> entries) {
        this.entries = entries;
        VideoHistory.Entry next = null;
        for (VideoHistory.Entry entry : entries) {
            counts[entry.finished ? ShelfSwipeOrder.FINISHED : ShelfSwipeOrder.READING]++;
            if (next == null && !entry.finished && entry.position > 0) next = entry;
        }
        counts[ShelfSwipeOrder.RECENT_ALL] = entries.size();
        resume = next;
    }

    static boolean matches(VideoHistory.Entry entry, int filter) {
        return filter == ShelfSwipeOrder.RECENT_ALL || (filter == ShelfSwipeOrder.FINISHED) == entry.finished;
    }

    String emptyMessage(int filter) {
        if (entries.isEmpty()) return "还没有观看记录\n打开本地视频或前往视频库观看";
        return filter == ShelfSwipeOrder.FINISHED ? "还没有看完的视频" : "还没有正在看的视频";
    }
}
