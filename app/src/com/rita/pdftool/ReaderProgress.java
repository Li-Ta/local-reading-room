package com.rita.pdftool;

/** The first and last horizontal pages are the two endpoints of the seek bar. */
final class ReaderProgress {
    private ReaderProgress() { }

    static int page(int value, int total) {
        if (total <= 1) return 0;
        return Math.round(Math.max(0, Math.min(1000, value)) / 1000f * (total - 1));
    }

    static int value(int page, float fraction, int total, boolean vertical) {
        if (total <= 1) return 0;
        float position = vertical ? (page + fraction) / total : page / (float) (total - 1);
        return Math.round(Math.max(0f, Math.min(1f, position)) * 1000);
    }
}
