package com.rita.pdftool;

import android.util.Log;

/**
 * 原生库加载探针。
 *
 * 单独成类的原因：{@link RustBridge} 的静态初始化块只在类被首次使用时才执行。
 * 如果只把 System.loadLibrary 放在那里，加载失败会静默发生（异常被吞），
 * 排查时看不到任何线索。这里提供主动探测入口，把真实错误存下来。
 */
public final class NativeProbe {

    private static final String TAG = "NativeProbe";

    /** 加载结果：null 表示成功，否则是失败原因 */
    private static final String LOAD_ERROR;

    static {
        String err = null;
        try {
            System.loadLibrary("pdftool_core");
        } catch (UnsatisfiedLinkError e) {
            err = "UnsatisfiedLinkError: " + e.getMessage();
        } catch (Throwable t) {
            err = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        LOAD_ERROR = err;
        Log.i(TAG, err == null ? "libpdftool_core.so 加载成功" : "加载失败 -> " + err);
    }

    private NativeProbe() { }

    /** 原生库是否加载成功 */
    public static boolean libLoaded() {
        return LOAD_ERROR == null;
    }

    /** 加载失败的原因（成功时为 null） */
    public static String loadError() {
        return LOAD_ERROR;
    }

    /** 设备 ABI 信息，排查用 */
    public static String abiInfo() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("primary=").append(android.os.Build.SUPPORTED_ABIS[0]);
            sb.append(" all=");
            for (String a : android.os.Build.SUPPORTED_ABIS) sb.append(a).append(' ');
        } catch (Throwable t) {
            sb.append("(取不到)");
        }
        return sb.toString();
    }
}
