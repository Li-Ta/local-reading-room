package com.rita.pdftool;

/** Percentages are display estimates; only verified playback completion is 100%. */
final class VideoCompletion {
    private VideoCompletion() { }

    static int percent(int position, int duration, boolean finished) {
        if (finished) return 100;
        return duration <= 0 ? -1 : (int) Math.min(99L, 100L * Math.max(0, position) / duration);
    }

    static boolean reachedEnd(int duration, int lastPlayingPosition) {
        return reachedEnd(duration, lastPlayingPosition, 1f);
    }

    static boolean reachedEnd(int duration, int lastPlayingPosition, float rate) {
        if (lastPlayingPosition <= 0) return false;
        // Without a duration, a decoder end event after observed playback is the available evidence.
        if (duration <= 0) return true;
        // Decoder clocks are sampled every 180 ms and advance faster under 2x/3x playback.
        int baseTolerance = Math.max(450, Math.min(1500, duration / 10));
        int speedTolerance = Math.round(Math.max(1f, rate) * 600f);
        int tolerance = Math.min(Math.max(baseTolerance, speedTolerance), Math.max(baseTolerance, duration / 2));
        return lastPlayingPosition >= duration - tolerance;
    }
}
