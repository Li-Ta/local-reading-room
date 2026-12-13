package com.rita.pdftool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** No provider or real media is available in these desktop tests. */
final class VideoFileInfo {
    static long size(android.content.Context context, android.net.Uri uri) {
        throw new AssertionError("Unexpected media query");
    }
}

public final class VideoBackupTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        Map<String, VideoBackup.Record> records = new LinkedHashMap<>();
        for (int i = 1; i <= 2001; i++) {
            VideoBackup.add(records, new VideoBackup.Record(i + ".mp4", "/" + i + ".mp4",
                    0, 600000, false, true, false));
            if (i >= 1999) require(records.size() == i, "truncated at " + i);
        }
        VideoBackup.Record finished = new VideoBackup.Record("A.mp4", "/A.mp4", 0, 600000, false, true, true);
        VideoBackup.Record live = new VideoBackup.Record("A.mp4", "/A.mp4", 300000, 600000, true, false, false);
        VideoBackup.add(records, finished);
        VideoBackup.add(records, live);
        require(records.size() == 2002, "duplicate key and overflow");
        for (VideoBackup.Record merged : Arrays.asList(records.get(live.key()), live.merge(finished),
                live.withPending(finished))) {
            require(merged.position == 300000 && !merged.finished, "rewatch progress lost");
            require(merged.favorite && merged.recent, "merged membership lost");
        }
        require(finished.withPending(live).finished, "local completion lost");
        VideoBackup.Record stale = new VideoBackup.Record("A.mp4", "/A.mp4", 500000, 600000, true, false, false);
        require(live.withPending(stale).position == 300000, "stale pending progress replaced local rewatch");

        VideoHistory.Entry b = new VideoHistory.Entry(null, "B", 20000, 60000, false);
        VideoHistory.Entry a = new VideoHistory.Entry(null, "A", 10000, 60000, false);
        List<VideoHistory.Entry> recent = new ArrayList<>();
        VideoHistory.putRestored(recent, null, b);
        VideoHistory.putRestored(recent, null, a);
        require(new VideoHistorySnapshot(recent).resume == b, "restored episodes reversed");
        VideoHistory.Entry updated = new VideoHistory.Entry(null, "B", 35000, 60000, false);
        VideoHistory.putRestored(recent, b, updated);
        require(recent.equals(Arrays.asList(updated, a)), "changed a local row's order");
        require(!VideoFormats.accepts("song.mp3", "audio/mpeg"), "audio recognized as video");
        require(VideoFormats.accepts("movie.mkv", "application/octet-stream"), "generic provider MIME lost");
        System.out.println("VideoBackupTest passed");
    }
}
