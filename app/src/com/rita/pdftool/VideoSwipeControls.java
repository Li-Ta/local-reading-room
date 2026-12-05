package com.rita.pdftool;

import android.app.Activity;
import android.media.AudioManager;
import android.os.Build;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** One-finger gestures on the picture: horizontal seek, vertical brightness/volume, and long-press 2×/3× speed boost. */
final class VideoSwipeControls implements View.OnTouchListener {
    private static final int MEDIA = AudioManager.STREAM_MUSIC;
    private static final float MIN_BRIGHTNESS = 0.05f;
    private static final long HUD_TIMEOUT_MS = 900;
    private final Activity activity;
    private final TextView hud;
    private final AudioManager audio;
    private final BooleanSupplier enabled;
    private final DoubleSupplier windowBrightness;
    private final DoubleConsumer setBrightness;
    private final BooleanSupplier canSeek;
    private final IntSupplier position, duration;
    private final IntConsumer seek;
    private final Runnable onAdjust, onEnd, onDoubleTap;
    private final BooleanSupplier canBoost;
    private final DoubleSupplier defaultBoostRate;
    private final DoubleConsumer onBoostChange;
    private final int doubleTapSlop;
    private View pendingTap;
    private View touchTarget;
    private final Runnable singleTap = () -> {
        View tap = pendingTap;
        pendingTap = null;
        if (tap != null) tap.performClick();
    };
    private final Runnable boostTrigger = this::activateBoost;
    private long tapUp;
    private float tapX, tapY;
    private boolean tapEligible, secondTap;
    private final int slop;
    private final int boostSwitchDistance;
    private final Runnable hideHud;
    private float downX, downY, lastY, level;
    private float boostAnchorX, activeBoostRate;
    private enum Mode { TAP, VERTICAL, SEEK, BOOST, IGNORED }
    private Mode mode = Mode.IGNORED;
    private boolean left;
    private int anchor, total, target;
    private int volumeMin, volumeMax, actualVolume, requestedVolume;

    VideoSwipeControls(Activity activity, TextView hud, BooleanSupplier enabled,
                       DoubleSupplier windowBrightness, DoubleConsumer setBrightness,
                       BooleanSupplier canSeek, IntSupplier position, IntSupplier duration, IntConsumer seek,
                       Runnable onAdjust, Runnable onEnd, Runnable onDoubleTap,
                       BooleanSupplier canBoost, DoubleSupplier defaultBoostRate, DoubleConsumer onBoostChange) {
        this.activity = activity;
        this.hud = hud;
        this.enabled = enabled;
        this.windowBrightness = windowBrightness;
        this.setBrightness = setBrightness;
        this.canSeek = canSeek;
        this.position = position;
        this.duration = duration;
        this.seek = seek;
        this.onAdjust = onAdjust;
        this.onEnd = onEnd;
        this.onDoubleTap = onDoubleTap;
        this.canBoost = canBoost;
        this.defaultBoostRate = defaultBoostRate;
        this.onBoostChange = onBoostChange;
        audio = activity.getSystemService(AudioManager.class);
        ViewConfiguration configuration = ViewConfiguration.get(activity);
        slop = configuration.getScaledTouchSlop();
        doubleTapSlop = configuration.getScaledDoubleTapSlop();
        boostSwitchDistance = Math.max(slop * 3, Ui.dp(activity, 48));
        hideHud = () -> hud.setVisibility(View.GONE);
    }

