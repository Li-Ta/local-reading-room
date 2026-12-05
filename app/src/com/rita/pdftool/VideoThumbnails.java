package com.rita.pdftool;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.util.LruCache;
import android.util.Size;
import android.view.View;
import android.widget.AbsListView;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 本地视频缩略图加载器：内存 LRU + 磁盘缓存 + 双层 LIFO 调度 + 并发解码 + 同键去重。
 *
 * <p>磁盘解码（2 线程 LIFO）与视频抽帧（2 线程 LIFO）分离，已缓存缩略图几毫秒出图，
 * 不被慢速 {@code MediaMetadataRetriever} 阻塞；抽帧完成后先回调 UI，再异步落盘。
 */
final class VideoThumbnails {
    static final int EDGE = 320;
    private static final int DISK_LIMIT = 480;
    private static final int DISK_QUEUE_LIMIT = 48;
    private static final int EXTRACT_QUEUE_LIMIT = 32;
    private static final int DEFERRED_QUEUE_LIMIT = 24;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final AtomicInteger WRITES = new AtomicInteger();

    private static final Object QUEUE_LOCK = new Object();
    private static final ThumbQueue<String, DiskJob> DISK_QUEUE = new ThumbQueue<>(DISK_QUEUE_LIMIT);
    private static final ThumbQueue<String, ExtractJob> EXTRACT_QUEUE = new ThumbQueue<>(EXTRACT_QUEUE_LIMIT);
    private static final ThumbQueue<String, ExtractJob> DEFERRED_QUEUE = new ThumbQueue<>(DEFERRED_QUEUE_LIMIT);
    private static final Map<String, List<Target>> WAITING = new HashMap<>();
    private static volatile boolean paused = false;
    private static volatile boolean workersStarted = false;

