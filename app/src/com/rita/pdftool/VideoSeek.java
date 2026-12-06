package com.rita.pdftool;

/** 寻帧落地判定与采样节奏，避免关键帧快寻时进度条被旧阈值长时间冻结。 */
final class VideoSeek {
    static final int SETTLE_WINDOW_MS = 600;
    static final int MIN_JUMP_MS = 1500;
    static final int MIN_DEPART_MS = 1000;
    static final long SEEK_TIMEOUT_MS = 1200;
    static final long SEEK_POLL_MS = 80;
    static final long NORMAL_POLL_MS = 180;

    private VideoSeek() { }

    /**
     * 判断无显式 SeekComplete 回调的引擎（如 LibVLC）在快速关键帧寻帧后是否已落地。
     */
    static boolean settled(int from, int target, int current, long nowMs, long deadlineMs) {
        if (target < 0) return true;
        if (nowMs >= deadlineMs) return true;
        long distToTarget = Math.abs((long) current - target);
        if (distToTarget <= SETTLE_WINDOW_MS) return true;
        if (from >= 0) {
            long jumpSpan = Math.abs((long) target - from);
            long distToFrom = Math.abs((long) current - from);
            if (jumpSpan >= MIN_JUMP_MS && distToFrom >= MIN_DEPART_MS && distToTarget < distToFrom) {
                return true;
            }
        }
        return false;
    }

    static long pollDelayMs(boolean ready, boolean seeking) {
        return !ready || seeking ? SEEK_POLL_MS : NORMAL_POLL_MS;
    }
}
