package com.rita.pdftool;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IVLCVout;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Owns the file descriptor and both possible decoders on one serial worker. */
final class VideoPlayback {
    enum Failure { MISSING, PERMISSION, PLAYLIST, DECODE }

    interface Listener {
        void onTitle(VideoPlayback session, String name);
        void onWaitingForPlay(VideoPlayback session);
        void onState(VideoPlayback session, State state);
        void onAspect(VideoPlayback session, double aspect);
        void onEnd(VideoPlayback session);
        void onFailure(VideoPlayback session, Failure error);
    }

    static final class Track {
        final int id;
        final String name;
        Track(int id, String name) { this.id = id; this.name = name; }
    }

    static final class State {
        final int duration, position, audioTrack, subtitleTrack, seekSerial;
        final boolean playing, seekable;
        final List<Track> audio, subtitles;
        State(int duration, int position, boolean playing, boolean seekable,
              List<Track> audio, List<Track> subtitles, int audioTrack, int subtitleTrack, int seekSerial) {
            this.duration = duration; this.position = position;
            this.playing = playing; this.seekable = seekable;
            this.audio = audio; this.subtitles = subtitles;
            this.audioTrack = audioTrack; this.subtitleTrack = subtitleTrack;
            this.seekSerial = seekSerial;
        }
    }

    private static final class EngineThread {
        static final Handler IO;
        static {
            HandlerThread thread = new HandlerThread("video-engine", android.os.Process.THREAD_PRIORITY_DISPLAY);
            thread.start();
            IO = new Handler(thread.getLooper());
        }
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Uri uri;
    private final Surface picture;
    private final Listener listener;
    private final String title;
    private int lastPosition;
    private volatile boolean cancelled;
    private volatile boolean wantsPlay;
    private float rate;
    private int width, height;
    private AssetFileDescriptor descriptor;
    private android.media.MediaPlayer platform;
    private MediaPlayer player;
    private LibVLC vlc;
    private boolean ready, ended, fastPath, waitingForPlay;
    private boolean trackDirty = true;
    private List<Track> audio = Collections.emptyList(), subtitles = Collections.emptyList();
    private int selectedAudio = -1, selectedSubtitle = -1;
    private int seekTarget = -1;
    private int seekFrom = -1;
    private final java.util.concurrent.atomic.AtomicInteger nextSeekSerial = new java.util.concurrent.atomic.AtomicInteger();
    private final Object seekLock = new Object();
    private int queuedSeekTarget = -1;
    private int queuedSeekSerial;
    private int handledSeekSerial;
    private int lastPlayingPosition = -1;
    private int knownDuration;
    private long seekDeadline, openedAt;
    private final Runnable tick = this::sample;
    private final Runnable runQueuedSeek = this::drainQueuedSeek;

    VideoPlayback(Context context, Uri uri, String title, Surface picture,
                  int width, int height, int resume, boolean autoplay, float rate, Listener listener) {
        app = context.getApplicationContext();
        this.uri = uri;
        this.title = title;
        this.picture = picture;
        this.width = width;
        this.height = height;
        lastPosition = resume;
        wantsPlay = autoplay;
        this.rate = rate;
        this.listener = listener;
    }

    void start() { post(this::open); }

    void close() {
        if (cancelled) return;
        cancelled = true;
        wantsPlay = false;
        EngineThread.IO.removeCallbacks(tick);
        EngineThread.IO.removeCallbacks(runQueuedSeek);
        // Never wait for native stop/release from a lifecycle or SurfaceHolder callback.
        EngineThread.IO.post(this::release);
    }

    private void post(Runnable command) {
        EngineThread.IO.post(() -> {
            if (cancelled) return;
            try { command.run(); }
            catch (RuntimeException | LinkageError error) { fail(Failure.DECODE, error); }
        });
    }

    private void emit(Runnable event) {
        UI.post(() -> { if (!cancelled) event.run(); });
    }

