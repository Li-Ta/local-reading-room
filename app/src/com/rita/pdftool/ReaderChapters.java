package com.rita.pdftool;

import java.util.Map;
import java.util.TreeMap;

/** Page-to-chapter lookup for an outline whose entries need not be in page order. */
final class ReaderChapters {
    private final TreeMap<Integer, Chapter> starts = new TreeMap<>();

    void add(int page, int depth, String title, int total) {
        if (page < 0 || page >= total || title == null) return;
        title = title.trim().replaceAll("\\s+", " ");
        if (title.isEmpty() || "(无标题)".equals(title)) return;
        Chapter old = starts.get(page);
        // Prefer a subsection when its parent opens on the same page.
        if (old == null || depth > old.depth) starts.put(page, new Chapter(title, depth));
    }

    String location(int page, int total) {
        if (page < 0 || page >= total) return "";
        Map.Entry<Integer, Chapter> entry = starts.floorEntry(page);
        return entry == null ? "第 " + (page + 1) + " / " + total + " 页" : entry.getValue().title;
    }

    private static final class Chapter {
        final String title;
        final int depth;
        Chapter(String title, int depth) { this.title = title; this.depth = depth; }
    }
}
