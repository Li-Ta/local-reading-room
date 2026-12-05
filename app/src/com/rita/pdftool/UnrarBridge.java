package com.rita.pdftool;

/**
 * 原生 UnRAR 的最小 Java 面（1.15.2）。
 *
 * <p>加载失败不抛到调用方：{@link #available()} 返回 false，
 * 由 RAR 容器实现给出可读的错误，其它格式照常阅读。
 */
final class UnrarBridge {

    private static final boolean AVAILABLE;

    static {
        boolean ok = false;
        try {
            System.loadLibrary("unrar_jni");
            ok = true;
        } catch (Throwable t) {
            if (Debug.ON) Debug.log("unrar_jni load failed: " + t);
        }
        AVAILABLE = ok;
    }

    private UnrarBridge() { }

    static boolean available() { return AVAILABLE; }

    /** 打开归档并列出全部条目；失败返回 0。 */
    static native long nativeOpen(String path);

    static native int nativeCount(long handle);

    static native String nativeName(long handle, int index);

    static native long nativeSize(long handle, int index);

    static native boolean nativeEncrypted(long handle);

    /** 解压第 index 个条目到 dest；0 = 成功。 */
    static native int nativeExtract(long handle, int index, String dest);

    static native void nativeClose(long handle);

    static native String nativeError();
}
