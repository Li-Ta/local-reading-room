package com.rita.pdftool;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 真机手势自检（1.14.21）。
 *
 * <h3>为什么不用 androidx.test / Espresso</h3>
 *
 * <p>这个工程没有 Gradle，构建是 {@code build.sh} 手写的 aapt2 → javac → d8 流水线。
 * 引 androidx.test 要拉一整套 AAR、合并资源、再拼一个 test APK —— 等于把 Gradle
 * 干的事手工重做一遍，而且 Espresso 的 UiController 依赖 instrumentation 权限，
 * 在非 debuggable 的安装包上还要另开通道。
 *
 * <p>更划算的做法：**让 App 自己驱动自己**。在 debug 标记（{@code dbg.on}）存在时，
 * 用 {@link MotionEvent#obtain} 合成触摸序列，直接 {@code dispatchTouchEvent}
 * 喂给 {@link PdfView}——不经过系统输入通道，没有 adb 往返，时间戳完全可控。
 * 这正是 adb 那套做不到的：{@code input swipe} 的时序抖动会让断言假红。
 *
 * <h3>怎么跑</h3>
 *
 * <pre>
 *   adb shell touch /sdcard/Android/data/com.rita.pdftool/files/dbg.on
 *   adb shell am start -n com.rita.pdftool/.PdfActivity \
 *         -e path /sdcard/Download/_gesture/normal.pdf --ez selftest true
 *   adb pull /sdcard/Android/data/com.rita.pdftool/files/selftest.txt
 * </pre>
 *
 * <p>没有 {@code dbg.on} 时整段逻辑不会启动（见 {@code PdfActivity#onLoaded}）。
 *
 * <h3>它测什么 / 不测什么</h3>
 *
 * <p>测：上滑翻页、下滑回退、中间单击召出工具栏、双击放大、双击还原，
 * 以及（1.14.23 起）**自动阅读是否匀速**——那三条不看「滚了多少像素」，
 * 而是每 260ms 采一次滚动位置、断裂线性度。
 *
 * <p>不测：渲染正确性、掉帧、手势的「手感阈值」——那些要么靠肉眼，要么得靠
 * 逐帧分析（README 里有先例），不在这一层。
 */
final class GestureSelfTest {

    private static final String OUT_NAME = "selftest.txt";

    private final PdfActivity act;
    private final PdfView view;
    private final Runnable done;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder out = new StringBuilder();
    private int pass = 0;
    private int fail = 0;

    private GestureSelfTest(PdfActivity a, PdfView v, Runnable done) {
        this.act = a;
        this.view = v;
        this.done = done;
    }

    /** 入口：文档已加载、排版就绪后调用 */
    static void start(PdfActivity a, PdfView v, Runnable done) {
        new GestureSelfTest(a, v, done).run();
    }

    // ---------------------------------------------------------------- 序列

    private void run() {
        header();
        waitLayoutThen(0);
    }

    /** 排版没就绪（比例还没回来）就先等——那一刻 scrollY/页码都没有意义 */
    private void waitLayoutThen(int attempt) {
        if (view.isPositionReady() || attempt > 50) {
            ui.postDelayed(this::stepSwipeUp, 300);
            return;
        }
        ui.postDelayed(() -> waitLayoutThen(attempt + 1), 100);
    }

    private void stepSwipeUp() {
        final int p0 = view.getCurrentPage();
        int w = view.getWidth(), h = view.getHeight();
        // 从 72% 高度滑到 28%：位移足够触发滚动，速度 260ms 内到位（够快但不是 fling）
        sendSwipe(w * 0.5f, h * 0.72f, h * 0.28f, 8, 18);
        ui.postDelayed(() -> {
            int p1 = view.getCurrentPage();
            check("上滑翻页", p1 > p0, "page " + (p0 + 1) + " → " + (p1 + 1));
            stepSwipeDown(p1);
        }, 900);
    }

    private void stepSwipeDown(int p1) {
        int w = view.getWidth(), h = view.getHeight();
        sendSwipe(w * 0.5f, h * 0.28f, h * 0.72f, 8, 18);
        ui.postDelayed(() -> {
            int p2 = view.getCurrentPage();
            check("下滑回退", p2 < p1, "page " + (p1 + 1) + " → " + (p2 + 1));
            stepCenterTap();
        }, 900);
    }

    private void stepCenterTap() {
        final boolean before = act.barVisible;
        int w = view.getWidth(), h = view.getHeight();
        sendTap(w * 0.5f, h * 0.5f);
        // onSingleTapConfirmed 要等过双击判定窗口（约 300ms）
        ui.postDelayed(() -> {
            boolean after = act.barVisible;
            check("中间单击召出/收起工具栏", before != after,
                    "barVisible " + before + " → " + after);
            stepDoubleTapZoom();
        }, 700);
    }

    private void stepDoubleTapZoom() {
        int w = view.getWidth(), h = view.getHeight();
        sendDoubleTap(w * 0.5f, h * 0.5f);
        ui.postDelayed(() -> {
            boolean zoomed = view.isZoomed();
            check("双击放大", zoomed, "isZoomed=" + zoomed);
            stepDoubleTapReset(zoomed);
        }, 700);
    }

    private void stepDoubleTapReset(boolean wasZoomed) {
        int w = view.getWidth(), h = view.getHeight();
        sendDoubleTap(w * 0.5f, h * 0.5f);
        ui.postDelayed(() -> {
            boolean zoomed = view.isZoomed();
            check("双击还原 1 倍", !zoomed, "isZoomed=" + zoomed);
            stepHorizontalPlaceholder();
        }, 700);
    }

    /**
     * 横向翻页：**暂未纳入自检**（1.14.21 实测记录了原因）。
     *
     * <p>在这里合成横拖时，`vertical=false`、宽高正常，但 `pageScrollX` 始终为 0，
     * 页面不动；而用 `adb shell input swipe` 手动横拖同一本书是能翻页的。
     * 说明 App 的横向手势本身没问题，是「dispatchTouchEvent 合成事件」这条路径
     * 喂不出 GestureDetector 需要的横向滚动量（纵向的同类合成是好的，所以很费解）。
     *
     * <p>结论：**横向继续走人工清单**（tools/device_gesture_test.sh 里的说明），
     * 别用一个自己都不确定的断言去卡后续改动。
     */
    private void stepHorizontalPlaceholder() {
        stepAutoReadSteady();
    }

    // ---------------------------------------------------------------- 自动阅读匀速

    /**
     * 自动阅读（纵向）必须**匀速**往下滚（1.14.23）。
     *
     * <h3>为什么这条要上真机</h3>
     *
     * <p>时间轴规则本身已经有 30 条 PC 断言（{@code AutoScrollTest}），但「规则对了」
     * 和「真机上真的匀速」之间还隔着：密度换算、{@code postInvalidateOnAnimation}
     * 的实际帧率、clampScroll 的交互。这三样只有真机能验。
     *
     * <p>断言不是「滚了多少像素」（那取决于档位与密度），而是**线性度**：
     * 每隔 250ms 采一次位，看每段的位移是否互相接近。忽快忽慢正是主人当年
     * 反馈的「一抽一抽」，而它恰好会在「段位移差异大」上暴露出来。
     */
    private void stepAutoReadSteady() {
        if (!view.isPositionReady()) {
            ui.postDelayed(this::stepAutoReadSteady, 200);
            return;
        }
        // 从当前页页首起跑，保证后面几屏都有内容可滚（不撞到「到底」）
        view.goPage(Math.max(0, view.getCurrentPage()));
        if (view.isZoomed()) view.resetZoom();

        view.setAutoReading(true);
        if (!view.isAutoReading()) {
            check("自动阅读能开启", false, "setAutoReading(true) 后仍为 false");
            finish();
            return;
        }

        final float[] samples = new float[5];
        final float[] times = new float[5];
        collectAutoReadSample(samples, times, 0);
    }

    private void collectAutoReadSample(float[] samples, float[] times, int i) {
        if (i >= samples.length) {
            finishAutoReadCheck(samples, times);
            return;
        }
        ui.postDelayed(() -> {
            samples[i] = view.getContentOffsetY();
            times[i] = SystemClock.uptimeMillis();
            collectAutoReadSample(samples, times, i + 1);
        }, 260);
    }

    private void finishAutoReadCheck(float[] samples, float[] times) {
        view.setAutoReading(false);

        float[] steps = new float[samples.length - 1];
        for (int i = 1; i < samples.length; i++) steps[i - 1] = samples[i] - samples[i - 1];

        boolean moved = true;
        float min = Float.MAX_VALUE, max = 0f;
        for (float d : steps) {
            if (d <= 0f) moved = false;
            if (d < min) min = d;
            if (d > max) max = d;
        }
        check("自动阅读持续下滚（每段都有位移）", moved, "steps=" + fmt(steps));

        // 线性度：最快一段 / 最慢一段。真匀速应接近 1.0；
        // 容忍 2.2 是因为首段可能碰上「起滚那一帧只立锚点」（少走一点）。
        float ratio = (min > 0f) ? max / min : 99f;
        check("自动阅读位移线性（段间差异 ≤ 2.2 倍）", ratio <= 2.2f,
                "max/min=" + String.format(java.util.Locale.US, "%.2f", ratio) + " steps=" + fmt(steps));

        // 停得掉：关掉之后位置不该再涨
        final float atStop = view.getContentOffsetY();
        ui.postDelayed(() -> {
            float later = view.getContentOffsetY();
            check("关掉后不再自己滚", Math.abs(later - atStop) < 2f,
                    "stop=" + (int) atStop + " → later=" + (int) later);
            finish();
        }, 600);
    }

    private static String fmt(float[] v) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) b.append(", ");
            b.append((int) v[i]);
        }
        return b.append("]").toString();
    }

    // ---------------------------------------------------------------- 合成事件

    /** 一次滑动：DOWN → 若干 MOVE → UP。时间戳按 stepMs 递增，VelocityTracker 才算得准 */
    private void sendSwipe(float x, float y0, float y1, int steps, int stepMs) {
        long t = SystemClock.uptimeMillis();
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y0, 0));
        for (int i = 1; i <= steps; i++) {
            float y = y0 + (y1 - y0) * i / steps;
            view.dispatchTouchEvent(
                    MotionEvent.obtain(t, t + (long) i * stepMs, MotionEvent.ACTION_MOVE, x, y, 0));
        }
        view.dispatchTouchEvent(
                MotionEvent.obtain(t, t + (long) (steps + 1) * stepMs, MotionEvent.ACTION_UP, x, y1, 0));
    }

    private void sendTap(float x, float y) {
        long t = SystemClock.uptimeMillis();
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0));
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0));
    }

    /** 两次 tap 间隔 120ms：小于系统双击窗口（约 300ms），GestureDetector 会判成双击 */
    private void sendDoubleTap(float x, float y) {
        long t = SystemClock.uptimeMillis();
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0));
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 30, MotionEvent.ACTION_UP, x, y, 0));
        long t2 = t + 120;
        view.dispatchTouchEvent(MotionEvent.obtain(t, t2, MotionEvent.ACTION_DOWN, x, y, 0));
        view.dispatchTouchEvent(MotionEvent.obtain(t, t2 + 30, MotionEvent.ACTION_UP, x, y, 0));
    }

    // ---------------------------------------------------------------- 报告

    private void header() {
        out.append("=== 手势自检 ").append(BuildConfig.VERSION_NAME)
                .append(" / ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                        java.util.Locale.US).format(new java.util.Date()))
                .append(" ===\n");
    }

    private void check(String name, boolean ok, String detail) {
        if (ok) { pass++; out.append("  PASS  "); }
        else { fail++; out.append("  FAIL  "); }
        out.append(name).append("    (").append(detail).append(")\n");
        if (Debug.ON) Debug.log("selftest: " + (ok ? "PASS " : "FAIL ") + name + " " + detail);
    }

    private void finish() {
        out.append("\n=== 通过 ").append(pass).append(" / ").append(pass + fail).append(" ===\n");
        try {
            File dir = act.getExternalFilesDir(null);
            if (dir != null) {
                File f = new File(dir, OUT_NAME);
                FileOutputStream fos = new FileOutputStream(f, false);
                fos.write(out.toString().getBytes("UTF-8"));
                fos.close();
            }
        } catch (Throwable t) {
            if (Debug.ON) Debug.log("selftest: 写结果失败 " + t);
        }
        if (Debug.ON) Debug.log("selftest 结束：通过 " + pass + " / " + (pass + fail));
        if (done != null) done.run();
    }
}
