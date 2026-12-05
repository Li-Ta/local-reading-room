package com.rita.pdftool;

import android.graphics.Bitmap;
import android.util.Log;

/**
 * Rust 引擎（hayro）的 JNI 门面。
 *
 * <h3>线程约定（重要）</h3>
 * 原生句柄内部的 {@code RenderCache} 不是线程安全的，且 hayro 的文档对象
 * 只能在创建它的线程上使用。因此本类的所有 native 调用都必须发生在
 * <b>同一个渲染线程</b>上 —— PdfView 的单一渲染线程已经满足这个约束。
 * 主线程只读取 volatile 快照（页数、页尺寸），不直接碰 native。
 *
 * <h3>不可用时的降级</h3>
 * 若 .so 加载失败（例如 ABI 不匹配），{@link #available()} 返回 false，
 * 调用方应回退到系统的 {@code android.graphics.pdf.PdfRenderer}。
 */
public final class RustBridge {

    private static final String TAG = "RustBridge";

    static {
        // 实际加载在 NativeProbe 的静态块里完成，这里只读取结果。
        // 分开的原因：这样加载失败的原因可以被 UI 展示出来，而不是被静默吞掉。
        if (NativeProbe.libLoaded()) {
            Log.i(TAG, "Rust 引擎就绪: " + NativeProbe.abiInfo());
        } else {
            Log.e(TAG, "Rust 引擎不可用，回退系统 PdfRenderer -> " + NativeProbe.loadError());
        }
    }

    private RustBridge() { }

    /** 原生引擎是否可用 */
    public static boolean available() {
        return NativeProbe.libLoaded();
    }

    /** 不可用时的原因，便于排查 */
    public static String unavailableReason() {
        return NativeProbe.loadError();
    }

    /** 引擎版本串 */
    public static native String nativeVersion();

    /** 链路自检：应返回 a + b */
    public static native int nativeAdd(int a, int b);

    /**
     * panic 拦截自检（1.14.10 / H3）：在 native 的 catch_unwind 里故意 panic。
     *
     * @return 1 = 被成功拦下（进程仍在，符合预期）；0 = 没拦住
     *
     * <p>为什么需要：panic 保护是「修好了也看不出来」的那类改动——
     * 正常 PDF 永远走不到它。没有自检的话，将来有人把 {@code panic = "abort"}
     * 改回去、或者把 catch_unwind 挪错位置，日常使用不会有任何异样，
     * 直到某本畸形 PDF 把进程带走。
     */
    public static native int nativeSelfTestPanic();

    /**
     * 打开文档（按路径在 native 侧直接读取，不经 Java 堆）。
     *
     * @param path     文件路径
     * @param password 密码；**传空字符串**表示「先按不加密试一次」。
     *                 加密 PDF 会返回 0，此时用 {@link #nativeLastError()} 区分原因。
     * @return 句柄；0 表示失败
     */
    public static native long nativeOpen(String path, String password);

    /** 打开失败的原因：0=无 1=需要密码（加密或密码错） 2=文件无效 */
    public static native int nativeLastError();

    /**
     * 把上次的错误码清成 {@link #ERR_NONE}（1.9.8）。
     *
     * <p>用于「根本不会调 native 就早退」的路径（如文件不存在）：
     * 那种情况下 {@link #nativeLastError()} 读到的是上一次调用的残留值，
     * 若上一次恰好是加密 PDF，就会把「文件不存在」误报成「需要密码」。
     */
    public static native void nativeClearLastError();

    /** 清掉上次错误码；native 不可用时是空操作（1.9.8） */
    public static void clearLastError() {
        if (!available()) return;
        try {
            nativeClearLastError();
        } catch (Throwable ignored) {
            // native 没加载 / 老版本 .so 没有这个符号 —— 都不该影响打开流程
        }
    }

    /** {@link #nativeLastError()} 的取值 */
    public static final int ERR_NONE = 0;
    public static final int ERR_NEED_PASSWORD = 1;
    public static final int ERR_INVALID_PDF = 2;
    /**
     * 引擎内部异常（1.14.10 / H3）。
     *
     * <p>native 侧 panic 被 catch_unwind 拦下后记成这个码。它**不等于**
     * 「文件坏了」——可能是 hayro 对某种畸形结构处理不住。上层应当报
     * 「这个文件解析出问题」，而不是「文件损坏」或「要密码」。
     */
    public static final int ERR_PANIC = 3;

