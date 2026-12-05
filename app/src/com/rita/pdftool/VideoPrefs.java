package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;

/** Video display and playback preferences, separate from watch history and grants. */
final class VideoPrefs {
    private final SharedPreferences prefs;

    VideoPrefs(Context context) {
        prefs = context.getSharedPreferences("video_shelf", Context.MODE_PRIVATE);
    }

    boolean thumbnails() { return prefs.getBoolean("thumbnails", true); }
    void setThumbnails(boolean value) { prefs.edit().putBoolean("thumbnails", value).apply(); }
    boolean resume() { return prefs.getBoolean("resume", true); }
    void setResume(boolean value) { prefs.edit().putBoolean("resume", value).apply(); }
    boolean autoplay() { return prefs.getBoolean("autoplay", true); }
    void setAutoplay(boolean value) { prefs.edit().putBoolean("autoplay", value).apply(); }
    boolean keepAwake() { return prefs.getBoolean("keep_awake", true); }
    void setKeepAwake(boolean value) { prefs.edit().putBoolean("keep_awake", value).apply(); }
    int recentFilter() { return prefs.getInt("recent_filter", Prefs.RECENT_ALL); }
    void setRecentFilter(int value) {
        if (recentFilter() != value) prefs.edit().putInt("recent_filter", value).apply();
    }
    boolean grid() { return prefs.getBoolean("grid", false); }
    void setGrid(boolean value) { prefs.edit().putBoolean("grid", value).apply(); }
    boolean autoNext() {
        // Auto-next is the natural behavior for episodic files; retain an explicit
        // opt-out for users who prefer to stop after each video.
        return prefs.getBoolean("auto_next", true);
    }
    void setAutoNext(boolean value) { prefs.edit().putBoolean("auto_next", value).apply(); }
    int sort() { return Math.max(0, Math.min(3, prefs.getInt("sort", 0))); }
    void setSort(int value) { prefs.edit().putInt("sort", value).apply(); }
    int scaleMode() { return Math.max(0, Math.min(3, prefs.getInt("scale_mode", 0))); }
    void setScaleMode(int value) { prefs.edit().putInt("scale_mode", Math.max(0, Math.min(3, value))).apply(); }
    float boostSpeed() {
        float v = prefs.getFloat("boost_speed", 2f);
        return v >= 2.5f ? 3f : 2f;
    }
    void setBoostSpeed(float value) { prefs.edit().putFloat("boost_speed", value >= 2.5f ? 3f : 2f).apply(); }
    void setQuickOptions(Boolean value) {
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : new String[]{"resume", "auto_next", "keep_awake", "autoplay", "thumbnails"}) {
            if (value == null) editor.remove(key);
            else editor.putBoolean(key, value);
        }
        editor.apply();
    }

    int quickEnabledCount() {
        return (resume() ? 1 : 0) + (autoNext() ? 1 : 0) + (keepAwake() ? 1 : 0)
                + (autoplay() ? 1 : 0) + (thumbnails() ? 1 : 0);
    }
    int reset() {
        int count = prefs.getAll().size();
        prefs.edit().clear().apply();
        return count;
    }
}
