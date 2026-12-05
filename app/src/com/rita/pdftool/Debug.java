package com.rita.pdftool;

import android.content.Context;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 极简文件日志：本机 logcat 被厂商禁用，只能写文件排查。
 * 输出位置：/sdcard/Android/data/<pkg>/files/dbg.txt
 *
 * 默认关闭（ON = false），避免正式版每次渲染都写磁盘。
 * 排查问题时把 ON 改成 true 重新编译即可。
 */
public class Debug {

    // Use Context to resolve actual app directories (including the running Android user).
    // Call sites check the flag before forming potentially costly log messages.
    static volatile boolean ON;
    private static final String FLAG_NAME = "dbg.on";

    private static boolean hasFlag(File dir) {
        return dir != null && new File(dir, FLAG_NAME).isFile();
    }

    private static File file;

    /**
     * 常驻的追加流（1.12.6 改）。
     *
     * <p>🔴 老实现是「每条日志 new BufferedWriter(FileWriter(file, true)) → 写 → close」。
     * 三个问题都只在出 bug 时才疼：
     * <ol>
     *   <li>每次 open/close 是一次系统调用 + inode 查表，而 {@link #log} 主要打在
     *       **渲染线程和主线程**上（滚动时每页两三条），排查期的卡顿可能被误当成被测 bug；</li>
     *   <li>主线程上 close 可能真的阻塞（flash 写满、存储繁忙），而 {@link #log}
     *       是 synchronized —— 一个线程卡住，其它线程全排队；</li>
     *   <li>异常被 {@code catch (Throwable ignored)} 吞掉，磁盘写失败时毫无痕迹，
     *       {@code dbg.txt} 悄悄不再增长，排查时会被误读成「没走到这儿」。</li>
     * </ol>
     *
     * <p>改成开一次、追加写、出错才关；失败状态记在 {@link #writeFailed}，
     * 由 {@link #path()} 反映出来，不再静默。
     */
    private static BufferedWriter out;

    /** 写失败过了：别再反复重试开文件、也别假装在写 */
    private static boolean writeFailed;

    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    public static synchronized void init(Context c) {
        if (file != null) return;
        try {
            File external = c.getExternalFilesDir(null);
            String property = System.getProperty("pdftool.debug", "");
            if (!hasFlag(c.getFilesDir()) && !hasFlag(external)
                    && !"1".equals(property) && !"true".equalsIgnoreCase(property)) return;
            File dir = external != null ? external : c.getFilesDir();
            file = new File(dir, "dbg.txt");
            if (file.exists()) file.delete();
            openStream();
            ON = true;
            log("=== app start ===");
        } catch (RuntimeException ignored) { }
    }

    private static void openStream() {
        if (file == null || out != null) return;
        try {
            out = new BufferedWriter(new FileWriter(file, true));
        } catch (Throwable t) {
            out = null;          // 下次 log 会再试一次（可能只是暂时失败）
        }
    }

    /**
     * 写一行日志。
     *
     * <p>⚠️ 调用点现在一律写成 {@code if (Debug.ON) Debug.log(...)} —— 见
     * {@link #ON} 的注释。这里仍保留 {@code if (!ON)} 兜底：万一有人忘了加
     * 短路，也不会真的去写磁盘。
     *
     * <p>方法级的 {@code synchronized} 保留着：真开 ON 的时候，
     * 主线程和渲染线程会同时往里写，必须串行。
     * 但正式版因为调用点已经短路，这个方法**根本不会被进到**，
     * 那个 monitor 也就不存在竞争了。
     */
    public static synchronized void log(String msg) {
        if (!ON || file == null) return;
        if (out == null && !writeFailed) openStream();
        if (out == null) return;
        try {
            out.write(FMT.format(new Date()));
            out.write("  ");
            out.write(msg);
            out.newLine();
            // 故意不每行 flush：让缓冲自己攒。崩溃现场那几条调用点
            // 自己调 {@link #flush()}（见 PdfView 的 OOM / FAILED 分支）。
        } catch (Throwable t) {
            // 写失败：关掉流、留标记，不静默重试刷屏
            writeFailed = true;
            closeQuietly();
        }
    }

    /** 立刻把缓冲区刷到磁盘（排查崩溃现场时用） */
    public static synchronized void flush() {
        if (out == null) return;
        try {
            out.flush();
        } catch (Throwable t) {
            writeFailed = true;
            closeQuietly();
        }
    }

    private static void closeQuietly() {
        BufferedWriter w = out;
        out = null;
        if (w == null) return;
        try {
            w.close();
        } catch (Throwable ignored) { }
    }

    public static String path() {
        if (file == null) return "(null)";
        return writeFailed ? file.getAbsolutePath() + " (write-failed)"
                : file.getAbsolutePath();
    }
}
