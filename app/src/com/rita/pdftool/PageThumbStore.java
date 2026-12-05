package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「缩略图导航」用的逐页小图：单工作线程 + 有界 LIFO 队列 + 甩动暂停续播 + RGB_565 紧凑缓存。
 *
 * <h3>为什么用 LIFO + 甩动暂停</h3>
 * 大文档（上千页）在页面总览快速滚动时，FIFO 队列会积压上百个已滚出屏幕的旧页，
 * 停下来后当前可见页要等很久才出图。改用有界 LIFO（最新请求排队首，超量淘汰最老离屏页）
 * 并在甩动期间暂存冷渲染、停稳即派发，确保当前屏优先出图。
 *
 * <h3>PDF 渲染快路径</h3>
 * 仍保持同一线程创建/使用/关闭引擎的硬约定；对常规未加密 PDF，在 {@code RustEngine}
 * 快速拿到全本页比例后，优先用同线程的系统 {@code PdfRenderer}（C++ PDFium）逐页渲染缩略图，
 * 失败自动回退 {@code engine.renderThumb}。
 */
public final class PageThumbStore {

    /** 宽高比上限：超高页面只显示顶部这一段 */
    private static final float MAX_ASPECT = 1.5f;
    /** 内存里最多留多少张（配合 RGB_565 内存减半，可留约 4~5 屏余量） */
    private static final int MAX_ENTRIES = 72;
    private static final int QUEUE_LIMIT = 36;
    private static final int DEFERRED_LIMIT = 24;

    private final Context ctx;
    private final String path;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Object lock = new Object();
    private final ThumbQueue<Integer, Integer> renderQueue = new ThumbQueue<>(QUEUE_LIMIT);
    private final ThumbQueue<Integer, Integer> deferredQueue = new ThumbQueue<>(DEFERRED_LIMIT);
    private final Map<Integer, List<Callback>> inFlight = new HashMap<>();
    private Runnable openTask;
    private boolean paused;
    private Thread workerThread;

