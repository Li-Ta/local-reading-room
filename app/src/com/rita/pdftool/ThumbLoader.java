package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import android.view.View;
import android.widget.AbsListView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 封面缩略图加载器：内存 LRU + 磁盘缓存 + 快速封面解码 + 双层 LIFO 调度。
 *
 * <h3>核心优化点</h3>
 * <ol>
 *   <li><b>统一规范宽度（384px）+ RGB_565</b>：文件夹拼贴、列表、网格、续读卡共用同一份
 *       内存与磁盘缩略图，不再因不同视图的 dp 换算反复渲染同一本书；RGB_565 将内存占用减半。</li>
 *   <li><b>磁盘解码与重渲染彻底分离</b>：磁盘命中走独立的 2 线程 LIFO 池（1~3ms 出图，
 *       甩动期间也照常出图），绝不被排队的冷渲染卡住；未命中走多核 LIFO 渲染池，
 *       渲染完立即回调 UI，JPEG 压缩落盘异步后置。</li>
 *   <li><b>甩动暂停 + 停稳自动续播</b>：甩动期间冷渲染暂存进有界 LIFO 延迟队列，
 *       滚动停止时自动补派当前可见项，不再漏图；脱离窗口自动复位防卡死。</li>
 *   <li><b>封面直通快路径</b>：漫画压缩包与图片目录只解码首张有效图（彻底绕过全本
 *       {@code ComicIndex} 建索引）；常规未加密 PDF 优先用系统 {@code PdfRenderer} 仅打开第 0 页，
 *       失败或加密/带壳 PDF 自动回退 Rust 引擎。</li>
 *   <li><b>主线程零 stat + 负缓存</b>：内存命中直接按 path 查找不碰文件系统，
 *       无封面/坏文件记入短期负缓存避免反复空转。</li>
 * </ol>
 */
public class ThumbLoader {

    public interface Callback {
        void onThumb(String path, Bitmap bm);
    }

    /** 统一封面宽度：兼顾 2/3 列网格清晰度与渲染速度，跨视图 100% 复用缓存 */
    private static final int CANONICAL_W = 384;
    /** 封面高宽比上限（避免长条漫画压缩成细线） */
    private static final float MAX_THUMB_RATIO = 1.6f;
    /** 磁盘缓存上限：64MB（约 2500~3500 张 384px JPEG 缩略图） */
    private static final long DISK_LIMIT_BYTES = 64L * 1024 * 1024;
    /** JPEG 质量 */
    private static final int JPEG_QUALITY = 82;
    /** 访问时间更新节流（1 小时内不重复 touch，减少闪存写放大） */
    private static final long ATIME_TOUCH_INTERVAL_MS = 3600_000L;
    /** 漫画封面单图直读字节上限（16 MB；超大单图退回流式解码） */
    private static final int MAX_COVER_READ_BYTES = 16 * 1024 * 1024;
    /** 压缩包/目录封面最多尝试前几张图（首张损坏时顺延） */
    private static final int MAX_COVER_CANDIDATES = 4;
    /** 渲染工作线程空闲释放原生引擎句柄的超时（ms） */
    private static final long IDLE_ENGINE_RELEASE_MS = 5000L;

    private static final int DISK_QUEUE_LIMIT = 48;
    private static final int RENDER_QUEUE_LIMIT = 32;
    private static final int DEFERRED_QUEUE_LIMIT = 24;

    private static LruCache<String, Bitmap> cache;
    /** 负缓存：记录无法产出封面的路径，避免反复解析无封面 EPUB / 加密文档 / 坏包 */
    private static LruCache<String, Boolean> failed;
    private static Handler ui;
    private static Context appCtx;

    private static final Object QUEUE_LOCK = new Object();
    private static final Map<String, List<Callback>> waiting = new HashMap<>();
    private static final ThumbQueue<String, Boolean> diskQueue = new ThumbQueue<>(DISK_QUEUE_LIMIT);
    private static final ThumbQueue<String, String> renderQueue = new ThumbQueue<>(RENDER_QUEUE_LIMIT);
    private static final ThumbQueue<String, String> deferredQueue = new ThumbQueue<>(DEFERRED_QUEUE_LIMIT);
    private static volatile boolean paused = false;
    private static volatile boolean workersStarted = false;

    /** 异步落盘单线程，避免 JPEG 压缩与磁盘写入阻塞 UI 回调与下一次渲染 */
    private static ExecutorService diskWritePool;
    private static final AtomicInteger CACHE_EPOCH = new AtomicInteger();
    private static final AtomicInteger ENGINE_EPOCH = new AtomicInteger();
    private static final AtomicInteger DISK_WRITES = new AtomicInteger();