    @Override public boolean onTouch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchTarget = view;
                view.removeCallbacks(boostTrigger);
                downX = event.getX();
                downY = lastY = event.getY();
                left = downX < view.getWidth() * 0.5f;
                mode = Mode.TAP;
                tapEligible = true;
                secondTap = pendingTap == view && event.getEventTime() - tapUp <= ViewConfiguration.getDoubleTapTimeout()
                        && Math.hypot(downX - tapX, downY - tapY) <= doubleTapSlop;
                if (secondTap) pendingTap.removeCallbacks(singleTap);
                else if (pendingTap != null) {
                    pendingTap.removeCallbacks(singleTap);
                    singleTap.run();
                }
                if (!secondTap && enabled.getAsBoolean() && canBoost.getAsBoolean()) {
                    view.postDelayed(boostTrigger, ViewConfiguration.getLongPressTimeout());
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() == 1) move(view, event);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                abandon();
                break;
            case MotionEvent.ACTION_UP:
                view.removeCallbacks(boostTrigger);
                if (event.getPointerCount() != 1) { abandon(); break; }
                move(view, event);
                if (mode == Mode.TAP && tapEligible) handleTap(view, event);
                else {
                    if (secondTap) clearTap();
                    if (mode == Mode.SEEK && canSeek.getAsBoolean()) seek.accept(target);
                }
                end();
                break;
            case MotionEvent.ACTION_CANCEL:
                abandon();
                break;
            default: break;
        }
        return true;
    }

    private void activateBoost() {
        if (mode != Mode.TAP || !tapEligible || !enabled.getAsBoolean() || !canBoost.getAsBoolean()) return;
        clearTap();
        tapEligible = false;
        mode = Mode.BOOST;
        boostAnchorX = downX;
        activeBoostRate = defaultBoostRate.getAsDouble() >= 2.5 ? 3f : 2f;
        onAdjust.run();
        hud.removeCallbacks(hideHud);
        onBoostChange.accept(activeBoostRate);
        showBoostHud();
    }

    private void showBoostHud() {
        String label = activeBoostRate >= 2.5f
                ? "▶▶ 3× 加速中（左滑切 2×）"
                : "▶▶ 2× 加速中（右滑切 3×）";
        show(label);
    }

    private void move(View view, MotionEvent event) {
        if (mode == Mode.IGNORED) return;
        float x = event.getX(), y = event.getY();
        if (mode == Mode.BOOST) {
            if (!enabled.getAsBoolean()) { abandon(); return; }
            float dx = x - boostAnchorX;
            if (activeBoostRate < 2.5f && dx >= boostSwitchDistance) {
                activeBoostRate = 3f;
                boostAnchorX = x;
                onBoostChange.accept(activeBoostRate);
                showBoostHud();
            } else if (activeBoostRate >= 2.5f && dx <= -boostSwitchDistance) {
                activeBoostRate = 2f;
                boostAnchorX = x;
                onBoostChange.accept(activeBoostRate);
                showBoostHud();
            }
            return;
        }
        if (mode == Mode.TAP) {
            float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
            if (Math.max(dx, dy) <= slop) return;
            view.removeCallbacks(boostTrigger);
            tapEligible = false;
            if (!enabled.getAsBoolean()) { mode = Mode.IGNORED; return; }
            if (dx > dy * 1.2f) {
                if (!canSeek.getAsBoolean()) { mode = Mode.IGNORED; return; }
                mode = Mode.SEEK;
                total = duration.getAsInt();
                anchor = position.getAsInt();
            } else if (dy > dx * 1.2f) {
                mode = Mode.VERTICAL;
                if (left) level = initialBrightness(); else readVolume();
            } else {
                if (Math.max(dx, dy) > 3 * slop) mode = Mode.IGNORED;
                return;
            }
            onAdjust.run();
            hud.removeCallbacks(hideHud);
        }
        if (!enabled.getAsBoolean()) { abandon(); return; }
        if (mode == Mode.SEEK) {
            // A full swipe covers short clips; cap travel to two minutes for long videos.
            long delta = Math.round((x - downX) / Math.max(1f, view.getWidth() * 0.7f) * Math.min(total, 120000));
            target = (int) Math.max(0, Math.min(total - 1L, anchor + delta));
            String direction = target > anchor ? "快进" : target < anchor ? "后退" : "进度";
            show(direction + "  " + VideoHistory.time(target) + " / " + VideoHistory.time(total));
            return;
        }
        float delta = (lastY - y) / Math.max(1f, view.getHeight() * 0.65f);
        lastY = y;
        level = clamp(level + delta, left ? MIN_BRIGHTNESS : 0f, 1f);
        if (left) {
            setBrightness.accept(level);
            show("亮度 " + Math.round(level * 100) + "%");
        } else updateVolume();
    }

    private void handleTap(View view, MotionEvent event) {
        if (event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
            clearTap();
            return;
        }
        if (secondTap) {
            boolean playbackReady = enabled.getAsBoolean();
            clearTap();
            if (playbackReady) onDoubleTap.run();
            else view.performClick();
            return;
        }
        pendingTap = view;
        tapUp = event.getEventTime();
        tapX = downX;
        tapY = downY;
        view.postDelayed(singleTap, ViewConfiguration.getDoubleTapTimeout());
    }

    private void clearTap() {
        if (pendingTap != null) pendingTap.removeCallbacks(singleTap);
        pendingTap = null;
        secondTap = false;
    }

    private float initialBrightness() {
        float current = (float) windowBrightness.getAsDouble();
        if (current >= 0) return clamp(current, MIN_BRIGHTNESS, 1f);
        int system = Settings.System.getInt(activity.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
        return clamp(system / 255f, MIN_BRIGHTNESS, 1f);
    }

    private void readVolume() {
        volumeMin = volumeMax = 0;
        level = 0f;
        try {
            if (audio == null || audio.isVolumeFixed()) return;
            // api-guard: 28 — https://developer.android.com/reference/android/media/AudioManager#getStreamMinVolume(int)
            volumeMin = Build.VERSION.SDK_INT >= 28 ? audio.getStreamMinVolume(MEDIA) : 0;
            volumeMax = audio.getStreamMaxVolume(MEDIA);
            actualVolume = requestedVolume = audio.getStreamVolume(MEDIA);
            if (volumeMax > volumeMin)
                level = clamp((actualVolume - volumeMin) / (float) (volumeMax - volumeMin), 0f, 1f);
        } catch (RuntimeException ignored) { volumeMax = volumeMin; }
    }

    private void updateVolume() {
        int range = volumeMax - volumeMin;
        if (range <= 0) { show("音量不可调节"); return; }
        int target = volumeMin + Math.round(level * range);
        if (target != requestedVolume) {
            requestedVolume = target;
            try {
                audio.setStreamVolume(MEDIA, target, 0);
                actualVolume = audio.getStreamVolume(MEDIA);
            } catch (RuntimeException ignored) {
                volumeMax = volumeMin;
                show("音量不可调节");
                return;
            }
        }
        show("音量 " + Math.round(clamp((actualVolume - volumeMin) / (float) range, 0f, 1f) * 100) + "%");
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private void show(String value) {
        if (!value.contentEquals(hud.getText())) hud.setText(value);
        hud.setVisibility(View.VISIBLE);
    }

    private void end() {
        if (mode == Mode.BOOST) {
            activeBoostRate = 0f;
            onBoostChange.accept(0d);
            hideHud.run();
            onEnd.run();
        } else if (mode == Mode.SEEK || mode == Mode.VERTICAL) {
            hud.postDelayed(hideHud, HUD_TIMEOUT_MS);
            onEnd.run();
        }
        mode = Mode.IGNORED;
    }

    private void abandon() {
        boolean wasBoost = mode == Mode.BOOST;
        boolean active = mode == Mode.SEEK || mode == Mode.VERTICAL || wasBoost;
        cancel();
        if (active) onEnd.run();
    }

    void cancel() {
        if (touchTarget != null) touchTarget.removeCallbacks(boostTrigger);
        boolean wasBoost = mode == Mode.BOOST;
        clearTap();
        mode = Mode.IGNORED;
        if (wasBoost) {
            activeBoostRate = 0f;
            onBoostChange.accept(0d);
        }
        hud.removeCallbacks(hideHud);
        hideHud.run();
    }
}