    private void open() {
        openedAt = SystemClock.uptimeMillis();
        try {
            if (VideoHistory.isLocalFile(uri)) {
                if (!Util.hasAllFiles(app)) { fail(Failure.PERMISSION, null); return; }
                if (!new File(uri.getPath()).isFile()) { fail(Failure.MISSING, null); return; }
            }
            String name = VideoHistory.isDocument(uri) ? LocalDocuments.displayName(app, uri) : title;
            if (name == null || name.trim().isEmpty()) name = title;
            String displayName = name;
            if (cancelled) return;
            emit(() -> listener.onTitle(this, displayName));
            if (VideoFormats.isPlaylist(displayName)) { fail(Failure.PLAYLIST, null); return; }
            String extension = VideoFormats.extension(displayName);
            descriptor = app.getContentResolver().openAssetFileDescriptor(uri, "r");
            if (descriptor == null) throw new FileNotFoundException("No local file descriptor");
            if (cancelled) return;
            // Android's decoder starts common local containers without first initializing VLC.
            fastPath = "mp4".equals(extension) || "m4v".equals(extension) || "3gp".equals(extension)
                    || "webm".equals(extension);
            if (fastPath) {
                try { openPlatform(); }
                catch (IOException | RuntimeException e) { fallback(); }
            } else openVlc();
            if (!cancelled && !waitingForPlay) EngineThread.IO.post(tick);
        } catch (SecurityException e) { fail(Failure.PERMISSION, e); }
        catch (FileNotFoundException e) { fail(Failure.MISSING, e); }
        catch (RuntimeException | LinkageError e) { fail(Failure.DECODE, e); }
    }

    private void openPlatform() throws IOException {
        android.media.MediaPlayer mp = new android.media.MediaPlayer();
        platform = mp;
        mp.setSurface(picture);
        mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build());
        mp.setOnVideoSizeChangedListener((p, w, h) -> {
            if (current(mp) && w > 0 && h > 0) emit(() -> listener.onAspect(this, w / (double) h));
        });
        mp.setOnPreparedListener(p -> post(() -> {
            if (!current(mp) || ended) return;
            try {
                if (mp.getVideoWidth() <= 0 || mp.getVideoHeight() <= 0 || hasPlatformSubtitles(mp)) { fallback(); return; }
                emitAspect(mp.getVideoWidth(), mp.getVideoHeight(), 1, 1);
                becomeReady();
            } catch (RuntimeException e) { fallback(); }
        }));
        mp.setOnCompletionListener(p -> post(() -> { if (current(mp)) completed(); }));
        mp.setOnSeekCompleteListener(p -> post(() -> {
            if (!current(mp) || ended) return;
            boolean hasQueued;
            synchronized (seekLock) { hasQueued = queuedSeekTarget >= 0; }
            if (hasQueued) return;
            seekTarget = -1;
            seekFrom = -1;
            if (wantsPlay && !ended && rate != 1f) applyRate();
            if (ready && !ended) {
                publish();
                scheduleTick();
            }
        }));
        mp.setOnErrorListener((p, what, extra) -> {
            post(() -> { if (current(mp)) fallback(); });
            return true;
        });
        long length = descriptor.getLength();
        if (length < 0) mp.setDataSource(descriptor.getFileDescriptor());
        else mp.setDataSource(descriptor.getFileDescriptor(), descriptor.getStartOffset(), length);
        // https://developer.android.com/reference/android/media/MediaPlayer#prepareAsync()
        mp.prepareAsync();
    }

    private boolean current(android.media.MediaPlayer mp) { return !cancelled && platform == mp; }

    private static boolean hasPlatformSubtitles(android.media.MediaPlayer mp) {
        for (android.media.MediaPlayer.TrackInfo info : mp.getTrackInfo()) {
            int type = info.getTrackType();
            if (type == android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                    || type == android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT) return true;
        }
        return false;
    }

    private void fallback() {
        if (cancelled || ended) return;
        int total = length();
        int observed = Math.max(lastPlayingPosition, lastPosition);
        if (seekTarget >= 0) observed = Math.max(observed, seekTarget);
        // 平台解码器在片尾 EOS 边缘偶发报错时，直接按播完结束，避免切 VLC 从头重播当前视频。
        if (ready && VideoCompletion.reachedEnd(total, observed, rate)) {
            completed();
            return;
        }
        releasePlatform();
        fastPath = ready = false;
        lastPlayingPosition = -1;
        knownDuration = 0;
        trackDirty = true;
        // 重新打开文件描述符，避免前一个解码器残留文件游标偏移。
        if (descriptor != null) {
            try { descriptor.close(); } catch (IOException ignored) { }
            descriptor = null;
        }
        try {
            descriptor = app.getContentResolver().openAssetFileDescriptor(uri, "r");
            if (descriptor == null) throw new FileNotFoundException("No local file descriptor");
            if (cancelled) return;
            openVlc();
        } catch (SecurityException e) { fail(Failure.PERMISSION, e); }
        catch (FileNotFoundException e) { fail(Failure.MISSING, e); }
        catch (RuntimeException | LinkageError e) { fail(Failure.DECODE, e); }
    }

