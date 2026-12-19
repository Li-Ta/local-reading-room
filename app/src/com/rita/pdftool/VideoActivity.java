package com.rita.pdftool;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.view.SurfaceView;
import android.view.SurfaceHolder;
import com.rita.pdftool.VideoPlayback.Track;

/** 内置播放器；不复制原文件，也不在后台继续播放。 */
public final class VideoActivity extends Activity implements VideoPlayback.Listener {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final int PICK_REPLACEMENT = 7301, PICK_REPLACEMENT_FOLDER = 7302;
    private static final java.util.concurrent.Executor DIRECTORY_IO = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "video-dir-io");
        t.setDaemon(true);
        return t;
    });
    private FrameLayout root;
    private SurfaceView surface;
    private TextView titleView, episodeButton, trackButton, recoverButton;
    private TextView[] controlKeys;
    private boolean keepScreenOnApplied;
    private final java.util.List<android.app.AlertDialog> activeDialogs = new java.util.ArrayList<>();
    private Uri parent, previous, next;
    private Uri playlistParent;
    private int playlistSort = -1;
    private java.util.List<Uri> playlist;
    private boolean loadingNeighbors, pendingAutoNext;
    private int mediaGeneration;
    private boolean retryPermission;
    private VideoPlayback playback;
    private VideoPlayback.State playbackState;
    private boolean opening, playRequested, compact, surfaceReady, waitingForPlay;
    private boolean screenshotPending;
    private boolean portraitRequested;
    private FrameLayout frame;
    private VideoSwipeControls swipeControls;
    private TextView favorite, backTen, forwardTen, speedButton, scaleButton, unlock, previousButton, nextButton;
    private PageMotion.Favorite favoritePulse;
    private int openDialogs;
    private View topBar, bottomBar;
    private boolean controlsVisible = true, locked;
    private float brightness = -1f;
    private int speedIndex = 2;
    private float tempBoostRate = 0f;
    private int scaleMode = 0;
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private static final String[] SPEED_LABELS = {"0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×"};
    private static final String[] SCALE_LABELS = {"适应", "铺满裁切", "16:9", "拉伸"};
    private static final String[] SCALE_SHORT = {"适应", "铺满", "16:9", "拉伸"};
    private final Runnable hideBars = () -> setChrome(false);
    private boolean foreground;
    private SeekBar timeline;
    private TextView clock;
    private TextView message;
    private TextView play;
    private ControlPulse playPulse;
    private VideoHistory history;
    private VideoPrefs settings;
    private boolean frameSaved, framePending;
    private int frameAttempts;
    private Uri uri;
    private String title;
    private int position;
    private int duration;
    private int pendingSeekSerial;
    private boolean prepared;
    private boolean dragging;
    private boolean autoplay;
    private boolean retainHistory;
    private boolean completed;
    // The session flag controls replay UI; the history flag survives restarts and rewatching.
    private boolean watchedToEnd;
    private final Runnable openTimeout = () -> {
        if (opening && !prepared) {
            releasePlayer();
            showError("加载视频超时，可以返回或重试。", "重试");
        }
    };

    static void open(Activity host, Uri uri) { open(host, uri, null); }

    static void open(Activity host, Uri uri, Uri parent) {
        host.startActivity(playIntent(host, uri, parent));
    }

    private static Intent playIntent(Activity host, Uri uri, Uri parent) {
        Intent intent = new Intent(host, VideoActivity.class);
        if (VideoHistory.isLocalFile(uri)) {
            // Do not put a file:// URI in Intent data; this non-exported activity opens it itself.
            intent.putExtra("local_path", uri.getPath());
        } else if (VideoHistory.isDocument(uri)) {
            intent.setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        if (parent != null) intent.putExtra("parent_uri", parent.toString());
        return intent;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        uri = getIntent().getData();
        String local = getIntent().getStringExtra("local_path");
        if (local != null) {
            uri = Uri.fromFile(new java.io.File(local));
        }
        if (!VideoHistory.isDocument(uri) && !VideoHistory.isLocalFile(uri)) { finish(); return; }
        history = new VideoHistory(this);
        settings = new VideoPrefs(this);
        String parentText = getIntent().getStringExtra("parent_uri");
        parent = parentText == null ? VideoDirectory.parentOf(uri) : Uri.parse(parentText);
        VideoHistory.Entry old = history.find(uri);
        if (parent == null && old != null) parent = old.parent;
        title = old != null ? old.title : provisionalTitle(uri);
        if (VideoFormats.isPlaylist(title)) {
            Toast.makeText(this, "请选择视频文件，不支持播放列表", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        position = state != null ? state.getInt("position") : old != null && settings.resume() ? old.position : 0;
        watchedToEnd = state != null ? state.getBoolean("watchedToEnd") : old != null && old.finished;
        autoplay = state == null ? settings.autoplay() : state.getBoolean("playing");
        scaleMode = state != null ? Math.max(0, Math.min(SCALE_LABELS.length - 1, state.getInt("scaleMode", settings.scaleMode())))
                : settings.scaleMode();
        if (state != null) {
            portraitRequested = state.getBoolean("portraitRequested");
            if (portraitRequested && getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            locked = state.getBoolean("locked");
            retryPermission = state.getBoolean("retryPermission");
            speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, state.getInt("speedIndex", 2)));
            applyBrightness(state.getFloat("brightness", -1f));
        }
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape) getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        buildPlayer(landscape);
        findNeighbors();
    }

    private void buildPlayer(boolean landscape) {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        frame = new FrameLayout(this);
        frame.setClipChildren(true);
        root.addView(frame, new FrameLayout.LayoutParams(-1, -1));
        surface = new SurfaceView(this);
        surface.setContentDescription("视频画面");
        frame.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        watchSurface();
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitSurface());
        message = Ui.text(this, "正在加载视频…", 16, Palette.textMain(this));
        message.setGravity(Gravity.CENTER);
        message.setPadding(dp(24), dp(12), dp(24), dp(12));
        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setGravity(Gravity.CENTER);
        status.setBackground(AppDialogs.frost(this, Palette.dark(this), 20));
        status.addView(message, new LinearLayout.LayoutParams(-2, -2));
        recoverButton = key("处理播放问题", "处理播放问题", false, this::showRecovery);
        recoverButton.setVisibility(View.GONE);
        status.addView(recoverButton, keyParams(false));
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        statusParams.setMargins(dp(16), 0, dp(16), 0);
        frame.addView(status, statusParams);

        frame.setOnClickListener(v -> { if (foreground && !locked) setChrome(!controlsVisible); });
        TextView swipeHud = Ui.text(this, "", 16, Color.WHITE);
        swipeHud.setGravity(Gravity.CENTER);
        swipeHud.setBackground(AppDialogs.frost(this, true, 14));
        swipeHud.setPadding(dp(18), dp(11), dp(18), dp(11));
        swipeHud.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        swipeHud.setVisibility(View.GONE);
        frame.addView(swipeHud, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        swipeControls = new VideoSwipeControls(this, swipeHud, () -> (prepared || waitingForPlay) && !locked,
                () -> brightness, value -> applyBrightness((float) value),
                this::canSeek, () -> position, () -> duration, this::seek,
                () -> ui.removeCallbacks(hideBars), this::scheduleHide, this::togglePlayback,
                this::playing, () -> settings.boostSpeed(), this::applyTempBoost);
        frame.setOnTouchListener(swipeControls);

        buildChrome(landscape);
        setContentView(root);
        setLocked(locked);
    }

    private void buildChrome(boolean landscape) {
        compact = landscape;
        if (topBar != null) root.removeView(topBar);
        if (bottomBar != null) root.removeView(bottomBar);
        if (unlock != null) root.removeView(unlock);
        if (favoritePulse != null) favoritePulse.stop();

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = key("", "返回视频库", false, this::finish);
        setKeyIcon(back, R.drawable.ic_back, false);
        top.addView(back, keyParams(false));
        titleView = Ui.title(this, title, 15);
        titleView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        if (compact) titleView.setTextColor(Color.WHITE);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(dp(8), 0, dp(8), 0);
        top.addView(titleView, new LinearLayout.LayoutParams(0, dp(compact ? 40 : 48), 1));
        favorite = key("", "加入收藏", false, this::toggleFavorite);
        favoritePulse = new PageMotion.Favorite(favorite, Palette.preset(this).primary(compact || Palette.dark(this)), false);
        top.addView(favorite, keyParams(false));
        if (landscape) top.addView(key("信息", "文件信息", false, this::showFileDetails), keyParams(false));
        episodeButton = key("选集", "上一集或下一集", false, this::episodeMenu);
        top.addView(episodeButton, keyParams(false));
        trackButton = key("轨道", "音轨与字幕", false, this::trackMenu);
        trackButton.setVisibility(View.GONE);
        top.addView(trackButton, keyParams(false));
        if (!landscape) top.addView(key("更多", "播放设置", false, () -> showMoreMenu(false)), keyParams(false));
        topBar = dock(root, top, Gravity.TOP, true);
        paintFavorite();

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout scrub = new LinearLayout(this);
        scrub.setGravity(Gravity.CENTER_VERTICAL);
        timeline = new SeekBar(this);
        timeline.setContentDescription("播放进度");
        timeline.setPadding(dp(10), 0, dp(10), 0);
        UiPreset palette = Palette.preset(this);
        boolean dark = landscape || Palette.dark(this);
        Ui.styleSlider(timeline, palette.primary(dark), landscape ? 0x52B0BBAB : palette.surface(dark));
        scrub.addView(timeline, new LinearLayout.LayoutParams(0, dp(40), 1));
        clock = Ui.text(this, "00:00 / 00:00", 12, landscape ? 0xFFF2ECE7 : Palette.textSub(this));
        clock.setSingleLine(true);
        clock.setPadding(dp(3), 0, dp(6), 0);
        scrub.addView(clock, new LinearLayout.LayoutParams(-2, dp(40)));

        backTen = key(landscape ? "−10" : "−10 秒", "后退 10 秒", false, () -> skipBy(-10000));
        forwardTen = key(landscape ? "+10" : "+10 秒", "快进 10 秒", false, () -> skipBy(10000));
        play = key("", "播放", true, this::togglePlayback);
        setKeyIcon(play, R.drawable.ic_play, true);
        previousButton = key("上一集", "上一集", false, () -> { if (!locked) switchEpisode(previous, true); });
        nextButton = key("下一集", "下一集", false, () -> { if (!locked) switchEpisode(next, true); });
        speedButton = key(SPEED_LABELS[speedIndex], "播放倍速", false, this::pickSpeed);
        scaleButton = key(SCALE_SHORT[scaleMode], "画面比例", false, this::pickScaleMode);
        TextView orientation = key(landscape ? "竖屏" : "横屏", landscape ? "切换竖屏" : "切换横屏",
                false, () -> rotate(landscape));
        TextView lock = key("锁定", "锁定播放操作", false, () -> setLocked(true));
        controls.addView(scrub, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        if (landscape) {
            transport.addView(speedButton, keyParams(false));
            transport.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        }
        transport.addView(backTen, keyParams(!landscape));
        for (TextView button : new TextView[]{previousButton, play, nextButton}) {
            LinearLayout.LayoutParams lp = keyParams(!landscape);
            if (landscape) lp.width = dp(60);
            transport.addView(button == play ? playButtonSlot(palette, dark) : button, lp);
        }
        transport.addView(forwardTen, keyParams(!landscape));
        if (landscape) {
            transport.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            for (TextView button : new TextView[]{lock,
                    key("收起", "收起播放控件", false, () -> setChrome(false))}) transport.addView(button, keyParams(false));
            top.addView(scaleButton, keyParams(false));
            top.addView(key("截图", "截取当前画面", false, this::captureCurrentFrame), keyParams(false));
            top.addView(key("亮度", "画面亮度", false, this::pickBrightness), keyParams(false));
            top.addView(key("更多", "播放设置", false, () -> showMoreMenu(true)), keyParams(false));
        }
        controls.addView(transport, new LinearLayout.LayoutParams(-1, -2));
        if (!landscape) {
            LinearLayout tools = new LinearLayout(this);
            for (TextView button : new TextView[]{speedButton, scaleButton, key("亮度", "画面亮度", false, this::pickBrightness), orientation, lock})
                tools.addView(button, keyParams(true));
            controls.addView(tools);
        }
        bottomBar = dock(root, controls, Gravity.BOTTOM, false);
        ReaderBottomBar.applyInsets(bottomBar);

        unlock = key("解除锁定", "解除播放锁定", false, () -> setLocked(false));
        FrameLayout.LayoutParams unlockParams = new FrameLayout.LayoutParams(-2, dp(48), Gravity.CENTER_VERTICAL | Gravity.START);
        unlockParams.setMarginStart(dp(20));
        root.addView(unlock, unlockParams);
        controlKeys = new TextView[]{play, favorite, backTen, forwardTen, speedButton};

        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                showTime(value);
                if (!dragging) seek(value);
                scheduleHide(); // 键盘和无障碍也会操作进度。
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                ui.removeCallbacks(hideBars);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                seek(bar.getProgress());
                scheduleHide();
            }
        });

        updateControls();
    }

    private double aspect;

    private void fitSurface() {
        if (frame.getWidth() == 0 || frame.getHeight() == 0) return;
        int fw = frame.getWidth(), fh = frame.getHeight();
        int w = fw, h = fh;
        String vlcAspect = null;
        if (scaleMode == 1) {
            // 铺满裁切：保持原比例放大到铺满全屏，由 frame 裁掉溢出部分
            if (aspect > 0) {
                if (w / (double) h > aspect) h = Math.max(1, (int) Math.round(w / aspect));
                else w = Math.max(1, (int) Math.round(h * aspect));
            }
        } else if (scaleMode == 2) {
            // 16:9
            double target = 16d / 9d;
            if (w / (double) h > target) w = Math.max(1, (int) Math.round(h * target));
            else h = Math.max(1, (int) Math.round(w / target));
            vlcAspect = "16:9";
        } else if (scaleMode == 3) {
            // 拉伸铺满
            vlcAspect = w + ":" + h;
        } else {
            // 适应（保持原比例）
            if (aspect > 0) {
                if (w / (double) h > aspect) w = Math.max(1, (int) Math.round(h * aspect));
                else h = Math.max(1, (int) Math.round(w / aspect));
            }
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            surface.setLayoutParams(lp);
        }
        if (playback != null) playback.setAspectRatio(vlcAspect);
    }

    private void watchSurface() {
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                startWhenReady();
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (playback != null) playback.resize(width, height);
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                if (playback == null) return;
                boolean restart = foreground && !isFinishing() && !completed;
                if (prepared) { capturePosition(); store(); }
                autoplay = restart && playRequested;
                releasePlayer();
                if (restart) openPlayer();
            }
        });
    }

    private void openPlayer() {
        if (!foreground || isFinishing() || isDestroyed()) return;
        opening = true;
        completed = false;
        playRequested = autoplay;
        message.setText("正在加载视频…");
        message.setVisibility(View.VISIBLE);
        recoverButton.setVisibility(View.GONE);
        ui.removeCallbacks(openTimeout);
        ui.postDelayed(openTimeout, 15000);
        updateControls();
        startWhenReady();
    }

    private void startWhenReady() {
        if (!foreground || !opening || playback != null || isFinishing() || !surfaceReady
                || !surface.getHolder().getSurface().isValid()) return;
        playback = new VideoPlayback(this, uri, title, surface.getHolder().getSurface(),
                surface.getWidth(), surface.getHeight(), position, playRequested, SPEEDS[speedIndex], this);
        playback.start();
    }

    private boolean current(VideoPlayback session) {
        return session == playback && !isFinishing() && !isDestroyed();
    }

    @Override public void onTitle(VideoPlayback session, String name) {
        if (!current(session)) return;
        title = name;
        titleView.setText(name);
    }

    @Override public void onAspect(VideoPlayback session, double ratio) {
        if (!current(session)) return;
        aspect = ratio;
        fitSurface();
    }

    @Override public void onWaitingForPlay(VideoPlayback session) {
        if (!current(session) || playRequested) return;
        waitingForPlay = true;
        opening = false;
        ui.removeCallbacks(openTimeout);
        message.setVisibility(View.GONE);
        setChrome(true);
        updateControls();
    }

    @Override public void onState(VideoPlayback session, VideoPlayback.State state) {
        if (!foreground || !current(session) || completed) return;
        boolean wasPlaying = playing();
        playbackState = state;
        if (state.playing && state.position > 0) watchedToEnd = false;
        if (!prepared) {
            prepared = true;
            opening = false;
            ui.removeCallbacks(openTimeout);
            message.setVisibility(View.GONE);
            retainHistory = history.retain(uri);
            history.markOpened(uri);
            position = state.position;
            duration = state.duration;
            store();
            fitSurface();
        }
        if (timeline.getMax() != state.duration) timeline.setMax(state.duration);
        duration = state.duration;
        updateTrackVisibility();
        updateControls();
        // Every session publishes positions as it plays. Capture only after a real frame,
        // including when preparation finished late or a new episode reused this Activity.
        savePreviewFrame();
        if (wasPlaying != playing()) scheduleHide();
    }

    @Override public void onEnd(VideoPlayback session) {
        if (foreground && current(session)) onCompleted();
    }

    @Override public void onFailure(VideoPlayback session, VideoPlayback.Failure error) {
        if (!current(session)) return;
        if (prepared) { capturePosition(); store(); }
        releasePlayer();
        switch (error) {
            case MISSING: showError("找不到此视频，或文件已移走。", "重新定位"); break;
            case PERMISSION: showError("此视频的读取权限已失效。", "重新授权"); break;
            case PLAYLIST: showError("请选择视频文件，不支持播放列表。", "重新定位"); break;
            default: showError(); break;
        }
    }

    private void onCompleted() {
        pendingSeekSerial = 0;
        completed = true;
        playRequested = false;
        watchedToEnd = true;
        setChrome(true);
        position = 0;
        store();
        updateControls();
        if (foreground && settings.autoNext()) {
            if (next != null) {
                final Uri targetNext = next;
                final int gen = mediaGeneration;
                ui.post(() -> {
                    if (gen == mediaGeneration && foreground && completed && settings.autoNext()
                            && targetNext != null && !VideoHistory.same(uri, targetNext)) {
                        switchEpisode(targetNext, true);
                    }
                });
            } else pendingAutoNext = loadingNeighbors;
        }
    }

    private boolean playing() {
        return prepared && !completed && playRequested && playbackState != null && playbackState.playing;
    }

    private boolean canSeek() {
        return prepared && !completed && duration > 0 && playbackState != null && playbackState.seekable;
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (surface != null) {
            if (retryPermission && Util.hasAllFiles(this)) {
                retryPermission = false;
                releasePlayer();
                autoplay = true;
            }
            if (playback != null) playback.play(playRequested);
            else if (!opening && !completed && (recoverButton.getVisibility() != View.VISIBLE || autoplay)) openPlayer();
            else startWhenReady();
            scheduleHide();
        }
    }

    @Override protected void onPause() {
        foreground = false;
        if (swipeControls != null) swipeControls.cancel();
        ui.removeCallbacks(hideBars);
        pendingAutoNext = false;
        if (prepared) { capturePosition(); store(); }
        if (playback != null) playback.play(false);
        keepScreenOnApplied = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onPause();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (root == null) return;
        boolean landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape) getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        boolean wasVisible = controlsVisible;
        buildChrome(landscape);
        if (duration > 0) timeline.setMax(duration);
        setLocked(locked);
        if (!locked) setChrome(wasVisible);
        updateControls();
        updateTrackVisibility();
        fitSurface();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        for (android.app.AlertDialog d : new java.util.ArrayList<>(activeDialogs)) {
            try { if (d != null && d.isShowing()) d.dismiss(); } catch (Throwable ignored) { }
        }
        activeDialogs.clear();
        super.onDestroy();
    }

    @Override protected void onStop() {
        releasePlayer();
        autoplay = false;
        super.onStop();
    }

    private void releasePlayer() {
        if (favoritePulse != null) favoritePulse.stop();
        ui.removeCallbacks(openTimeout);
        opening = prepared = dragging = waitingForPlay = false;
        pendingSeekSerial = 0;
        VideoPlayback old = playback;
        playback = null;
        playbackState = null;
        if (old != null) old.close();
        if (swipeControls != null) swipeControls.cancel();
        if (trackButton != null) trackButton.setVisibility(View.GONE);
    }

    private void toggleFavorite() {
        if (!prepared) return;
        capturePosition();
        boolean changed = history.toggleFavorite(new VideoHistory.Entry(uri, title, position, duration, watchedToEnd, parent));
        if (!changed) {
            Toast.makeText(this, "无法保存此文件的访问权限", Toast.LENGTH_SHORT).show();
        }
        paintFavorite();
        if (changed && history.isFavorite(uri)) favoritePulse.play(); else favoritePulse.stop();
        scheduleHide();
    }

    private void paintFavorite() {
        boolean saved = history.isFavorite(uri);
        setKeyIcon(favorite, saved ? R.drawable.reader_star_filled : R.drawable.reader_star, false);
        favorite.setContentDescription(saved ? "取消收藏" : "加入收藏");
    }

    private static String provisionalTitle(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) return "视频";
        return name.substring(name.lastIndexOf('/') + 1);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        capturePosition();
        out.putInt("position", completed ? 0 : position);
        out.putBoolean("watchedToEnd", watchedToEnd);
        out.putInt("speedIndex", speedIndex);
        out.putInt("scaleMode", scaleMode);
        out.putFloat("brightness", brightness);
        out.putBoolean("playing", playRequested && !completed);
        out.putBoolean("portraitRequested", portraitRequested);
        out.putBoolean("locked", locked);
        out.putBoolean("retryPermission", retryPermission);
        super.onSaveInstanceState(out);
    }

    private void togglePlayback() {
        if (!foreground || locked || (!prepared && !completed && !waitingForPlay)) return;
        if (waitingForPlay) {
            waitingForPlay = false;
            opening = playRequested = true;
            message.setText("正在加载视频…");
            message.setVisibility(View.VISIBLE);
            ui.postDelayed(openTimeout, 15000);
            playback.play(true);
        } else if (completed) {
            watchedToEnd = false;
            releasePlayer();
            autoplay = true;
            openPlayer();
        } else {
            playRequested = !playRequested;
            playback.play(playRequested);
            if (!playRequested) { capturePosition(); store(); }
        }
        updateControls();
        scheduleHide();
    }

    private void seek(int to) {
        if (!canSeek()) return;
        position = Math.max(0, Math.min(to, duration - 1));
        if (position > 0) watchedToEnd = false;
        pendingSeekSerial = playback.seek(position);
        timeline.setProgress(position);
        showTime(position);
    }

    private void capturePosition() {
        if (!prepared || completed || playbackState == null) return;
        if (pendingSeekSerial > 0 && playbackState.seekSerial < pendingSeekSerial) return;
        pendingSeekSerial = 0;
        position = playbackState.position;
    }

    private void store() {
        if (retainHistory) history.save(new VideoHistory.Entry(uri, title, completed ? 0 : position,
                duration, watchedToEnd, parent));
    }

    private void showError() {
        showError("播放器未能打开此视频。文件可能损坏，或当前设备不支持它的编码。", "重试");
    }

    private void showError(String reason, String action) {
        prepared = false;
        autoplay = false;
        message.setText(reason);
        message.setVisibility(View.VISIBLE);
        recoverButton.setText(action);
        recoverButton.setContentDescription(action);
        recoverButton.setVisibility(View.VISIBLE);
        if (locked) setLocked(false);
        setChrome(true);
        updateControls();
    }

    private void updateControls() {
        boolean playing = playing();
        play.setEnabled(prepared || completed || waitingForPlay);
        favorite.setEnabled(prepared);
        String label = prepared && playRequested && !completed ? "暂停" : completed ? "重播" : "播放";
        if (!TextUtils.equals(label, play.getContentDescription())) {
            play.setContentDescription(label);
            setKeyIcon(play, "暂停".equals(label) ? R.drawable.ic_pause : R.drawable.ic_play, true);
        }
        playPulse.setVisibility((prepared && !playRequested) || completed || waitingForPlay ? View.VISIBLE : View.INVISIBLE);
        boolean canSeek = canSeek();
        timeline.setEnabled(canSeek);
        backTen.setEnabled(canSeek);
        forwardTen.setEnabled(canSeek);
        speedButton.setEnabled(prepared);
        updateEpisodeButtons();
        if (controlKeys != null) {
            for (TextView key : controlKeys) key.setAlpha(key.isEnabled() ? 1f : 0.50f);
        }
        boolean wantAwake = foreground && playing && settings.keepAwake();
        if (wantAwake != keepScreenOnApplied) {
            keepScreenOnApplied = wantAwake;
            if (wantAwake) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        if (!dragging) {
            capturePosition();
            int shown = completed && duration > 0 ? duration : position;
            timeline.setProgress(shown);
            showTime(shown);
        }
    }

    private void savePreviewFrame() {
        if (!foreground || !retainHistory || frameSaved || framePending || frameAttempts >= 4
                || !settings.thumbnails() || !playing() || position < 450) return;
        SurfaceView target = surface;
        VideoPlayback session = playback;
        int w = target.getWidth(), h = target.getHeight();
        if (w <= 0 || h <= 0 || !target.getHolder().getSurface().isValid()) return;
        int longest = Math.max(w, h);
        Bitmap bitmap = Bitmap.createBitmap(Math.max(1, w * VideoThumbnails.EDGE / longest),
                Math.max(1, h * VideoThumbnails.EDGE / longest), Bitmap.Config.ARGB_8888);
        long generation = VideoThumbnails.generation();
        int media = mediaGeneration;
        Uri captured = uri;
        framePending = true;
        frameAttempts++;
        // https://developer.android.com/reference/android/view/PixelCopy
        try {
            android.view.PixelCopy.request(target, bitmap, result -> {
                if (media != mediaGeneration) { bitmap.recycle(); return; }
                framePending = false;
                if (!current(session)) { bitmap.recycle(); return; }
                if (result == android.view.PixelCopy.SUCCESS) {
                    frameSaved = true;
                    VideoThumbnails.rememberFrame(this, captured, bitmap, generation);
                } else bitmap.recycle();
            }, ui);
        } catch (IllegalArgumentException e) {
            framePending = false;
            bitmap.recycle();
        }
    }

    /** 截取当前视频渲染画面并无损保存为 PNG 至相册（Pictures/本地阅览室）。 */
    private void captureCurrentFrame() {
        if (locked || !foreground || screenshotPending) return;
        SurfaceView target = surface;
        if (!prepared || target == null || !target.getHolder().getSurface().isValid()) {
            Toast.makeText(this, "当前画面尚未就绪，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        int sw = target.getWidth(), sh = target.getHeight();
        if (sw <= 0 || sh <= 0) {
            Toast.makeText(this, "当前画面尚未就绪，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        final int maxEdge = 2560;
        int outW = sw, outH = sh;
        int longest = Math.max(sw, sh);
        if (longest > maxEdge) {
            outW = Math.max(1, Math.round(sw * (maxEdge / (float) longest)));
            outH = Math.max(1, Math.round(sh * (maxEdge / (float) longest)));
        }
        final Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError oom) {
            Toast.makeText(this, "内存不足，无法截取当前画面", Toast.LENGTH_SHORT).show();
            return;
        }
        capturePosition();
        final String baseTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "video";
        final String stamp = VideoHistory.time(Math.max(0, position)).replace(':', 'm') + "s";
        final String suggested = baseTitle + "_" + stamp;
        final android.content.Context app = getApplicationContext();
        screenshotPending = true;
        try {
            // https://developer.android.com/reference/android/view/PixelCopy
            android.view.PixelCopy.request(target, bitmap, result -> {
                if (result != android.view.PixelCopy.SUCCESS) {
                    screenshotPending = false;
                    bitmap.recycle();
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, "截取画面失败，请稍后重试", Toast.LENGTH_SHORT).show();
                    }
                    return;
                }
                ReaderImageViewer.decodeAsync(() -> {
                    byte[] png = null;
                    try {
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(256 * 1024);
                        if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            png = out.toByteArray();
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try { bitmap.recycle(); } catch (Throwable ignored) { }
                    }
                    ImageExport.Result saved = (png == null || png.length == 0)
                            ? new ImageExport.Result(false, "截图编码失败")
                            : ImageExport.saveToGallery(app, suggested, png);
                    ui.post(() -> {
                        screenshotPending = false;
                        if (!isFinishing() && !isDestroyed()) {
                            Toast.makeText(this, saved.message, Toast.LENGTH_SHORT).show();
                        }
                    });
                });
            }, ui);
        } catch (IllegalArgumentException e) {
            screenshotPending = false;
            bitmap.recycle();
            Toast.makeText(this, "当前画面不支持截取", Toast.LENGTH_SHORT).show();
        }
    }

    private void showTime(int shown) {
        String time = VideoHistory.time(shown) + " / " + (duration > 0 ? VideoHistory.time(duration) : "--:--");
        if (!time.contentEquals(clock.getText())) clock.setText(time);
    }

    private void skipBy(int delta) {
        capturePosition();
        long target = (long) position + delta;
        seek((int) Math.max(0, Math.min(duration - 1L, target)));
        scheduleHide();
    }

    private void applyTempBoost(double rate) {
        tempBoostRate = rate > 0 ? (float) rate : 0f;
        if (playback != null) {
            playback.setRate(tempBoostRate > 0 ? tempBoostRate : SPEEDS[speedIndex]);
        }
    }

    private void pickSpeed() {
        float curBoost = settings.boostSpeed();
        String boostToggle = "长按倍速：" + (curBoost >= 2.5f ? "3×" : "2×");
        trackDialog(AppDialogs.builder(this).setTitle("播放倍速")
                .setSingleChoiceItems(SPEED_LABELS, speedIndex, (dialog, index) -> {
                    speedIndex = index;
                    speedButton.setText(SPEED_LABELS[speedIndex]);
                    if (playback != null && tempBoostRate <= 0f) playback.setRate(SPEEDS[speedIndex]);
                    dialog.dismiss();
                })
                .setNeutralButton(boostToggle, (dialog, w) -> {
                    float next = curBoost >= 2.5f ? 2f : 3f;
                    settings.setBoostSpeed(next);
                    Toast.makeText(this, "长按屏幕默认 " + Math.round(next) + "× 加速（按住时左右滑可切换 2×/3×）",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null).show());
    }

    private void pickScaleMode() {
        trackDialog(AppDialogs.builder(this).setTitle("画面比例")
                .setSingleChoiceItems(SCALE_LABELS, scaleMode, (dialog, index) -> {
                    scaleMode = index;
                    settings.setScaleMode(scaleMode);
                    if (scaleButton != null) scaleButton.setText(SCALE_SHORT[scaleMode]);
                    fitSurface();
                    dialog.dismiss();
                    Toast.makeText(this, "画面比例：" + SCALE_LABELS[scaleMode], Toast.LENGTH_SHORT).show();
                }).setNegativeButton("取消", null).show());
    }

    private void pickBrightness() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22), dp(8), dp(22), 0);
        TextView label = Ui.text(this, brightness < 0 ? "跟随系统" : Math.round(brightness * 100) + "%", 14, Palette.textSub(this));
        panel.addView(label);
        SeekBar slider = new SeekBar(this);
        slider.setContentDescription("播放页亮度");
        slider.setMax(100);
        slider.setProgress(brightness < 0 ? 50 : Math.round(brightness * 100));
        panel.addView(slider);
        android.app.AlertDialog dialog = AppDialogs.builder(this).setTitle("画面亮度").setView(panel)
                .setNeutralButton("跟随系统", (d, w) -> applyBrightness(-1f))
                .setPositiveButton("完成", null).show();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                applyBrightness(Math.max(0.05f, value / 100f));
                if (dialog.getWindow() != null) {
                    WindowManager.LayoutParams params = dialog.getWindow().getAttributes();
                    params.screenBrightness = brightness;
                    dialog.getWindow().setAttributes(params);
                }
                label.setText(Math.round(brightness * 100) + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        trackDialog(dialog);
    }

    private void applyBrightness(float value) {
        brightness = value;
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.screenBrightness = value;
        getWindow().setAttributes(params);
    }

    private void rotate(boolean landscape) {
        portraitRequested = landscape;
        setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private void showFileDetails() {
        ui.removeCallbacks(hideBars);
        String detail = duration > 0 ? "时长：" + VideoHistory.time(duration) : "";
        VideoFileInfo.show(this, uri, title, detail, this::trackDialog);
    }

    private void findNeighbors() {
        int token = ++mediaGeneration;
        Uri folder = parent, playing = uri;
        int sortMode = settings.sort();
        previous = next = null;
        if (folder != null && folder.equals(playlistParent) && sortMode == playlistSort && playlist != null) {
            Uri[] cached = VideoDirectory.adjacentInList(playlist, playing);
            if (cached != null) {
                loadingNeighbors = false;
                previous = cached[0];
                next = cached[1];
                updateEpisodeButtons();
                return;
            }
        }
        loadingNeighbors = folder != null;
        updateEpisodeButtons();
        if (!loadingNeighbors) return;
        android.content.Context app = getApplicationContext();
        DIRECTORY_IO.execute(() -> {
            Uri before = null, after = null;
            java.util.List<Uri> ordered = null;
            try {
                VideoDirectory.Neighbors adjacent = VideoDirectory.neighbors(app, folder, playing, sortMode);
                before = adjacent.previous == null ? null : adjacent.previous.uri;
                after = adjacent.next == null ? null : adjacent.next.uri;
                ordered = adjacent.ordered;
            } catch (java.io.IOException | RuntimeException ignored) { }
            Uri prev = before, following = after;
            java.util.List<Uri> snapshot = ordered;
            runOnUiThread(() -> {
                if (token != mediaGeneration || isDestroyed() || isFinishing()) return;
                loadingNeighbors = false;
                if (snapshot != null && !snapshot.isEmpty()) {
                    playlistParent = folder;
                    playlistSort = sortMode;
                    playlist = snapshot;
                }
                previous = prev != null && !VideoHistory.same(uri, prev) ? prev : null;
                next = following != null && !VideoHistory.same(uri, following) ? following : null;
                updateEpisodeButtons();
                if (pendingAutoNext && foreground && completed && next != null && settings.autoNext()) switchEpisode(next, true);
                pendingAutoNext = false;
            });
        });
    }

    private void updateEpisodeButtons() {
        if (previousButton == null || nextButton == null) return;
        episodeButton.setVisibility(!loadingNeighbors && (previous != null || next != null) ? View.VISIBLE : View.GONE);
        previousButton.setEnabled(!locked && !loadingNeighbors && previous != null);
        nextButton.setEnabled(!locked && !loadingNeighbors && next != null);
        previousButton.setAlpha(previousButton.isEnabled() ? 1f : 0.35f);
        nextButton.setAlpha(nextButton.isEnabled() ? 1f : 0.35f);
        previousButton.setContentDescription(previous == null ? "没有上一集" : "播放上一集");
        nextButton.setContentDescription(next == null ? "没有下一集" : "播放下一集");
    }

    private void toggleAutoNext() {
        boolean enabled = !settings.autoNext();
        settings.setAutoNext(enabled);
        if (!enabled) pendingAutoNext = false;
        Toast.makeText(this, enabled ? "播完自动下一集：开" : "播完自动下一集：关", Toast.LENGTH_SHORT).show();
    }

    private void showMoreMenu(boolean landscape) {
        if (locked) return;
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        labels.add("截取当前画面");
        actions.add(this::captureCurrentFrame);
        labels.add(settings.autoNext() ? "关闭播完自动下一集" : "开启播完自动下一集");
        actions.add(this::toggleAutoNext);
        if (landscape) {
            labels.add("切换竖屏");
            actions.add(() -> rotate(true));
            labels.add("画面比例");
            actions.add(this::pickScaleMode);
        }
        if (hasTrackChoices()) {
            labels.add("音轨与字幕");
            actions.add(this::trackMenu);
        }
        labels.add("文件信息");
        actions.add(this::showFileDetails);
        trackDialog(AppDialogs.builder(this).setTitle("播放设置")
                .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .setNegativeButton("取消", null).show());
    }

    private void episodeMenu() {
        if (locked) return;
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        if (previous != null) {
            labels.add("上一集");
            actions.add(() -> switchEpisode(previous, true));
        }
        if (next != null) {
            labels.add("下一集");
            actions.add(() -> switchEpisode(next, true));
        }
        if (labels.isEmpty()) return;
        labels.add(settings.autoNext() ? "关闭播完自动下一集" : "开启播完自动下一集");
        actions.add(this::toggleAutoNext);
        trackDialog(AppDialogs.builder(this).setTitle("同文件夹播放")
                .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .setNegativeButton("取消", null).show());
    }

    private void switchEpisode(Uri target, boolean start) {
        // Lock blocks manual controls, not automatic same-folder playback.
        if (target == null || isFinishing() || isDestroyed()) return;
        if (prepared) { capturePosition(); store(); }
        releasePlayer();
        uri = target;
        VideoHistory.Entry entry = history.find(uri);
        title = entry != null ? entry.title : provisionalTitle(uri);
        aspect = 0;
        fitSurface();
        titleView.setText(title);
        position = entry != null && settings.resume() ? entry.position : 0;
        duration = 0;
        retainHistory = false;
        watchedToEnd = entry != null && entry.finished;
        frameSaved = framePending = false;
        frameAttempts = 0;
        pendingAutoNext = false;
        setIntent(playIntent(this, target, parent));
        paintFavorite();
        autoplay = start;
        findNeighbors();
        openPlayer();
        updateControls();
    }

    private void showRecovery() {
        String label = recoverButton.getText().toString();
        if ("重试".equals(label)) {
            releasePlayer(); autoplay = true; openPlayer();
        } else if ("重新授权".equals(label) && VideoHistory.isLocalFile(uri)) {
            retryPermission = Util.requestScanPermission(this);
            if (!retryPermission) Toast.makeText(this, "请在系统设置中允许访问文件，或选择文件", Toast.LENGTH_LONG).show();
        } else {
            AppDialogs.builder(this).setTitle("重新定位视频")
                    .setMessage(title + "\n\n可选原视频的新位置，也可先选它所在的文件夹，再从列表里选视频。")
                    .setPositiveButton("选所在文件夹", (d, w) -> launchRecovery(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_LOCAL_ONLY, true),
                            PICK_REPLACEMENT_FOLDER))
                    .setNeutralButton("选视频文件", (d, w) -> launchRecovery(VideoBackup.pickVideo(), PICK_REPLACEMENT))
                    .setNegativeButton("取消", null).show();
        }
    }

    private void launchRecovery(Intent intent, int request) {
        try { startActivityForResult(intent, request); }
        catch (android.content.ActivityNotFoundException | SecurityException error) {
            Toast.makeText(this, "无法打开系统选择器，可刷新视频库查找新位置", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != PICK_REPLACEMENT && request != PICK_REPLACEMENT_FOLDER)
                || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri selected = data.getData(), oldUri = uri;
        String oldTitle = title;
        android.content.Context app = getApplicationContext();
        DIRECTORY_IO.execute(() -> {
            if (request == PICK_REPLACEMENT_FOLDER) {
                java.util.List<VideoDirectory.Child> videos = new java.util.ArrayList<>();
                Uri folder = null;
                try {
                    folder = VideoDirectory.root(selected);
                    videos.addAll(VideoDirectory.children(app, folder, java.util.Collections.emptyMap(), () -> false));
                    videos.removeIf(child -> child.folder);
                    videos.sort((a, b) -> {
                        int exact = Boolean.compare(b.name.equalsIgnoreCase(oldTitle), a.name.equalsIgnoreCase(oldTitle));
                        return exact != 0 ? exact : Util.naturalCompare(a.name, b.name);
                    });
                } catch (java.io.IOException | RuntimeException ignored) { }
                Uri chosenParent = folder;
                runOnUiThread(() -> {
                    if (!recovering(oldUri)) return;
                    if (videos.isEmpty()) {
                        Toast.makeText(this, "该目录没有可选的视频，请选视频所在的那一级文件夹", Toast.LENGTH_LONG).show();
                        return;
                    }
                    String[] choices = videos.stream().map(child -> child.name).toArray(String[]::new);
                    AppDialogs.builder(this).setTitle("选择原视频")
                            .setItems(choices, (d, w) -> confirmReplacement(oldUri, videos.get(w).uri, videos.get(w).name, chosenParent))
                            .setNegativeButton("取消", null).show();
                });
            } else {
                String name = LocalDocuments.displayName(app, selected);
                boolean valid = VideoBackup.isVideo(app, selected, name);
                runOnUiThread(() -> {
                    if (!recovering(oldUri)) return;
                    if (valid) confirmReplacement(oldUri, selected, name, VideoDirectory.parentOf(selected));
                    else Toast.makeText(this, "请选择原视频文件，也可改用选所在文件夹", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private boolean recovering(Uri source) { return !isFinishing() && !isDestroyed() && source.equals(uri); }

    private void confirmReplacement(Uri oldUri, Uri target, String name, Uri folder) {
        AppDialogs.builder(this).setTitle("确认重新关联")
                .setMessage(title + "\n→ " + name + "\n\n请确认这是原来的视频。关联后保留观看进度与收藏，不修改文件。")
                .setPositiveButton("确认关联", (d, w) -> {
                    if (!recovering(oldUri)) return;
                    if (history.find(oldUri) != null && !history.move(oldUri, target, name, folder)) {
                        Toast.makeText(this, "无法保存新位置的读取权限，请重新选择", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    parent = folder;
                    playlistParent = null;
                    playlist = null;
                    switchEpisode(target, true);
                }).setNegativeButton("取消", null).show();
    }

    private java.util.List<Track> availableTracks(boolean subtitle) {
        return playbackState == null ? java.util.Collections.emptyList()
                : subtitle ? playbackState.subtitles : playbackState.audio;
    }

    private boolean hasTrackChoices() {
        return availableTracks(false).size() > 1 || !availableTracks(true).isEmpty();
    }

    private void updateTrackVisibility() {
        trackButton.setVisibility(hasTrackChoices() ? View.VISIBLE : View.GONE);
    }

    private void trackMenu() {
        java.util.List<Track> audio = availableTracks(false), subs = availableTracks(true);
        if (audio.size() > 1 && !subs.isEmpty()) {
            trackDialog(AppDialogs.builder(this).setTitle("音轨与字幕").setItems(new String[]{"音轨", "字幕"},
                    (d, i) -> pickTrack(i == 1, i == 1 ? subs : audio)).setNegativeButton("取消", null).show());
        } else if (audio.size() > 1) pickTrack(false, audio);
        else if (!subs.isEmpty()) pickTrack(true, subs);
        else Toast.makeText(this, "当前视频没有可切换的音轨或字幕", Toast.LENGTH_SHORT).show();
    }

    private void pickTrack(boolean subtitle, java.util.List<Track> tracks) {
        java.util.List<Track> choices = new java.util.ArrayList<>(tracks);
        if (subtitle) choices.add(0, new Track(-1, "关闭字幕"));
        VideoPlayback session = playback;
        if (playbackState == null) return;
        final int active = subtitle ? playbackState.subtitleTrack : playbackState.audioTrack;
        String[] labels = new String[choices.size()];
        int selected = -1;
        for (int i = 0; i < choices.size(); i++) {
            Track track = choices.get(i);
            String name = track.name == null ? "" : track.name.trim();
            labels[i] = track.id < 0 ? "关闭字幕" : (subtitle ? "字幕 " : "音轨 ") + (subtitle ? i : i + 1)
                    + (name.isEmpty() || "und".equals(name) ? "" : " · " + name);
            if (track.id == active) selected = i;
        }
        trackDialog(AppDialogs.builder(this).setTitle(subtitle ? "字幕" : "音轨")
                .setSingleChoiceItems(labels, selected, (d, i) -> {
                    if (prepared && current(session)) session.selectTrack(subtitle, choices.get(i).id);
                    d.dismiss();
                }).setNegativeButton("取消", null).show());
    }

    private void trackDialog(android.app.AlertDialog dialog) {
        ui.removeCallbacks(hideBars);
        openDialogs++;
        activeDialogs.add(dialog);
        dialog.setOnDismissListener(d -> {
            activeDialogs.remove(dialog);
            openDialogs = Math.max(0, openDialogs - 1);
            scheduleHide();
        });
    }

    private void setLocked(boolean value) {
        locked = value;
        updateEpisodeButtons();
        if (value) swipeControls.cancel();
        unlock.setVisibility(value ? View.VISIBLE : View.GONE);
        setChrome(!value);
    }

    private void setChrome(boolean visible) {
        controlsVisible = visible && !locked;
        animateControls(topBar, -8);
        animateControls(bottomBar, 8);
        scheduleHide();
    }

    private void animateControls(View bar, int offset) {
        boolean wasVisible = bar.getVisibility() == View.VISIBLE;
        bar.animate().cancel();
        if (!PageMotion.animatorsEnabled(this) || !bar.isLaidOut()) {
            bar.setVisibility(controlsVisible ? View.VISIBLE : View.GONE);
            bar.setAlpha(1f);
            bar.setTranslationY(0f);
        } else if (controlsVisible) {
            if (!wasVisible) {
                bar.setVisibility(View.VISIBLE);
                bar.setAlpha(0f);
                bar.setTranslationY(dp(offset));
            }
            bar.animate().alpha(1f).translationY(0f).setDuration(225).setInterpolator(Glass.appear()).start();
        } else if (wasVisible) {
            bar.animate().alpha(0f).translationY(dp(offset)).setDuration(155).withEndAction(() -> {
                if (!controlsVisible) bar.setVisibility(View.GONE);
            }).start();
        }
    }

    private void scheduleHide() {
        ui.removeCallbacks(hideBars);
        AccessibilityManager accessibility = getSystemService(AccessibilityManager.class);
        if (foreground && controlsVisible && prepared && !dragging && playing() && openDialogs == 0
                && (accessibility == null || !accessibility.isTouchExplorationEnabled()))
            ui.postDelayed(hideBars, 3000);
    }

    private View dock(FrameLayout root, View content, int gravity, boolean horizontalSafeArea) {
        FrameLayout holder = new FrameLayout(this);
        FrameLayout.LayoutParams outer = new FrameLayout.LayoutParams(-1, -2, gravity);
        root.addView(holder, outer);
        FrameLayout.LayoutParams inset = new FrameLayout.LayoutParams(-1, -2, gravity);
        inset.setMargins(dp(10), dp(compact ? 4 : 8), dp(10), dp(compact ? 4 : 8));
        holder.addView(content, inset);
        content.setPadding(dp(5), dp(compact ? 0 : 3), dp(5), dp(compact ? 0 : 3));
        UiPreset palette = Palette.preset(this);
        content.setBackground(AppDialogs.frost(this, compact || Palette.dark(this),
                palette.isLiquidGlass() ? 24 : 18));
        if (palette.isLiquidGlass()) {
            content.setElevation(dp(8));
            content.setClipToOutline(true);
        }
        content.setClickable(true); // Empty areas of the toolbar are not taps on the picture.
        if (horizontalSafeArea) holder.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), 0, insets.getSystemWindowInsetRight(), 0);
            return insets;
        });
        return holder;
    }

    private View playButtonSlot(UiPreset palette, boolean dark) {
        FrameLayout slot = new FrameLayout(this);
        playPulse = new ControlPulse(this, palette.primary(dark), 38, 19, 3200);
        slot.addView(playPulse, new FrameLayout.LayoutParams(-1, -1));
        slot.addView(play, new FrameLayout.LayoutParams(-1, -1));
        if (palette.isLiquidGlass()) {
            play.setBackground(new android.graphics.drawable.InsetDrawable(
                    LiquidGlass.interactiveSurface(this, LiquidGlass.Material.TINTED, 24, dark, palette.primary(dark)),
                    dp(8), dp(4), dp(8), dp(4)));
        } else {
            play.setBackground(new android.graphics.drawable.InsetDrawable(
                    Ui.touch(this, palette.primary(dark), compact ? 0x30FFFFFF : Palette.press(this), 24),
                    dp(8), dp(4), dp(8), dp(4)));
        }
        play.setPadding(0, 0, 0, 0);
        return slot;
    }

    private void setKeyIcon(TextView button, int resource, boolean primary) {
        UiPreset palette = Palette.preset(this);
        boolean dark = compact || Palette.dark(this);
        android.graphics.drawable.Drawable icon = getDrawable(resource).mutate();
        icon.setTint(primary ? palette.onPrimary(dark) : palette.text(dark));
        int size = dp(primary ? 23 : 21);
        icon.setBounds(0, 0, size, size);
        SpannableString centered = new SpannableString("\ufffc");
        centered.setSpan(new ImageSpan(icon, DynamicDrawableSpan.ALIGN_BOTTOM), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(centered);
    }

    private TextView key(String text, String description, boolean primary, Runnable action) {
        UiPreset palette = Palette.preset(this);
        boolean dark = compact || Palette.dark(this);
        TextView button = Ui.text(this, text, 12, primary ? palette.onPrimary(dark) : palette.text(dark));
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(dp(48));
        button.setPadding(dp(9), 0, dp(9), 0);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setContentDescription(description);
        if (palette.isLiquidGlass()) {
            button.setBackground(LiquidGlass.interactiveSurface(this,
                    primary ? LiquidGlass.Material.TINTED : LiquidGlass.Material.FROSTED,
                    16, dark, primary ? palette.primary(dark) : 0));
        } else {
            android.graphics.drawable.GradientDrawable background = Ui.outline(this,
                    primary ? palette.primary(dark) : palette.surface(dark), palette.divider(dark), 12);
            button.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(compact ? 0x30FFFFFF : Palette.press(this)),
                    background, Ui.rect(Color.WHITE, dp(Palette.controlRadius(this)))));
        }
        button.setOnClickListener(v -> {
            if (v != favorite) PageMotion.tap(v, Palette.preset(this).primary(compact || Palette.dark(this)));
            action.run();
        });
        button.setFocusable(true);
        Anim.bindPress(button);
        return button;
    }

    private LinearLayout.LayoutParams keyParams(boolean weighted) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(weighted ? 0 : -2, dp(48), weighted ? 1f : 0f);
        lp.setMargins(dp(2), dp(compact ? 0 : 2), dp(2), dp(compact ? 0 : 2));
        return lp;
    }

    private int dp(float n) { return Ui.dp(this, n); }
}