    /** 单线程串行写盘与清空，保证 clear() 回调时磁盘确实已清空且不被在途写入覆盖 */
    private static final ExecutorService DISK_WRITE = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "video-thumb-write");
        t.setPriority(Thread.MIN_PRIORITY + 1);
        t.setDaemon(true);
        return t;
    });

    private static final List<Consumer<Boolean>> CLEAR_CALLBACKS = new ArrayList<>();
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return Math.max(1, bitmap.getAllocationByteCount()); }
    };
    private static final LruCache<String, Boolean> MISSES = new LruCache<>(256);
    private static final LruCache<String, String> ALIASES = new LruCache<>(512);
    private static final LruCache<Uri, VideoDirectory.Child> FOLDER_COVERS = new LruCache<>(128);
    private static volatile long epoch;
    private static volatile long folderEpoch;

    private VideoThumbnails() { }

    private static final class Request { volatile boolean cancelled; }

    private static final class Target {
        final WeakReference<ImageView> view;
        final Request binding;
        final long generation;

        Target(ImageView imageView, Request binding, long generation) {
            this.view = new WeakReference<>(imageView);
            this.binding = binding;
            this.generation = generation;
        }

        boolean isCancelled() {
            ImageView iv = view.get();
            return iv == null || binding.cancelled || generation != epoch;
        }
    }

    private static final class DiskJob {
        final Context context;
        final Uri uri;
        final long modified;
        final long generation;
        final boolean folder;
        final long folderGeneration;
        final Map<String, String> blocked;

        DiskJob(Context context, Uri uri, long modified, long generation,
                boolean folder, long folderGeneration, Map<String, String> blocked) {
            this.context = context;
            this.uri = uri;
            this.modified = modified;
            this.generation = generation;
            this.folder = folder;
            this.folderGeneration = folderGeneration;
            this.blocked = blocked;
        }
    }

    private static final class ExtractJob {
        final Context context;
        final Uri uri;
        final String requestKey;
        final String resolvedKey;
        final long generation;
        final boolean folder;
        final long folderGeneration;
        final Map<String, String> blocked;

        ExtractJob(Context context, Uri uri, String requestKey, String resolvedKey, long generation,
                   boolean folder, long folderGeneration, Map<String, String> blocked) {
            this.context = context;
            this.uri = uri;
            this.requestKey = requestKey;
            this.resolvedKey = resolvedKey;
            this.generation = generation;
            this.folder = folder;
            this.folderGeneration = folderGeneration;
            this.blocked = blocked;
        }
    }

    private static void ensureWorkers() {
        if (workersStarted) return;
        synchronized (VideoThumbnails.class) {
            if (workersStarted) return;
            workersStarted = true;
            for (int i = 1; i <= 2; i++) {
                Thread t = new Thread(VideoThumbnails::diskWorkerLoop, "video-thumb-disk-" + i);
                t.setPriority(Thread.NORM_PRIORITY);
                t.setDaemon(true);
                t.start();
            }
            // 2 线程并行抽帧：较单线程翻倍吞吐，同时避免同时抢占过多硬件解码器实例
            for (int i = 1; i <= 2; i++) {
                Thread t = new Thread(VideoThumbnails::extractWorkerLoop, "video-thumb-extract-" + i);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                t.setDaemon(true);
                t.start();
            }
        }
    }

    static void setPaused(boolean p) {
        synchronized (QUEUE_LOCK) {
            paused = p;
            if (!p && !DEFERRED_QUEUE.isEmpty()) {
                List<ThumbQueue.Entry<String, ExtractJob>> pending = DEFERRED_QUEUE.drainAll();
                for (int i = pending.size() - 1; i >= 0; i--) {
                    ThumbQueue.Entry<String, ExtractJob> item = pending.get(i);
                    if (!hasLiveTargetLocked(item.key)) {
                        WAITING.remove(item.key);
                        continue;
                    }
                    ThumbQueue.Entry<String, ExtractJob> evicted = EXTRACT_QUEUE.pushFront(item.key, item.value);
                    if (evicted != null) WAITING.remove(evicted.key);
                }
                QUEUE_LOCK.notifyAll();
            }
        }
    }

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

    static void trimMemory(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            MEMORY.evictAll();
        }
    }

    static void bind(ImageView view, Uri uri, long modified, boolean enabled) {
        if (!enabled || uri == null) { reset(view); return; }
        String key = documentKey(uri) + "\n" + modified;
        long generation = epoch;
        String alias = modified > 0 ? key : ALIASES.get(key);
        Bitmap cached = alias == null ? null : MEMORY.get(generation + ":" + alias);
        if (cached != null && !cached.isRecycled()) { reset(view); show(view, cached); return; }
        if (MISSES.get(key) != null) { reset(view); return; }
        ensureWorkers();
        reset(view);
        Request binding = new Request();
        view.setTag(binding);
        Context context = view.getContext().getApplicationContext();
        String waitKey = "v:" + generation + ":" + key;
        Target target = new Target(view, binding, generation);
        enqueueDisk(waitKey, target, new DiskJob(context, uri, modified, generation, false, 0, null));
    }

    static void bindFolder(ImageView view, Uri folder, Map<String, String> blocked, boolean enabled) {
        if (!enabled || folder == null) { reset(view); return; }
        long generation = epoch, folderGeneration = folderEpoch;
        VideoDirectory.Child previous = FOLDER_COVERS.get(folder);
        if (previous != null) {
            bind(view, previous.uri, previous.modified, true);
            return;
        }
        ensureWorkers();
        reset(view);
        Request binding = new Request();
        view.setTag(binding);
        Context context = view.getContext().getApplicationContext();
        String waitKey = "f:" + generation + ":" + folderGeneration + ":" + documentKey(folder);
        Target target = new Target(view, binding, generation);
        // 文件夹封面需要先找子项，直接进入抽帧/目录池（不阻塞已缓存视频的快速磁盘读取）
        enqueueExtract(waitKey, target, new ExtractJob(
                context, folder, waitKey, waitKey, generation, true, folderGeneration, blocked));
    }

    private static void enqueueDisk(String waitKey, Target target, DiskJob job) {
        synchronized (QUEUE_LOCK) {
            List<Target> list = WAITING.get(waitKey);
            if (list != null) {
                list.add(target);
                DISK_QUEUE.bump(waitKey);
                if (!EXTRACT_QUEUE.bump(waitKey)) DEFERRED_QUEUE.bump(waitKey);
                return;
            }
            list = new ArrayList<>(2);
            list.add(target);
            WAITING.put(waitKey, list);
            ThumbQueue.Entry<String, DiskJob> evicted = DISK_QUEUE.pushFront(waitKey, job);
            if (evicted != null) WAITING.remove(evicted.key);
            QUEUE_LOCK.notifyAll();
        }
    }

    private static void enqueueExtract(String waitKey, Target target, ExtractJob job) {
        synchronized (QUEUE_LOCK) {
            List<Target> list = WAITING.get(waitKey);
            if (list != null) {
                list.add(target);
                if (!EXTRACT_QUEUE.bump(waitKey)) DEFERRED_QUEUE.bump(waitKey);
                return;
            }
            list = new ArrayList<>(2);
            list.add(target);
            WAITING.put(waitKey, list);
            if (paused) {
                ThumbQueue.Entry<String, ExtractJob> evicted = DEFERRED_QUEUE.pushFront(waitKey, job);
                if (evicted != null) WAITING.remove(evicted.key);
            } else {
                ThumbQueue.Entry<String, ExtractJob> evicted = EXTRACT_QUEUE.pushFront(waitKey, job);
                if (evicted != null) WAITING.remove(evicted.key);
                QUEUE_LOCK.notifyAll();
            }
        }
    }

    private static boolean hasLiveTargetLocked(String waitKey) {
        List<Target> list = WAITING.get(waitKey);
        if (list == null || list.isEmpty()) return false;
        for (Target t : list) {
            if (!t.isCancelled()) return true;
        }
        return false;
    }

    private static boolean isCancelled(String waitKey, long generation) {
        if (generation != epoch) return true;
        synchronized (QUEUE_LOCK) {
            return !hasLiveTargetLocked(waitKey);
        }
    }

    private static void diskWorkerLoop() {
        while (true) {
            ThumbQueue.Entry<String, DiskJob> entry;
            synchronized (QUEUE_LOCK) {
                while (DISK_QUEUE.isEmpty()) {
                    try { QUEUE_LOCK.wait(); } catch (InterruptedException ignored) { }
                }
                entry = DISK_QUEUE.popFront();
            }
            if (entry == null) continue;
            final String waitKey = entry.key;
            final DiskJob job = entry.value;
            if (isCancelled(waitKey, job.generation)) {
                synchronized (QUEUE_LOCK) { WAITING.remove(waitKey); }
                continue;
            }
            try {
                String id = documentKey(job.uri);
                String request = id + "\n" + job.modified;
                String key = job.modified > 0 ? request : id + "\n" + modified(job.context, job.uri);
                Bitmap bitmap = MEMORY.get(job.generation + ":" + key);
                if (bitmap != null && bitmap.isRecycled()) bitmap = null;
                if (bitmap == null) {
                    File file = file(job.context, key);
                    if (file.isFile()) {
                        bitmap = decodeDisk(file);
                        if (bitmap == null) file.delete();
                    }
                }
                if (job.generation != epoch) {
                    synchronized (QUEUE_LOCK) { WAITING.remove(waitKey); }
                    continue;
                }
                if (bitmap != null) {
                    MEMORY.put(job.generation + ":" + key, bitmap);
                    ALIASES.put(request, key);
                    deliver(waitKey, job.generation, bitmap);
                    continue;
                }
                if (MISSES.get(request) != null) {
                    synchronized (QUEUE_LOCK) { WAITING.remove(waitKey); }
                    continue;
                }
                ExtractJob extractJob = new ExtractJob(
                        job.context, job.uri, request, key, job.generation, false, 0, null);
                synchronized (QUEUE_LOCK) {
                    if (!hasLiveTargetLocked(waitKey)) {
                        WAITING.remove(waitKey);
                        continue;
                    }
                    if (paused) {
                        ThumbQueue.Entry<String, ExtractJob> evicted = DEFERRED_QUEUE.pushFront(waitKey, extractJob);
                        if (evicted != null) WAITING.remove(evicted.key);
                    } else {
                        ThumbQueue.Entry<String, ExtractJob> evicted = EXTRACT_QUEUE.pushFront(waitKey, extractJob);
                        if (evicted != null) WAITING.remove(evicted.key);
                        QUEUE_LOCK.notifyAll();
                    }
                }
            } catch (Throwable ignored) {
                synchronized (QUEUE_LOCK) { WAITING.remove(waitKey); }
            }
        }
    }

    private static void extractWorkerLoop() {
        while (true) {
            ThumbQueue.Entry<String, ExtractJob> entry;
            synchronized (QUEUE_LOCK) {
                while (EXTRACT_QUEUE.isEmpty()) {
                    try { QUEUE_LOCK.wait(); } catch (InterruptedException ignored) { }
                }
                entry = EXTRACT_QUEUE.popFront();
            }
            if (entry == null) continue;
            final String waitKey = entry.key;
            final ExtractJob job = entry.value;
            if (isCancelled(waitKey, job.generation)) {
                synchronized (QUEUE_LOCK) { WAITING.remove(waitKey); }
                continue;
            }
            Bitmap result = null;
            try {
                if (job.folder) {
                    result = loadFolderCover(job, () -> isCancelled(waitKey, job.generation));
                } else {
                    result = extractAndCache(job.context, job.uri, job.requestKey, job.resolvedKey, job.generation);
                }
            } catch (Throwable ignored) {
                result = null;
            }
            deliver(waitKey, job.generation, result);
        }
    }

    private static Bitmap loadFolderCover(ExtractJob job, BooleanSupplier cancelled) {
        if (job.folderGeneration != folderEpoch) return null;
        ArrayDeque<Uri> queue = new ArrayDeque<>();
        Set<Uri> visited = new HashSet<>();
        queue.add(job.uri);
        int attempts = 0;
        // Limit I/O per visible folder; never crawl the entire storage just to show a cover.
        while (!queue.isEmpty() && visited.size() < 24 && attempts < 4 && !cancelled.getAsBoolean()) {
            Uri parent = queue.removeFirst();
            if (!visited.add(parent)) continue;
            try {
                List<VideoDirectory.Child> children = VideoDirectory.children(job.context, parent, job.blocked, cancelled);
                children.sort((a, b) -> Util.naturalCompare(a.name, b.name));
                for (VideoDirectory.Child child : children) {
                    if (cancelled.getAsBoolean() || attempts >= 4) break;
                    if (child.folder) {
                        if (queue.size() < 24) queue.addLast(child.uri);
                    } else {
                        attempts++;
                        Bitmap cover = loadDirect(job.context, child.uri, child.modified, job.generation);
                        if (cover != null && job.folderGeneration == folderEpoch) {
                            FOLDER_COVERS.put(job.uri, child);
                            return cover;
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) { }
        }
        return null;
    }

    private static Bitmap loadDirect(Context context, Uri uri, long modified, long generation) {
        String id = documentKey(uri);
        String request = id + "\n" + modified;
        String key = modified > 0 ? request : id + "\n" + modified(context, uri);
        Bitmap bitmap = MEMORY.get(generation + ":" + key);
        if (bitmap != null && !bitmap.isRecycled()) return bitmap;
        File file = file(context, key);
        if (file.isFile()) {
            bitmap = decodeDisk(file);
            if (bitmap == null) file.delete();
        }
        if (bitmap != null && generation == epoch) {
            MEMORY.put(generation + ":" + key, bitmap);
            ALIASES.put(request, key);
            return bitmap;
        }
        if (MISSES.get(request) != null) return null;
        return extractAndCache(context, uri, request, key, generation);
    }

    private static Bitmap extractAndCache(Context context, Uri uri, String request, String key, long generation) {
        Bitmap bitmap = MEMORY.get(generation + ":" + key);
        if (bitmap != null && !bitmap.isRecycled()) return bitmap;
        bitmap = extract(context, uri);
        if (generation != epoch) return null;
        if (bitmap != null) {
            MEMORY.put(generation + ":" + key, bitmap);
            ALIASES.put(request, key);
            final File dst = file(context, key);
            final Bitmap toSave = bitmap;
            try {
                DISK_WRITE.execute(() -> {
                    if (generation == epoch) write(dst, toSave);
                });
            } catch (Throwable ignored) { }
        } else {
            MISSES.put(request, true);
        }
        return bitmap;
    }

    private static void deliver(String waitKey, long generation, Bitmap result) {
        final List<Target> targets;
        synchronized (QUEUE_LOCK) {
            targets = WAITING.remove(waitKey);
        }
        if (result == null || targets == null || targets.isEmpty() || generation != epoch) return;
        UI.post(() -> {
            if (generation != epoch) return;
            for (Target t : targets) {
                ImageView image = t.view.get();
                if (image != null && !t.binding.cancelled && t.binding == image.getTag()) {
                    show(image, result);
                }
            }
        });
    }

    private static Bitmap decodeDisk(File file) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    }

    private static void reset(ImageView view) {
        Object old = view.getTag();
        if (old instanceof Request) ((Request) old).cancelled = true;
        view.setTag(null);
        view.setImageDrawable(null);
        view.setVisibility(View.INVISIBLE);
    }

    private static void show(ImageView view, Bitmap bitmap) {
        view.setImageBitmap(bitmap);
        view.setVisibility(View.VISIBLE);
    }

    // Use the provider's bounded thumbnail first, then try one representative frame.
    private static Bitmap extract(Context context, Uri uri) {
        if (Build.VERSION.SDK_INT >= 29 && VideoHistory.isDocument(uri)) { // api-guard: 29
            try {
                Bitmap image = context.getContentResolver().loadThumbnail(uri, new Size(EDGE, EDGE), null);
                if (image != null) return compact(fit(image));
            } catch (IOException | RuntimeException ignored) { }
        }
        // release() predates close(), so this also works on Android 7/8.
        // https://developer.android.com/reference/android/media/MediaMetadataRetriever#release()
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            if (VideoHistory.isLocalFile(uri) && uri.getPath() != null) {
                retriever.setDataSource(uri.getPath());
            } else {
                retriever.setDataSource(context, uri);
            }
            Bitmap frame;
            if (Build.VERSION.SDK_INT >= 27) { // api-guard: 27
                frame = fit(retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE));
            } else {
                // Older devices lack scaled extraction; avoid allocating huge 4K/8K frames.
                int width = positive(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                int height = positive(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                frame = width > 0 && height > 0 && width * (long) height <= 2_100_000L
                        ? fit(retriever.getFrameAtTime(-1)) : null;
            }
            return compact(frame);
        } catch (RuntimeException ignored) { return null; }
        finally {
            try { retriever.release(); } catch (IOException | RuntimeException ignored) { }
        }
    }

    private static Bitmap compact(Bitmap bitmap) {
        if (bitmap == null || bitmap.getConfig() == Bitmap.Config.RGB_565) return bitmap;
        try {
            Bitmap copy = bitmap.copy(Bitmap.Config.RGB_565, false);
            if (copy != null) {
                bitmap.recycle();
                return copy;
            }
        } catch (Throwable ignored) { }
        return bitmap;
    }

    private static int positive(String text) {
        try { return Math.max(0, Integer.parseInt(text)); }
        catch (NumberFormatException e) { return 0; }
    }

    private static Bitmap fit(Bitmap bitmap) {
        if (bitmap == null) return null;
        int w = bitmap.getWidth(), h = bitmap.getHeight(), max = Math.max(w, h);
        if (max <= EDGE) return bitmap;
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, w * EDGE / max),
                Math.max(1, h * EDGE / max), true);
        if (scaled != bitmap) bitmap.recycle();
        return scaled;
    }

    static long generation() { return epoch; }

    /** A frame already decoded by the player works even for some formats Android cannot thumbnail. */
    static void rememberFrame(Context context, Uri uri, Bitmap frame, long generation) {
        if (frame == null) return;
        Context app = context.getApplicationContext();
        String id = documentKey(uri);
        boolean queued = false;
        try {
            DISK_WRITE.execute(() -> {
                boolean used = false;
                try {
                    if (generation != epoch) return;
                    String key = id + "\n" + modified(app, uri);
                    File file = file(app, key);
                    Bitmap cached = MEMORY.get(generation + ":" + key);
                    if (cached == null && file.isFile()) {
                        cached = decodeDisk(file);
                        if (cached == null) file.delete();
                    }
                    if (generation != epoch) return;
                    if (cached == null) {
                        cached = frame;
                        used = true;
                        write(file, cached);
                    }
                    MEMORY.put(generation + ":" + key, cached);
                    ALIASES.put(id + "\n0", key);
                    MISSES.remove(key);
                    MISSES.remove(id + "\n0");
                } finally {
                    if (!used && !frame.isRecycled()) frame.recycle();
                }
            });
            queued = true;
        } catch (Throwable ignored) { }
        if (!queued && !frame.isRecycled()) frame.recycle();
    }

    static void invalidateFolderCovers() {
        ++folderEpoch;
        FOLDER_COVERS.evictAll();
    }

    static void retry() {
        invalidateFolderCovers();
        MISSES.evictAll();
        ALIASES.evictAll();
    }

    static long diskBytes(Context context) {
        File[] files = directory(context).listFiles();
        if (files == null) return 0;
        long bytes = 0;
        for (File file : files) if (file.isFile()) bytes += file.length();
        return bytes;
    }

    /** 由设置页在主线程调用。两处入口并发请求时共用一次清理。 */
    static void clear(Context context, Consumer<Boolean> done) {
        CLEAR_CALLBACKS.add(done);
        if (CLEAR_CALLBACKS.size() > 1) return;
        ++epoch;
        MEMORY.evictAll();
        retry();
        synchronized (QUEUE_LOCK) {
            DISK_QUEUE.drainAll();
            EXTRACT_QUEUE.drainAll();
            DEFERRED_QUEUE.drainAll();
            WAITING.clear();
        }
        Context app = context.getApplicationContext();
        DISK_WRITE.execute(() -> {
            boolean cleared = clearDisk(app);
            UI.post(() -> {
                List<Consumer<Boolean>> callbacks = new ArrayList<>(CLEAR_CALLBACKS);
                CLEAR_CALLBACKS.clear();
                for (Consumer<Boolean> callback : callbacks) callback.accept(cleared);
            });
        });
    }

    private static boolean clearDisk(Context context) {
        File dir = directory(context);
        File[] files = dir.listFiles();
        if (files == null) return !dir.exists();
        boolean cleared = true;
        for (File file : files) {
            if (file.isFile() && !file.delete() && file.exists()) cleared = false;
        }
        return cleared;
    }

    private static long modified(Context context, Uri uri) {
        if (VideoHistory.isLocalFile(uri)) return new File(uri.getPath()).lastModified();
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? Math.max(0, cursor.getLong(0)) : 0;
        } catch (RuntimeException e) { return 0; }
    }

    private static String documentKey(Uri uri) {
        if (VideoHistory.isLocalFile(uri)) return uri.toString();
        try { return uri.getAuthority() + ":" + DocumentsContract.getDocumentId(uri); }
        catch (IllegalArgumentException e) { return uri.toString(); }
    }

    private static File directory(Context context) { return new File(context.getCacheDir(), "video_thumbs"); }

    private static File file(Context context, String key) {
        return new File(directory(context), Prefs.keyOf(key) + ".jpg");
    }

    private static void write(File file, Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return;
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) return;
        File tmp = new File(parent, file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)) throw new IOException("JPEG failed");
            out.flush();
        } catch (IOException e) { tmp.delete(); return; }
        if (!Util.moveAtomically(tmp, file)) {
            tmp.delete();
            return;
        }
        if ((WRITES.incrementAndGet() & 15) != 0) return;
        File[] thumbnails = parent.listFiles((dir, name) -> name.endsWith(".jpg"));
        if (thumbnails == null || thumbnails.length <= DISK_LIMIT) return;
        Arrays.sort(thumbnails, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < thumbnails.length - DISK_LIMIT; i++) thumbnails[i].delete();
    }
}