    /**
     * LRU：accessOrder=true，最新访问的排最后。
     * 只淘汰、不主动 recycle（主线程可能正在绘制该位图）。
     */
    private final LinkedHashMap<Integer, Bitmap> cache =
            new LinkedHashMap<Integer, Bitmap>(48, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<Integer, Bitmap> e) {
                    return size() > MAX_ENTRIES;
                }
            };

    private volatile PdfEngine engine;
    /** 仅在 workerThread 上创建、使用和关闭的系统 PDFium 渲染器（常规未加密 PDF 加速） */
    private android.graphics.pdf.PdfRenderer fastRenderer;
    private ParcelFileDescriptor fastPfd;
    private volatile int pageCount;
    private volatile float[] ratios; // 每页高宽比；只在后台线程写，主线程只读
    private int targetW = 300;       // 缩略图位图宽度，由网格视图按屏宽设定
    private volatile boolean closed;

    public interface Callback { void onThumb(int page, Bitmap bm); }
    public interface Callback2 { void onReady(boolean ok); }

    private static final java.util.Set<PageThumbStore> LIVE =
            java.util.Collections.newSetFromMap(
                    new java.util.WeakHashMap<PageThumbStore, Boolean>());

    /** 清掉所有存活实例的内存缓存 */
    public static void trimMemory(int level) {
        java.util.Set<PageThumbStore> snapshot;
        synchronized (LIVE) {
            snapshot = new java.util.HashSet<>(LIVE);
        }
        for (PageThumbStore st : snapshot) {
            st.clearMemoryCache();
        }
    }

    private void clearMemoryCache() {
        synchronized (cache) {
            cache.clear();
        }
    }

    public PageThumbStore(Context c, String path) {
        this.ctx = c.getApplicationContext();
        this.path = path;
        synchronized (LIVE) {
            LIVE.add(this);
        }
    }

    private void ensureWorkerLocked() {
        if (workerThread != null || closed) return;
        workerThread = new Thread(this::workerLoop, "page-thumbs");
        workerThread.setPriority(Thread.NORM_PRIORITY - 1);
        workerThread.setDaemon(true);
        workerThread.start();
    }

    private void workerLoop() {
        try {
            while (true) {
                Runnable toOpen = null;
                ThumbQueue.Entry<Integer, Integer> job = null;
                synchronized (lock) {
                    while (!closed && openTask == null && renderQueue.isEmpty()) {
                        try { lock.wait(); } catch (InterruptedException ignored) { }
                    }
                    if (closed) break;
                    if (openTask != null) {
                        toOpen = openTask;
                        openTask = null;
                    } else {
                        job = renderQueue.popFront();
                    }
                }
                if (toOpen != null) {
                    toOpen.run();
                    continue;
                }
                if (job == null) continue;
                runRenderJob(job.key, job.value);
            }
        } finally {
            closeEnginesOnWorker();
        }
    }

    private void runRenderJob(final int page, final int w) {
        Bitmap bm = null;
        List<Callback> cbs;
        try {
            if (!closed) {
                bm = render(page, w);
                if (bm != null) {
                    if (closed) {
                        try { bm.recycle(); } catch (Throwable ignored) { }
                        bm = null;
                    } else {
                        synchronized (cache) { cache.put(page, bm); }
                    }
                }
            }
        } finally {
            synchronized (lock) {
                cbs = inFlight.remove(page);
            }
        }
        if (cbs == null || cbs.isEmpty() || closed) return;
        final Bitmap out = bm;
        final List<Callback> targets = cbs;
        ui.post(() -> {
            if (closed) return;
            for (Callback c : targets) {
                try { c.onThumb(page, out); } catch (Throwable ignored) { }
            }
        });
    }

    /** 打开文档（后台）；结果回调主线程 */
    public void open(final Callback2 done) {
        synchronized (lock) {
            if (closed) return;
            openTask = () -> {
                if (closed) return;
                boolean ok = false;
                try {
                    PdfEngine opened = PdfEngine.open(path);
                    if (closed) {
                        if (opened != null) opened.close();
                        return;
                    }
                    engine = opened;
                    if (opened != null) {
                        int count = opened.pageCount();
                        float[] rt = new float[count];
                        for (int i = 0; i < count; i++) {
                            float r = opened.pageRatio(i);
                            rt[i] = (r > 0.05f) ? r : 1.414f;
                        }
                        ratios = rt;
                        pageCount = count;
                        ok = count > 0;
                        if (ok && opened instanceof PdfEngine.RustEngine
                                && PdfEngine.rememberedPassword(path).isEmpty()) {
                            openFastPdfRenderer(path);
                        }
                    }
                } catch (Throwable t) {
                    if (Debug.ON) Debug.log("PageThumbStore.open 失败: " + t);
                }
                if (closed) return;
                final boolean fok = ok;
                if (done != null) ui.post(() -> { if (!closed) done.onReady(fok); });
            };
            ensureWorkerLocked();
            lock.notifyAll();
        }
    }

    private void openFastPdfRenderer(String filePath) {
        File f = new File(filePath);
        if (!f.isFile() || !startsWithPdfHeader(f)) return;
        ParcelFileDescriptor pfd = null;
        android.graphics.pdf.PdfRenderer r = null;
        try {
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            r = new android.graphics.pdf.PdfRenderer(pfd);
            if (r.getPageCount() == pageCount) {
                fastPfd = pfd;
                fastRenderer = r;
                pfd = null;
                r = null;
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) { try { r.close(); } catch (Throwable ignored) { } }
            if (pfd != null) { try { pfd.close(); } catch (Throwable ignored) { } }
        }
    }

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

    public boolean isReady() { return engine != null && pageCount > 0; }
    public int pageCount() { return pageCount; }

    /** 设置甩动期暂停渲染；恢复时把延迟队列里的当前可见页立刻压回队首 */
    public void setPaused(boolean p) {
        synchronized (lock) {
            if (closed) return;
            paused = p;
            if (!p && !deferredQueue.isEmpty()) {
                List<ThumbQueue.Entry<Integer, Integer>> pending = deferredQueue.drainAll();
                for (int i = pending.size() - 1; i >= 0; i--) {
                    ThumbQueue.Entry<Integer, Integer> item = pending.get(i);
                    if (!inFlight.containsKey(item.key)) continue;
                    ThumbQueue.Entry<Integer, Integer> evicted = renderQueue.pushFront(item.key, item.value);
                    if (evicted != null) inFlight.remove(evicted.key);
                }
                lock.notifyAll();
            }
        }
    }

    /** 设置缩略图位图宽度；变了就清缓存（尺寸不同不能混用） */
    public void setTargetWidth(int w) {
        if (w <= 0 || w == targetW) return;
        targetW = w;
        synchronized (cache) { cache.clear(); }
    }

    /** 某一页缩略图的像素高度（按显示比例上限算） */
    public int thumbHeight(int page) {
        return Math.max(1, Math.round(targetW * displayAspect(page)));
    }

    /** 显示用的宽高比（夹在 MAX_ASPECT 以内） */
    private float displayAspect(int page) {
        float r = (ratios != null && page >= 0 && page < ratios.length) ? ratios[page] : 1.414f;
        return Math.max(0.15f, Math.min(MAX_ASPECT, r));
    }

    /**
     * 请求某一页的缩略图。命中缓存立刻回调，否则 LIFO 排队渲染。
     * 回调在主线程；渲染失败时 bm 为 null。
     */
    public void request(final int page, final Callback cb) {
        if (closed || cb == null || page < 0 || (pageCount > 0 && page >= pageCount)) return;

        synchronized (cache) {
            Bitmap hit = cache.get(page);
            if (hit != null && !hit.isRecycled()) { cb.onThumb(page, hit); return; }
        }

        final int w = targetW;
        synchronized (lock) {
            if (closed) return;
            List<Callback> pending = inFlight.get(page);
            if (pending != null) {
                pending.add(cb);
                if (!renderQueue.bump(page)) deferredQueue.bump(page);
                return;
            }
            pending = new ArrayList<>(2);
            pending.add(cb);
            inFlight.put(page, pending);
            if (paused) {
                ThumbQueue.Entry<Integer, Integer> evicted = deferredQueue.pushFront(page, w);
                if (evicted != null) inFlight.remove(evicted.key);
            } else {
                ThumbQueue.Entry<Integer, Integer> evicted = renderQueue.pushFront(page, w);
                if (evicted != null) inFlight.remove(evicted.key);
                ensureWorkerLocked();
                lock.notifyAll();
            }
        }
    }

    /** 已缓存且未回收的（没命中返回 null，不触发渲染） */
    public Bitmap peek(int page) {
        synchronized (cache) {
            Bitmap b = cache.get(page);
            return (b != null && !b.isRecycled()) ? b : null;
        }
    }

    private Bitmap render(int page, int w) {
        PdfEngine e = engine;
        if (e == null || w <= 0) return null;
        int h = Math.max(1, Math.round(w * displayAspect(page)));
        Bitmap bm = null;
        try {
            bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            boolean rendered = renderFastPdf(page, bm);
            if (!rendered) {
                rendered = e.renderThumb(page, bm);
            }
            if (!rendered) {
                bm.recycle();
                return null;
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
        } catch (OutOfMemoryError oom) {
            if (bm != null) bm.recycle();
            if (Debug.ON) Debug.log("PageThumbStore OOM page=" + page + " " + w + "x" + h);
            return null;
        } catch (Throwable t) {
            if (bm != null) bm.recycle();
            if (Debug.ON) Debug.log("PageThumbStore render 异常 page=" + page + ": " + t);
            return null;
        }
    }

    private boolean renderFastPdf(int page, Bitmap bmp) {
        android.graphics.pdf.PdfRenderer r = fastRenderer;
        if (r == null) return false;
        android.graphics.pdf.PdfRenderer.Page pg = null;
        try {
            pg = r.openPage(page);
            int pw = pg.getWidth(), ph = pg.getHeight();
            if (pw <= 0 || ph <= 0) return false;
            float s = bmp.getWidth() / (float) pw;
            Matrix m = new Matrix();
            m.setScale(s, s);
            pg.render(bmp, null, m, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (pg != null) { try { pg.close(); } catch (Throwable ignored) { } }
        }
    }

    private void closeEnginesOnWorker() {
        android.graphics.pdf.PdfRenderer r = fastRenderer;
        fastRenderer = null;
        if (r != null) { try { r.close(); } catch (Throwable ignored) { } }
        ParcelFileDescriptor pfd = fastPfd;
        fastPfd = null;
        if (pfd != null) { try { pfd.close(); } catch (Throwable ignored) { } }
        PdfEngine e = engine;
        engine = null;
        if (e != null) { try { e.close(); } catch (Throwable ignored) { } }
    }

    /** 关掉：停线程、释放引擎、丢开位图引用（不主动 recycle） */
    public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            openTask = null;
            renderQueue.drainAll();
            deferredQueue.drainAll();
            inFlight.clear();
            lock.notifyAll();
        }
        synchronized (cache) { cache.clear(); }
        synchronized (LIVE) { LIVE.remove(this); }
    }

    /** 已缓存的内存占用（字节），排查用 */
    public long bytes() {
        long n = 0;
        synchronized (cache) {
            for (Bitmap b : cache.values()) if (b != null && !b.isRecycled()) n += b.getByteCount();
        }
        return n;
    }
}