    /** 首次调用时初始化（幂等）。 */
    private static synchronized void init() {
        if (cache != null) return;
        ui = new Handler(Looper.getMainLooper());
        // 预算：堆的 1/8，夹在 12MB ~ 48MB 之间（配合 RGB_565 有效容量翻倍）
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        maxKb = Math.max(12 * 1024, Math.min(48 * 1024, maxKb));
        cache = new LruCache<String, Bitmap>(maxKb) {
            @Override protected int sizeOf(String k, Bitmap b) {
                return Math.max(1, b.getByteCount() / 1024);
            }
        };
        failed = new LruCache<>(512);
        diskWritePool = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "thumb-disk-write");
                t.setPriority(Thread.MIN_PRIORITY + 1);
                t.setDaemon(true);
                return t;
            }
        });
        if (!workersStarted) {
            workersStarted = true;
            for (int i = 1; i <= 2; i++) {
                Thread t = new Thread(ThumbLoader::diskWorkerLoop, "thumb-disk-" + i);
                t.setPriority(Thread.NORM_PRIORITY);
                t.setDaemon(true);
                t.start();
            }
            int cpus = Runtime.getRuntime().availableProcessors();
            int renderThreads = Math.max(3, Math.min(6, cpus - 1));
            for (int i = 1; i <= renderThreads; i++) {
                Thread t = new Thread(ThumbLoader::renderWorkerLoop, "thumb-render-" + i);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                t.setDaemon(true);
                t.start();
            }
        }
    }

    /** 传入应用 Context 以启用磁盘缓存（在 Activity.onCreate 里调一次即可） */
    public static void attach(Context c) {
        init();
        if (c != null) appCtx = c.getApplicationContext();
    }

    /** 磁盘缓存键：路径 + 大小 + 修改时间 + 统一规范档位（仅在后台线程计算） */
    private static String diskKey(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified() + "|c" + CANONICAL_W;
    }

    /** 同步取内存缓存（主线程零文件 IO，命中返回，未命中返回 null） */
    public static Bitmap peek(String path, int targetW) {
        if (path == null || cache == null) return null;
        Bitmap bm = cache.get(path);
        return (bm != null && !bm.isRecycled()) ? bm : null;
    }

    /** 兼容旧调用 */
    public static Bitmap peek(String path) {
        return peek(path, CANONICAL_W);
    }

    /** 清掉单个路径的失败负缓存（例如加密 PDF 解锁后调用） */
    static void clearFailed(String path) {
        if (path != null && failed != null) failed.remove(path);
    }

    /** 设置「甩动中暂停冷渲染」（由列表/网格的滚动监听调用）；恢复时自动派发延迟项 */
    static void setPaused(boolean p) {
        synchronized (QUEUE_LOCK) {
            paused = p;
            if (!p && !deferredQueue.isEmpty()) {
                List<ThumbQueue.Entry<String, String>> pending = deferredQueue.drainAll();
                // 倒序压入 LIFO，让最新请求（下标 0）保持在 renderQueue 队首
                for (int i = pending.size() - 1; i >= 0; i--) {
                    ThumbQueue.Entry<String, String> item = pending.get(i);
                    if (!waiting.containsKey(item.key)) continue;
                    ThumbQueue.Entry<String, String> evicted = renderQueue.pushFront(item.key, item.value);
                    if (evicted != null) waiting.remove(evicted.key);
                }
                QUEUE_LOCK.notifyAll();
            }
        }
    }

    /** 统一为列表/网格挂载滚动暂停监听，并在脱离窗口时自动复位，防止切页卡住暂停态 */
    static void attachScrollPause(AbsListView view) {
        if (view == null) return;
        view.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int scrollState) {
                setPaused(scrollState == AbsListView.OnScrollListener.SCROLL_STATE_FLING);
            }
            @Override public void onScroll(AbsListView v, int first, int visible, int total) { }
        });
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { setPaused(false); }
        });
    }

    public static void load(final String path, final int targetW, final Callback cb) {
        load(path, targetW, cb, false);
    }

    /** The fixed resume card stays visible even when list rows are flinging. */
    static void loadVisible(String path, int targetW, Callback cb) {
        load(path, targetW, cb, true);
    }

    private static void load(final String path, final int targetW, final Callback cb, boolean visible) {
        if (path == null || path.isEmpty() || cb == null) return;
        if (isTxt(path)) return;
        if (cache == null) init();

        Bitmap hit = cache.get(path);
        if (hit != null && !hit.isRecycled()) {
            cb.onThumb(path, hit);
            return;
        }
        if (failed.get(path) != null) return;

        synchronized (QUEUE_LOCK) {
            Bitmap recheck = cache.get(path);
            if (recheck != null && !recheck.isRecycled()) {
                cb.onThumb(path, recheck);
                return;
            }
            List<Callback> existing = waiting.get(path);
            if (existing != null) {
                existing.add(cb);
                // 已在队中则提到队首，确保当前可见项优先出图
                diskQueue.bump(path);
                if (!renderQueue.bump(path)) {
                    if (visible) {
                        String dk = deferredQueue.remove(path);
                        if (dk != null) {
                            ThumbQueue.Entry<String, String> evicted = renderQueue.pushFront(path, dk);
                            if (evicted != null) waiting.remove(evicted.key);
                            QUEUE_LOCK.notifyAll();
                        }
                    } else {
                        deferredQueue.bump(path);
                    }
                }
                return;
            }
            List<Callback> created = new ArrayList<>(2);
            created.add(cb);
            waiting.put(path, created);
            ThumbQueue.Entry<String, Boolean> evicted = diskQueue.pushFront(path, visible);
            if (evicted != null) {
                waiting.remove(evicted.key);
            }
            QUEUE_LOCK.notifyAll();
        }
    }

    // ==================== 双层 LIFO 工作线程 ====================

    private static void diskWorkerLoop() {
        while (true) {
            ThumbQueue.Entry<String, Boolean> job;
            synchronized (QUEUE_LOCK) {
                while (diskQueue.isEmpty()) {
                    try { QUEUE_LOCK.wait(); } catch (InterruptedException ignored) { }
                }
                job = diskQueue.popFront();
            }
            if (job == null) continue;
            final String path = job.key;
            final boolean visible = Boolean.TRUE.equals(job.value);
            try {
                File f = new File(path);
                if (!f.exists() || (f.isFile() && f.length() == 0)) {
                    failed.put(path, Boolean.TRUE);
                    deliver(path, null);
                    continue;
                }
                String dk = diskKey(f);
                Bitmap bm = readFromDisk(dk);
                if (bm != null) {
                    cache.put(path, bm);
                    deliver(path, bm);
                    continue;
                }
                // 磁盘未命中：转交渲染池（甩动期非固定卡则暂存到延迟 LIFO 队列）
                synchronized (QUEUE_LOCK) {
                    if (!waiting.containsKey(path)) continue;
                    if (paused && !visible) {
                        ThumbQueue.Entry<String, String> evicted = deferredQueue.pushFront(path, dk);
                        if (evicted != null) waiting.remove(evicted.key);
                    } else {
                        ThumbQueue.Entry<String, String> evicted = renderQueue.pushFront(path, dk);
                        if (evicted != null) waiting.remove(evicted.key);
                        QUEUE_LOCK.notifyAll();
                    }
                }
            } catch (Throwable t) {
                android.util.Log.w("ThumbLoader", "disk lookup failed: " + path, t);
                deliver(path, null);
            }
        }
    }

    private static void renderWorkerLoop() {
        while (true) {
            ThumbQueue.Entry<String, String> job;
            synchronized (QUEUE_LOCK) {
                while (renderQueue.isEmpty()) {
                    EngineSlot slot = ENGINE_SLOT.get();
                    boolean hasEngine = slot.engine != null;
                    if (hasEngine && slot.epoch != ENGINE_EPOCH.get()) {
                        closeEngineCache();
                        hasEngine = false;
                    }
                    try {
                        if (hasEngine) {
                            QUEUE_LOCK.wait(IDLE_ENGINE_RELEASE_MS);
                            if (renderQueue.isEmpty()) closeEngineCache();
                        } else {
                            QUEUE_LOCK.wait();
                        }
                    } catch (InterruptedException ignored) { }
                }
                job = renderQueue.popFront();
            }
            if (job == null) continue;
            final String path = job.key;
            final String dk = job.value;
            final int writeEpoch = CACHE_EPOCH.get();
            Bitmap bm = null;
            try {
                Bitmap hit = cache.get(path);
                if (hit != null && !hit.isRecycled()) {
                    deliver(path, hit);
                    continue;
                }
                bm = render(path, CANONICAL_W);
                if (bm != null) {
                    cache.put(path, bm);
                } else {
                    failed.put(path, Boolean.TRUE);
                }
            } catch (Throwable t) {
                android.util.Log.w("ThumbLoader", "render failed: " + path, t);
                failed.put(path, Boolean.TRUE);
                bm = null;
            }
            // 先回调 UI 再异步写盘，消除落盘延迟对出图速度的阻塞
            deliver(path, bm);
            if (bm != null && dk != null && writeEpoch == CACHE_EPOCH.get()) {
                enqueueDiskWrite(bm, dk, writeEpoch);
            }
        }
    }

    private static void deliver(final String path, final Bitmap result) {
        final List<Callback> targets;
        synchronized (QUEUE_LOCK) {
            targets = waiting.remove(path);
        }
        if (targets == null || targets.isEmpty() || ui == null) return;
        ui.post(() -> {
            for (Callback c : targets) {
                try { c.onThumb(path, result); } catch (Throwable ignored) { }
            }
        });
    }

    private static void enqueueDiskWrite(final Bitmap bm, final String dk, final int writeEpoch) {
        ExecutorService writer = diskWritePool;
        if (writer == null) return;
        try {
            writer.execute(() -> {
                if (writeEpoch != CACHE_EPOCH.get()) return;
                writeToDisk(bm, dk);
            });
        } catch (Throwable ignored) { }
    }

    // ==================== 格式判断与封面解码 ====================

    private static boolean isTxt(String path) {
        return path != null && path.toLowerCase(Locale.US).endsWith(".txt");
    }

    private static boolean isEpub(String path) {
        return path != null && path.toLowerCase(Locale.US).endsWith(".epub");
    }

    private static boolean isJpegName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg");
    }

    /**
     * EPUB 封面缩略图（1.24.19）。
     * 没有封面返回 null，调用方继续显示「EPUB」文字标记。
     */
    private static Bitmap renderEpubCover(String path, int targetW) {
        try {
            int width = Math.max(64, Math.min(targetW, CANONICAL_W));
            byte[] raw = EpubNovelSource.readCover(new File(path));
            Bitmap bm = decodeBytesSampled(raw, width * 2, Bitmap.Config.RGB_565);
            return bm == null ? null : cropForCard(bm, width);
        } catch (Throwable t) {
            android.util.Log.w("ThumbLoader", "epub cover failed: " + path, t);
            return null;
        }
    }

    /** Decode only at display scale, including very tall or wide archive images. */
    static Bitmap decodeEpubImage(byte[] raw, int maxEdge) {
        return decodeBytesSampled(raw, maxEdge, Bitmap.Config.ARGB_8888);
    }

    private static Bitmap decodeBytesSampled(byte[] raw, int maxEdge, Bitmap.Config config) {
        if (raw == null || raw.length == 0) return null;
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;
        int sample = 1;
        int edge = Math.max(probe.outWidth, probe.outHeight);
        while (edge / sample > maxEdge) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = config;
        return BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
    }

    /** 把任意比例的封面裁/缩成卡片比例（宽 : 高 = 1 : 1.45），供列表与网格共用 */
    private static Bitmap cropForCard(Bitmap src, int targetW) {
        final float CARD_RATIO = 1.45f;
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        float srcRatio = h / (float) w;
        int cw = w, ch = h, cx = 0, cy = 0;
        if (srcRatio > CARD_RATIO) {
            // 太高：取顶部（封面标题一般在上半部）
            ch = Math.max(1, Math.round(w * CARD_RATIO));
        } else if (srcRatio < CARD_RATIO) {
            // 太宽：居中裁
            cw = Math.max(1, Math.round(h / CARD_RATIO));
            cx = (w - cw) / 2;
        }
        int outW = Math.min(targetW, cw);
        int outH = Math.max(1, Math.round(outW * CARD_RATIO));
        try {
            Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565);
            Canvas cv = new Canvas(out);
            cv.drawColor(Color.WHITE);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            cv.drawBitmap(src, new Rect(cx, cy, cx + cw, cy + ch),
                    new Rect(0, 0, outW, outH), p);
            if (!src.isRecycled()) src.recycle();
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /**
     * 图片文件夹漫画的封面快路径：O(N) 找第一张图直接解码，
     * 彻底跳过 {@code ComicIndex} 遍历整目录几百张图。
     */
    private static Bitmap renderImageFolderCover(File dir, int targetW) {
        File first = ImageFolder.firstImage(dir);
        if (first != null) {
            Bitmap bm = decodeFileCover(first, targetW);
            if (bm != null) return bm;
        }
        // 首张图损坏时顺延尝试前几张
        List<File> images = ImageFolder.list(dir);
        int tried = 0;
        for (File img : images) {
            if (first != null && first.equals(img)) continue;
            Bitmap bm = decodeFileCover(img, targetW);
            if (bm != null) return bm;
            if (++tried >= MAX_COVER_CANDIDATES) break;
        }
        return null;
    }

    /**
     * 漫画压缩包（ZIP / CBZ / 7z / CB7 / RAR / CBR）的封面快路径：
     * 只列出条目并解压首张有效图，不再为画一张封面去建全本 {@code ComicIndex}。
     */
    private static Bitmap renderComicArchiveCover(File f, int targetW) {
        File cacheDir = appCtx == null ? null : appCtx.getCacheDir();
        try (ComicSource src = ComicSource.open(f, cacheDir)) {
            int limit = Math.min(src.count(), MAX_COVER_CANDIDATES);
            for (int i = 0; i < limit; i++) {
                String name = src.name(i);
                long declared = src.length(i);
                Bitmap bm = null;
                if (declared <= 0 || declared <= MAX_COVER_READ_BYTES) {
                    byte[] raw = readEntryBytes(src, i);
                    if (raw != null) {
                        bm = decodeBytesCover(raw, name, targetW);
                    }
                }
                if (bm == null) {
                    bm = decodeStreamCover(src, i, targetW);
                }
                if (bm != null) return bm;
            }
        } catch (Throwable t) {
            if (Debug.ON) Debug.log("comic cover fast path failed: " + f.getName() + " " + t);
        }
        return null;
    }

    private static byte[] readEntryBytes(ComicSource src, int index) {
        try (InputStream in = src.open(index)) {
            long len = src.length(index);
            int initCap = (len > 0 && len <= MAX_COVER_READ_BYTES) ? (int) len : 65536;
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(initCap, 256 * 1024));
            byte[] buf = new byte[32768];
            int total = 0;
            int r;
            while ((r = in.read(buf)) > 0) {
                total += r;
                if (total > MAX_COVER_READ_BYTES) return null;
                out.write(buf, 0, r);
            }
            return total > 0 ? out.toByteArray() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap decodeFileCover(File img, int targetW) {
        if (img == null || !img.isFile() || img.length() == 0) return null;
        String filePath = img.getAbsolutePath();
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(filePath, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;

        byte ori = isJpegName(img.getName()) ? readExifOriFile(filePath) : 0;
        int sample = computeCoverSample(probe.outWidth, probe.outHeight, ori, targetW);

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = null;
        try {
            decoded = BitmapFactory.decodeFile(filePath, opts);
        } catch (OutOfMemoryError oom) {
            opts.inSampleSize = sample * 2;
            try { decoded = BitmapFactory.decodeFile(filePath, opts); } catch (Throwable ignored) { }
        }
        return formatCoverBitmap(decoded, ori, targetW);
    }

    private static Bitmap decodeBytesCover(byte[] raw, String name, int targetW) {
        if (raw == null || raw.length == 0) return null;
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;

        byte ori = isJpegName(name) ? readExifOriStream(new ByteArrayInputStream(raw)) : 0;
        int sample = computeCoverSample(probe.outWidth, probe.outHeight, ori, targetW);

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded = null;
        try {
            decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        } catch (OutOfMemoryError oom) {
            opts.inSampleSize = sample * 2;
            try { decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts); } catch (Throwable ignored) { }
        }
        return formatCoverBitmap(decoded, ori, targetW);
    }

    private static Bitmap decodeStreamCover(ComicSource src, int index, int targetW) {
        int rawW = 0, rawH = 0;
        try (InputStream in = src.open(index)) {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, probe);
            rawW = probe.outWidth;
            rawH = probe.outHeight;
        } catch (Throwable t) {
            return null;
        }
        if (rawW <= 0 || rawH <= 0) return null;
        int sample = computeCoverSample(rawW, rawH, (byte) 0, targetW);
        try (InputStream in = src.open(index)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap decoded = BitmapFactory.decodeStream(in, null, opts);
            return formatCoverBitmap(decoded, (byte) 0, targetW);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int computeCoverSample(int rawW, int rawH, byte ori, int targetW) {
        int visW = (ori == 6 || ori == 8) ? rawH : rawW;
        int visH = (ori == 6 || ori == 8) ? rawW : rawH;
        int sample = 1;
        while (visW / (sample * 2) >= targetW) sample *= 2;
        while ((long) (visW / sample) * (visH / sample) > 4_000_000L) sample *= 2;
        return sample;
    }

    private static byte readExifOriFile(String filePath) {
        try {
            return exifToCode(new ExifInterface(filePath)
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static byte readExifOriStream(InputStream in) {
        try {
            return exifToCode(new ExifInterface(in)
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static byte exifToCode(int v) {
        if (v == ExifInterface.ORIENTATION_ROTATE_90) return 6;
        if (v == ExifInterface.ORIENTATION_ROTATE_180) return 3;
        if (v == ExifInterface.ORIENTATION_ROTATE_270) return 8;
        return 0;
    }

    /** 将解码后的封面图按 EXIF 旋正并做顶部裁切（长图不压成细线），输出紧凑 RGB_565 位图 */
    private static Bitmap formatCoverBitmap(Bitmap src, byte ori, int targetW) {
        if (src == null) return null;
        int rawW = src.getWidth(), rawH = src.getHeight();
        if (rawW <= 0 || rawH <= 0) {
            src.recycle();
            return null;
        }
        boolean swapped = (ori == 6 || ori == 8);
        int visW = swapped ? rawH : rawW;
        int visH = swapped ? rawW : rawH;

        float ratio = visH / (float) visW;
        int outW = Math.min(targetW, visW);
        int outH = (ratio > MAX_THUMB_RATIO)
                ? Math.max(1, Math.round(outW * MAX_THUMB_RATIO))
                : Math.max(1, Math.round(outW * ratio));

        // 无需旋转、尺寸已合适且无需顶部裁切时直接复用，省掉一次复制
        if (ori == 0 && src.getConfig() == Bitmap.Config.RGB_565
                && rawW <= targetW && rawH <= Math.round(rawW * MAX_THUMB_RATIO) + 2) {
            return src;
        }

        int cropVisH = Math.min(visH, Math.max(1, Math.round(visW * (outH / (float) outW))));
        Rect srcRect;
        if (ori == 6) {
            srcRect = new Rect(0, 0, Math.min(rawW, cropVisH), rawH);
        } else if (ori == 8) {
            srcRect = new Rect(Math.max(0, rawW - cropVisH), 0, rawW, rawH);
        } else if (ori == 3) {
            srcRect = new Rect(0, Math.max(0, rawH - cropVisH), rawW, rawH);
        } else {
            srcRect = new Rect(0, 0, rawW, Math.min(rawH, cropVisH));
        }
        if (srcRect.width() <= 0 || srcRect.height() <= 0) {
            src.recycle();
            return null;
        }

        try {
            Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(out);
            c.drawColor(Color.WHITE);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            int rot = ori == 6 ? 90 : ori == 8 ? 270 : ori == 3 ? 180 : 0;
            float rw = srcRect.width();
            float rh = srcRect.height();
            float vw = swapped ? rh : rw;
            float vh = swapped ? rw : rh;
            float scale = Math.min(outW / vw, outH / vh);
            c.save();
            c.translate(outW / 2f, outH / 2f);
            if (rot != 0) c.rotate(rot);
            RectF dst = new RectF(-rw * scale / 2f, -rh * scale / 2f,
                    rw * scale / 2f, rh * scale / 2f);
            c.drawBitmap(src, srcRect, dst, p);
            c.restore();
            if (!src.isRecycled()) src.recycle();
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /** 检测文件头前 16 字节是否含标准 %PDF- 标记（排除带网盘 multipart 外壳的 PDF） */
    private static boolean startsWithPdfHeader(File f) {
        byte[] head = new byte[16];
        try (InputStream in = new FileInputStream(f)) {
            int n = in.read(head);
            for (int i = 0; i <= n - 5; i++) {
                if (head[i] == '%' && head[i + 1] == 'P' && head[i + 2] == 'D'
                        && head[i + 3] == 'F' && head[i + 4] == '-') {
                    return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /**
     * 标准 PDF 封面快路径：用系统 {@code PdfRenderer}（C++ PDFium）只打开第 0 页，
     * 不扫描整本页树与大纲，也不遍历其余页尺寸。
     */
    private static Bitmap renderPdfCoverFast(File f, int targetW) {
        if (!startsWithPdfHeader(f)) return null;
        ParcelFileDescriptor pfd = null;
        android.graphics.pdf.PdfRenderer renderer = null;
        android.graphics.pdf.PdfRenderer.Page pg = null;
        Bitmap argb = null;
        try {
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new android.graphics.pdf.PdfRenderer(pfd);
            if (renderer.getPageCount() <= 0) return null;
            pg = renderer.openPage(0);
            int pw = pg.getWidth(), ph = pg.getHeight();
            if (pw <= 0 || ph <= 0) return null;

            float ratio = ph / (float) pw;
            if (!(ratio > 0.05f)) ratio = 1.414f;
            int w = Math.max(64, Math.min(targetW, CANONICAL_W));
            int h = (ratio > MAX_THUMB_RATIO)
                    ? Math.max(1, (int) (w * MAX_THUMB_RATIO))
                    : Math.max(1, (int) (w * ratio));

            argb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            argb.eraseColor(Color.WHITE);
            float s = w / (float) pw;
            Matrix m = new Matrix();
            m.setScale(s, s);
            pg.render(argb, null, m, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);

            Bitmap compact = argb.copy(Bitmap.Config.RGB_565, false);
            if (compact != null) {
                argb.recycle();
                argb = null;
                return compact;
            }
            Bitmap out = argb;
            argb = null;
            return out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (argb != null) { try { argb.recycle(); } catch (Throwable ignored) { } }
            if (pg != null) { try { pg.close(); } catch (Throwable ignored) { } }
            if (renderer != null) { try { renderer.close(); } catch (Throwable ignored) { } }
            if (pfd != null) { try { pfd.close(); } catch (Throwable ignored) { } }
        }
    }

    // ==================== 磁盘缓存 ====================

    private static File diskDir() {
        if (appCtx == null) return null;
        File d = new File(appCtx.getCacheDir(), "thumbs");
        if (!d.exists() && !d.mkdirs()) return null;
        return d;
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** 键转文件名（SHA-256 前 32 位十六进制，避免路径里的特殊字符当文件名） */
    private static String hashOf(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            char[] out = new char[32];
            for (int i = 0; i < 16; i++) {
                int v = d[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            return new String(out);
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static Bitmap readFromDisk(String dk) {
        File dir = diskDir();
        if (dir == null) return null;
        File f = new File(dir, hashOf(dk) + ".jpg");
        if (!f.exists() || f.length() == 0) return null;

        try {
            // 落盘的缩略图已经是 384px 规范尺寸，单次解码直接出图（RGB_565 省一半内存）
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (bm == null) {
                f.delete();
                return null;
            }
            // 节流更新访问时间，避免每次滚动刷写文件系统元数据
            long now = System.currentTimeMillis();
            if (now - f.lastModified() > ATIME_TOUCH_INTERVAL_MS) {
                f.setLastModified(now);
            }
            return bm;
        } catch (Throwable t) {
            try { f.delete(); } catch (Throwable ignored) { }
            return null;
        }
    }

    private static void writeToDisk(Bitmap bm, String dk) {
        File dir = diskDir();
        if (dir == null || bm == null || bm.isRecycled()) return;
        File tmp = new File(dir, hashOf(dk) + ".tmp");
        File dst = new File(dir, hashOf(dk) + ".jpg");
        OutputStream os = null;
        try {
            os = new FileOutputStream(tmp);
            bm.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, os);
            os.flush();
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Throwable ignored) { }
            return;
        } finally {
            if (os != null) {
                try { os.close(); } catch (Throwable ignored) { }
            }
        }
        try {
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) {
                tmp.delete();
                return;
            }
        } catch (Throwable ignored) {
            return;
        }
        if ((DISK_WRITES.incrementAndGet() & 15) == 0) {
            trimDisk(dir);
        }
    }

    /** 超出上限就按「最后访问时间」删到 80%（加锁并跳过进行中的 .tmp 文件） */
    private static synchronized void trimDisk(File dir) {
        try {
            File[] fs = dir.listFiles((d, name) -> name.endsWith(".jpg"));
            if (fs == null || fs.length == 0) return;
            long total = 0;
            for (File f : fs) total += f.length();
            if (total <= DISK_LIMIT_BYTES) return;

            List<File> list = new ArrayList<>(Arrays.asList(fs));
            list.sort(Comparator.comparingLong(File::lastModified));
            long target = (long) (DISK_LIMIT_BYTES * 0.8);
            for (File f : list) {
                if (total <= target) break;
                long len = f.length();
                if (f.delete()) total -= len;
            }
        } catch (Throwable ignored) { }
    }

    // ==================== 按线程 PDF 引擎缓存（回退路径用） ====================

    private static final class EngineSlot {
        String key;
        PdfEngine engine;
        int epoch;
    }

    private static final ThreadLocal<EngineSlot> ENGINE_SLOT =
            new ThreadLocal<EngineSlot>() {
                @Override protected EngineSlot initialValue() { return new EngineSlot(); }
            };

    private static String engineKey(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    /** 关掉当前线程缓存的引擎（清缓存 / 线程空闲 / 退出前调用） */
    static void closeEngineCache() {
        EngineSlot slot = ENGINE_SLOT.get();
        if (slot.engine != null) {
            try { slot.engine.close(); } catch (Throwable ignored) { }
            slot.engine = null;
            slot.key = null;
        }
    }

    /** 推进代际并唤醒空闲工作线程释放各自 ThreadLocal 里残留的 PdfEngine。 */
    private static void invalidateWorkerEngines() {
        ENGINE_EPOCH.incrementAndGet();
        synchronized (QUEUE_LOCK) {
            QUEUE_LOCK.notifyAll();
        }
    }

    /** 响应系统内存回收：清内存位图缓存并释放工作线程滞留的引擎句柄。 */
    public static void trimMemory(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            if (cache != null) cache.evictAll();
            invalidateWorkerEngines();
        }
    }

    /** 渲染各类本地书籍封面（优先走各格式封面直通快路径，必要时回退完整 PdfEngine） */
    private static Bitmap render(String path, int targetW) {
        if (isTxt(path)) return null;
        if (isEpub(path)) return renderEpubCover(path, targetW);

        File f = new File(path);
        if (!f.exists() || (f.isFile() && f.length() == 0)) return null;

        // 1) 图片文件夹漫画：O(N) 找首图直解，不建全本 ComicIndex
        if (f.isDirectory()) {
            return renderImageFolderCover(f, targetW);
        }
        // 2) 单张图片文件
        if (ImageFolder.isImageName(path)) {
            return decodeFileCover(f, targetW);
        }
        // 3) 漫画压缩包（ZIP / CBZ / 7z / CB7 / RAR / CBR）：只解首张图，不建全本 ComicIndex
        if (ComicSource.isComicName(path) || ComicSource.looksLikeComic(f)) {
            return renderComicArchiveCover(f, targetW);
        }
        // 4) 标准未加密 PDF：系统 PdfRenderer 只开第 0 页（C++ PDFium，不扫整本页树）
        if (PdfEngine.rememberedPassword(path).isEmpty()) {
            Bitmap fast = renderPdfCoverFast(f, targetW);
            if (fast != null) return fast;
        }
        // 5) 回退完整 PdfEngine（覆盖加密 PDF、带 multipart 外壳 PDF 及系统引擎拒收的 PDF）
        return renderWithPdfEngine(f, path, targetW);
    }

    private static Bitmap renderWithPdfEngine(File f, String path, int targetW) {
        PdfEngine engine = null;
        Bitmap bm = null;
        boolean borrowed = false;
        String ekey = null;
        try {
            ekey = engineKey(f);
            EngineSlot slot = ENGINE_SLOT.get();
            int curEpoch = ENGINE_EPOCH.get();
            if (slot.engine != null && slot.epoch == curEpoch
                    && ekey.equals(slot.key) && slot.engine.pageCount() > 0) {
                engine = slot.engine;
                borrowed = true;
            } else {
                if (slot.engine != null) {
                    try { slot.engine.close(); } catch (Throwable ignored) { }
                    slot.engine = null;
                    slot.key = null;
                }
                engine = PdfEngine.open(path);
            }
            if (engine == null || engine.pageCount() <= 0) return null;

            float ratio = engine.pageRatio(0);
            if (!(ratio > 0.05f)) ratio = 1.414f;

            int w = Math.max(64, Math.min(targetW, CANONICAL_W));
            float fullH = w * ratio;
            int h = (fullH > w * MAX_THUMB_RATIO)
                    ? Math.max(1, (int) (w * MAX_THUMB_RATIO))
                    : Math.max(1, (int) fullH);

            if ((long) w * h > 1_200_000L) {
                float k = (float) Math.sqrt(1_200_000.0 / ((double) w * h));
                w = Math.max(1, (int) (w * k));
                h = Math.max(1, (int) (h * k));
            }

            bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);

            if (!engine.renderThumb(0, bm)) {
                if (!engine.render(0, bm)) {
                    bm.recycle();
                    return null;
                }
            }
            Bitmap compact = bm.copy(Bitmap.Config.RGB_565, false);
            if (compact != null) {
                bm.recycle();
                bm = null;
                return compact;
            }
            Bitmap out = bm;
            bm = null;
            return out;
        } catch (Throwable t) {
            android.util.Log.e("ThumbLoader", "render thumb failed for " + path + ": " + t, t);
            if (bm != null) {
                try { bm.recycle(); } catch (Throwable ignored) { }
            }
            return null;
        } finally {
            if (engine != null && !borrowed) {
                EngineSlot slot = ENGINE_SLOT.get();
                if (slot.engine == null && ekey != null) {
                    slot.key = ekey;
                    slot.engine = engine;
                    slot.epoch = ENGINE_EPOCH.get();
                    engine = null;
                }
            }
            if (engine != null) {
                try { engine.close(); } catch (Throwable ignored) { }
            }
        }
    }

    /** 清空缓存（内存 + 负缓存 + 队列 + 磁盘 + 工作线程引擎缓存） */
    public static void clear() {
        CACHE_EPOCH.incrementAndGet();
        if (cache != null) cache.evictAll();
        if (failed != null) failed.evictAll();
        synchronized (QUEUE_LOCK) {
            diskQueue.drainAll();
            renderQueue.drainAll();
            deferredQueue.drainAll();
            waiting.clear();
        }
        closeEngineCache();
        invalidateWorkerEngines();
        File dir = diskDir();
        if (dir != null) {
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) { try { f.delete(); } catch (Throwable ignored) { } }
        }
    }

    /** 磁盘缓存占用（字节），设置页显示用 */
    public static long diskBytes() {
        File dir = diskDir();
        if (dir == null) return 0;
        File[] fs = dir.listFiles();
        if (fs == null) return 0;
        long n = 0;
        for (File f : fs) n += f.length();
        return n;
    }
}