    private void openVlc() {
        if (cancelled) return;
        vlc = new LibVLC(app, new ArrayList<>(Arrays.asList(
                "--no-video-title-show", "--no-lua", "--file-caching=150")));
        if (cancelled) return;
        MediaPlayer mp = new MediaPlayer(vlc);
        player = mp;
        IVLCVout out = mp.getVLCVout();
        // Supply raw Surfaces, not Views: libVLC must not run its blocking detach from a UI-side surface callback.
        // https://code.videolan.org/videolan/libvlcjni
        out.setVideoSurface(picture, null);
        // With two raw Surfaces this AAR marks both ready on the first attach, then throws on the
        // second. Use VLC's single-surface path, which composites subtitles into the picture.
        // https://mailman.videolan.org/pipermail/vlc-commits/2019-December/058517.html
        out.attachViews((vout, w, h, visibleW, visibleH, sarN, sarD) -> emitAspect(visibleW, visibleH, sarN, sarD));
        out.setWindowSize(width, height);
        mp.setEventListener(event -> {
            // The AAR delivers events on the main looper. Return immediately; query state on the worker.
            int type = event.type;
            post(() -> {
                if (player != mp) return;
                switch (type) {
                    case MediaPlayer.Event.EndReached: completed(); break;
                    case MediaPlayer.Event.EncounteredError: fail(Failure.DECODE, null); break;
                    case MediaPlayer.Event.ESAdded:
                    case MediaPlayer.Event.ESDeleted:
                    case MediaPlayer.Event.ESSelected: trackDirty = true; break;
                    default: break;
                }
            });
        });
        Media media = new Media(vlc, descriptor);
        try {
            media.setHWDecoderEnabled(true, false);
            mp.setMedia(media);
        } finally { media.release(); }
        // LibVLC starts output as soon as play() is called. Waiting for a video track
        // before pausing can leak sound, particularly if the file has no video track.
        if (cancelled) return;
        if (!wantsPlay) {
            waitingForPlay = true;
            emit(() -> listener.onWaitingForPlay(this));
        } else mp.play();
    }

    private void emitAspect(int w, int h, int sarN, int sarD) {
        if (w <= 0 || h <= 0) return;
        double aspect = w / (double) h * (sarN > 0 && sarD > 0 ? sarN / (double) sarD : 1d);
        emit(() -> listener.onAspect(this, aspect));
    }

    private void sample() {
        if (cancelled || waitingForPlay) return;
        try {
            if (!ready && player != null && player.isPlaying() && player.getVideoTracksCount() > 0
                    && (lastPosition == 0 || player.isSeekable() || player.getTime() >= 800)) becomeReady();
            if (!ready && fastPath && SystemClock.uptimeMillis() - openedAt > 3500) fallback();
            if (ready && !ended) publish();
        } catch (RuntimeException | LinkageError e) { fail(Failure.DECODE, e); }
        boolean needPoll = !waitingForPlay && (!ready || (!ended && (wantsPlay || seekTarget >= 0)));
        if (!cancelled && needPoll && (platform != null || player != null)) {
            EngineThread.IO.postDelayed(tick, VideoSeek.pollDelayMs(ready, seekTarget >= 0));
        }
    }

    private void scheduleTick() {
        EngineThread.IO.removeCallbacks(tick);
        boolean needPoll = !waitingForPlay && (!ready || (!ended && (wantsPlay || seekTarget >= 0)));
        if (!cancelled && needPoll && (platform != null || player != null)) {
            EngineThread.IO.postDelayed(tick, VideoSeek.pollDelayMs(ready, seekTarget >= 0));
        }
    }

    private void wakeTick() {
        EngineThread.IO.removeCallbacks(tick);
        if (!cancelled && (platform != null || player != null)) EngineThread.IO.post(tick);
    }

    private void becomeReady() {
        if (cancelled || ready) return;
        ready = true;
        int total = length();
        if (lastPosition > 0 && (total == 0 || lastPosition < total) && canSeek()) seekNow(lastPosition);
        applyPlayback();
        publish();
    }