    /**
     * 渲染失败时的「panic」错误码，与 native 侧 ERR_PANIC 对应。
     *
     * <p>{@code nativeRenderToBitmap} / {@code nativeRenderThumb} 返回这个值时，
     * 说明是 native 里 panic 了（已被 catch_unwind 拦住），
     * 不是普通的参数错误（-1..-6）。Java 侧见到它就记进失败页名单。
     */
    public static final int RENDER_ERR_PANIC = -7;

    /** 关闭文档，释放 native 内存。传 0 安全。 */
    public static native void nativeClose(long handle);

    /** 页数；-1 表示句柄无效 */
    public static native int nativePageCount(long handle);

    /**
     * 第 index 页的原始尺寸，打包进一个 long。
     *
     * @return 高 32 位 = 宽，低 32 位 = 高；0 表示越界或无效
     */
    public static native long nativePageSize(long handle, int index);

    /**
     * 一次性取全部页尺寸，写入 {@code out}（长度需 >= 2*页数），
     * 排列为 {@code [w0,h0,w1,h1,...]}。
     *
     * @return 页数；-1 失败
     */
    public static native int nativeAllPageSizes(long handle, int[] out);

    /**
     * 批量取页长宽比（高/宽），写入 float[]，返回页数；-1 失败（1.14.11 / L7）。
     *
     * <p>相比 {@link #nativeAllPageSizes} 的 int 版，这条**不在中途截断**：
     * A4 的 595.276×841.89 直接算成 1.414381，而不是 841/595=1.41345。
     */
    public static native int nativeAllPageRatios(long handle, float[] out);

    /**
     * 渲染第 index 页到 {@code bitmap}（必须是 ARGB_8888）。
     * 缩放按 bitmap 的实际像素尺寸自动计算（可能非等比，用于阅读器）。
     *
     * @return 0 成功，负数错误码
     */
    public static native int nativeRenderToBitmap(long handle, int index, Bitmap bitmap);

    /**
     * 渲染缩略图：**等比缩放**后只取页面顶部填进 {@code bitmap}。
     *
     * <p>长条漫画页（宽高比可达 1:13）若整页压进小方块，每条线不足 1 像素，
     * 看上去就是空白。所以缩略图用等比缩放 + 顶部裁剪。
     *
     * @return 0 成功，负数错误码
     */
    public static native int nativeRenderThumb(long handle, int index, Bitmap bitmap);

    /**
     * 读取文档大纲（目录/书签树，1.14.10 / M6）。
     *
     * <p>hayro 没有公开 outline API，native 侧按 PDF 规范 §12.3.3 自己读
     * `/Root /Outlines`，所以这条要走 JNI。三个数组由调用方按
     * {@code MAX_OUTLINE_ENTRIES} 建好，用 {@code int[]} 回填以避免逐条 JNI 往返。
     *
     * @param outTitles 标题数组（String[]，长度 >= MAX_OUTLINE_ENTRIES）
     * @param outPages  页索引（0 基；-1 = 该条没有可解析目标）
     * @param outDepths 缩进层级（0 = 顶层）
     * @return 写入条目数；0 = 无大纲
     */
    public static native int nativeOutline(long handle, String[] outTitles,
                                           int[] outPages, int[] outDepths);

    /** 大纲条目数上限，与 native 侧 OUTLINE_MAX_ENTRIES 一致 */
    public static final int MAX_OUTLINE_ENTRIES = 4000;

    // ---------- 便利方法 ----------

    /** 从打包的 long 里取宽 */
    public static int widthOf(long packed) {
        return (int) (packed >>> 32);
    }

    /** 从打包的 long 里取高 */
    public static int heightOf(long packed) {
        return (int) (packed & 0xffffffffL);
    }
    static native String[] nativeGifNames(long handle, int page);
    static native byte[] nativeGifBytes(long handle, int page, int index);
    static native int nativeActiveCount();
}