    private void publish() {
        if (trackDirty) readTracks();
        int current = millis(platform != null ? platform.getCurrentPosition() : player.getTime());
        boolean playing = !ended && (platform != null ? platform.isPlaying() : player.isPlaying());
        if (seekTarget >= 0) {
            boolean done = platform != null
                    ? SystemClock.uptimeMillis() >= seekDeadline
                    : VideoSeek.settled(seekFrom, seekTarget, current, SystemClock.uptimeMillis(), seekDeadline);
            if (done) {
                seekTarget = -1;
                seekFrom = -1;
            } else {
                current = seekTarget;
            }
        }
        // An optimistic seek target isn't evidence that the video played to that point.
        if (playing && seekTarget < 0) lastPlayingPosition = current;
        lastPosition = current;
        State state = new State(length(), current, playing, canSeek(), audio, subtitles,
                selectedAudio, selectedSubtitle, handledSeekSerial);
        emit(() -> listener.onState(this, state));
    }

    private int length() {
        int duration = millis(platform != null ? platform.getDuration() : player.getLength());
        if (duration > 0) knownDuration = duration;
        return knownDuration;
    }
    private boolean canSeek() { return platform != null ? platform.getDuration() > 0 : player.isSeekable(); }
    private static int millis(long value) { return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, value)); }

    private void completed() {
        if (!ready) { fail(Failure.DECODE, null); return; }
        if (ended) return;
        int total = length();
        int live = 0;
        try {
            live = millis(platform != null ? platform.getCurrentPosition() : player != null ? player.getTime() : 0);
        } catch (RuntimeException ignored) { }
        int observed = Math.max(lastPlayingPosition, live);
        if (seekTarget >= 0) observed = Math.max(observed, seekTarget);
        // Android completion and VLC EndReached report the end of the decoded stream, not
        // whether a truncated stream actually reached the advertised runtime.
        // https://developer.android.com/reference/android/media/MediaPlayer.OnCompletionListener
        if (!VideoCompletion.reachedEnd(total, observed, rate)) {
            fail(Failure.DECODE, null);
            return;
        }
        ended = true;
        wantsPlay = false;
        EngineThread.IO.removeCallbacks(tick);
        EngineThread.IO.removeCallbacks(runQueuedSeek);
        synchronized (seekLock) { queuedSeekTarget = -1; }
        emit(() -> listener.onEnd(this));
    }

    void play(boolean value) {
        wantsPlay = value;
        post(() -> {
            if (waitingForPlay && wantsPlay && player != null) {
                waitingForPlay = false;
                player.play();
                wakeTick();
            } else if (ready && !ended) {
                applyPlayback();
                publish();
                if (wantsPlay) wakeTick();
            }
        });
    }

    private void applyPlayback() {
        if (cancelled) return;
        if (player != null) {
            player.setRate(rate);
            if (wantsPlay) player.play(); else if (player.isPlaying()) player.pause();
        } else if (wantsPlay) {
            platform.start();
            applyRate();
        } else if (platform.isPlaying()) platform.pause();
    }

    private void applyRate() {
        if (cancelled || ended || !ready) return;
        if (player != null) player.setRate(rate);
        else if (platform != null && wantsPlay && platform.isPlaying()) {
            try {
                android.media.PlaybackParams params = platform.getPlaybackParams();
                if (params.getSpeed() != rate) platform.setPlaybackParams(params.setSpeed(rate));
            } catch (IllegalArgumentException | IllegalStateException ignored) { }
        }
    }

    void setRate(float value) { post(() -> { rate = value; if (ready && !ended) applyRate(); }); }

    int seek(int target) {
        int serial = nextSeekSerial.incrementAndGet();
        synchronized (seekLock) {
            queuedSeekTarget = Math.max(0, target);
            queuedSeekSerial = serial;
        }
        EngineThread.IO.removeCallbacks(runQueuedSeek);
        EngineThread.IO.post(runQueuedSeek);
        return serial;
    }

    private void drainQueuedSeek() {
        if (cancelled) return;
        int target, serial;
        synchronized (seekLock) {
            if (queuedSeekTarget < 0) return;
            target = queuedSeekTarget;
            serial = queuedSeekSerial;
            queuedSeekTarget = -1;
        }
        try {
            handledSeekSerial = Math.max(handledSeekSerial, serial);
            if (ready && !ended && canSeek()) {
                seekNow(target);
                publish();
                scheduleTick();
            }
        } catch (RuntimeException | LinkageError error) { fail(Failure.DECODE, error); }
    }

    private void seekNow(int target) {
        int duration = length();
        seekFrom = millis(platform != null ? platform.getCurrentPosition() : player.getTime());
        lastPlayingPosition = -1;
        seekTarget = Math.max(0, duration > 0 ? Math.min(duration - 1, target) : target);
        seekDeadline = SystemClock.uptimeMillis() + VideoSeek.SEEK_TIMEOUT_MS;
        if (platform != null) {
            // api-guard: 26 — https://developer.android.com/reference/android/media/MediaPlayer#seekTo(long,int)
            // 优先定位到最近关键帧，避免高倍速拖动进度条时解码器逐帧追赶整段 GOP 造成卡顿。
            if (android.os.Build.VERSION.SDK_INT >= 26) platform.seekTo(seekTarget, android.media.MediaPlayer.SEEK_CLOSEST_SYNC);
            else platform.seekTo(seekTarget);
        } else if (player.setTime(seekTarget, true) < 0) {
            seekTarget = -1;
            seekFrom = -1;
        }
    }

    void resize(int w, int h) {
        post(() -> {
            width = w; height = h;
            if (player != null) player.getVLCVout().setWindowSize(w, h);
        });
    }

    /** 设置 LibVLC 输出宽高比（null 表示按源比例）。 */
    void setAspectRatio(String ratio) {
        post(() -> {
            if (player != null) player.setAspectRatio(ratio);
        });
    }

    private void readTracks() {
        trackDirty = false;
        if (player != null) {
            audio = tracks(player.getAudioTracks());
            subtitles = tracks(player.getSpuTracks());
            selectedAudio = player.getAudioTrack();
            selectedSubtitle = player.getSpuTrack();
        } else {
            List<Track> list = new ArrayList<>();
            android.media.MediaPlayer.TrackInfo[] info = platform.getTrackInfo();
            for (int i = 0; i < info.length; i++) if (info[i].getTrackType() == android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                list.add(new Track(i, info[i].getLanguage()));
            audio = list;
            subtitles = Collections.emptyList();
            selectedAudio = platform.getSelectedTrack(android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
            selectedSubtitle = -1;
        }
    }

    private static List<Track> tracks(MediaPlayer.TrackDescription[] input) {
        List<Track> result = new ArrayList<>();
        if (input != null) for (MediaPlayer.TrackDescription t : input) if (t.id >= 0) result.add(new Track(t.id, t.name));
        return result;
    }

    void selectTrack(boolean subtitle, int id) {
        post(() -> {
            if (!ready || ended) return;
            try {
                if (player != null) {
                    if (subtitle) player.setSpuTrack(id); else player.setAudioTrack(id);
                } else if (!subtitle) platform.selectTrack(id);
            } catch (RuntimeException ignored) { }
            trackDirty = true;
            publish();
        });
    }

    private void fail(Failure error, Throwable detail) {
        if (detail != null) android.util.Log.w("LocalVideo", "Video engine failure: " + error, detail);
        // Post failure before native cleanup, which may wait for the decoder/provider.
        emit(() -> listener.onFailure(this, error));
        release();
    }

    private void releasePlatform() {
        android.media.MediaPlayer old = platform;
        platform = null;
        if (old != null) try { old.release(); } catch (RuntimeException ignored) { }
    }

    private void release() {
        EngineThread.IO.removeCallbacks(tick);
        EngineThread.IO.removeCallbacks(runQueuedSeek);
        synchronized (seekLock) { queuedSeekTarget = -1; }
        releasePlatform();
        if (player != null) {
            MediaPlayer old = player;
            player = null;
            try { old.setEventListener(null); old.stop(); }
            catch (RuntimeException | LinkageError ignored) { }
            try { old.getVLCVout().detachViews(); } catch (RuntimeException | LinkageError ignored) { }
            try { old.release(); } catch (RuntimeException | LinkageError ignored) { }
        }
        if (vlc != null) {
            try { vlc.release(); } catch (RuntimeException | LinkageError ignored) { }
            vlc = null;
        }
        if (descriptor != null) {
            try { descriptor.close(); } catch (IOException ignored) { }
            descriptor = null;
        }
        ready = false;
    }
}
