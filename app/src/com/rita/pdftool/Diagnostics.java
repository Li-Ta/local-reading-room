package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 一键导出诊断信息（1.24.18）。
 *
 * <h3>为什么需要它</h3>
 * 这台机器（以及之前那台努比亚 NX729J）的 logcat 都被厂商掐了，
 * {@code adb logcat} 拿不到任何东西，只能靠 {@link Debug} 往文件里写。
 * 但真出问题时，要判断「是渲染失败、还是缓存坏了、还是权限没给」，
 * 需要的是**一组状态快照**，不是零散日志。以前每次都要我远程一条条 adb 命令去问，
 * 或者让主人手抄截图 —— 这个类把那一轮问答打包成一个文件。
 *
 * <h3>导出什么</h3>
 * <ol>
 *   <li><b>环境</b>：版本号、versionCode、Android 版本、API 级别、ABI、机型、屏幕参数；</li>
 *   <li><b>引擎</b>：Rust 库是否加载成功（{@link NativeProbe}）、渲染质量/刷新率档位；</li>
 *   <li><b>存储</b>：缓存与缩略图目录占用、扫描快照是否存在及大小；</li>
 *   <li><b>日志</b>：{@link Debug#path()} 那个文件的最后 N 行（默认取末尾 400 行）；</li>
 *   <li><b>偏好摘要</b>：**只导出键名与「有没有值」**，不导出任何路径、书名、阅读进度。</li>
 * </ol>
 *
 * <h3>⚠️ 隐私边界（这是本类最重要的约束）</h3>
 * 导出的文件里<b>不得出现</b>：任何文件路径、书名、章节名、阅读进度、
 * 排除目录名单的具体路径。原因：这个文件是要发给别人的（哪怕只发给主人自己
 * 的另一台设备），路径会暴露目录结构。<br>
 * 所以偏好摘要只输出「键名前缀 + 条目数」，例如 {@code read_ 128 项}。
 * 想加新字段时先问一遍：这行会不会暴露主人在读什么？
 */
final class Diagnostics {

    private Diagnostics() { }

    /** 日志文件末尾取多少行（太多没意义，也会让文件变大） */
    private static final int LOG_TAIL_LINES = 400;

    /**
     * 生成诊断文件，返回文件对象；失败返回 null。
     *
     * <p>落在应用私有的 files 目录下，**不放公共目录** ——
     * 这样不需要任何存储权限，也不会被其它应用看到。
     */
    static File export(Context c) {
        StringBuilder sb = new StringBuilder(8192);
        try {
            sb.append(c.getString(R.string.app_name)).append(" · 诊断信息\n");
            sb.append("生成时间 ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date())).append("\n\n");

            appendEnv(c, sb);
            appendEngine(c, sb);
            appendStorage(c, sb);
            appendPrefsSummary(c, sb);
            appendLogTail(c, sb);

            File dir = new File(c.getFilesDir(), "diagnostics");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return null;
            }
            // 只留最近一份：这东西是「现在的状态」，堆着旧的反而会拿错
            File[] old = dir.listFiles();
            if (old != null) {
                for (File f : old) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
            File out = new File(dir, "diag-" + new SimpleDateFormat("yyyyMMdd-HHmm",
                    Locale.US).format(new Date()) + ".txt");
            FileOutputStream fos = new FileOutputStream(out);
            try {
                fos.write(sb.toString().getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void appendEnv(Context c, StringBuilder sb) {
        sb.append("== 环境 ==\n");
        sb.append("版本        ").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("Android     ").append(Build.VERSION.RELEASE)
                .append("  API ").append(Build.VERSION.SDK_INT).append("\n");
        sb.append("机型        ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append("  device=").append(Build.DEVICE).append("\n");
        String[] abis = Build.SUPPORTED_ABIS;
        sb.append("ABI         ").append(abis != null && abis.length > 0 ? abis[0] : "?").append("\n");
        try {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            sb.append("屏幕        ").append(dm.widthPixels).append('x').append(dm.heightPixels)
                    .append("  密度 ").append(dm.densityDpi)
                    .append(" (").append(String.format(Locale.US, "%.2f", dm.density)).append("x)\n");
        } catch (Throwable ignored) {
            sb.append("屏幕        (取不到)\n");
        }
        sb.append('\n');
    }

    private static void appendEngine(Context c, StringBuilder sb) {
        sb.append("== 引擎 ==\n");
        try {
            boolean nativeOk = NativeProbe.libLoaded();
            sb.append("Rust 内核   ").append(nativeOk ? "已加载" : "未加载（回退系统 PdfRenderer）").append("\n");
            if (!nativeOk) {
                sb.append("            原因: ").append(NativeProbe.loadError()).append("\n");
            }
        } catch (Throwable t) {
            sb.append("Rust 内核   (探针异常: ").append(t.getClass().getSimpleName()).append(")\n");
        }
        sb.append("渲染质量    ").append(Prefs.renderQualityLabel(Prefs.getRenderQuality())).append("\n");
        sb.append("刷新率档    ").append(Prefs.refreshRateLabel(Prefs.getRefreshRate())).append("\n");
        sb.append('\n');
    }

    private static void appendStorage(Context c, StringBuilder sb) {
        sb.append("== 存储 ==\n");
        try {
            sb.append("缩略图缓存  ").append(Util.size(ThumbLoader.diskBytes())).append("\n");
        } catch (Throwable ignored) {
            sb.append("缩略图缓存  (取不到)\n");
        }
        // 扫描快照：只报「在不在 / 多大」，不报内容是哪些文件
        String[] caches = {"scan_cache.txt", "scan_cache_comic.txt", "scan_cache_novel.txt"};
        for (String name : caches) {
            File f = new File(c.getFilesDir(), name);
            sb.append(String.format(Locale.US, "%-16s %s\n", name,
                    f.isFile() ? Util.size(f.length()) : "（不存在）"));
        }
        File dbg = new File(c.getFilesDir(), "dbg.txt");
        sb.append(String.format(Locale.US, "%-16s %s\n", "dbg.txt",
                dbg.isFile() ? Util.size(dbg.length()) : "（不存在）"));
        sb.append('\n');
    }

    /**
     * 偏好摘要：**只到键名前缀**，绝不输出键值里的路径/书名。
     *
     * <p>按前缀归并成「xx_ 共 N 项」，这样既能看出「按书键有没有失控增长」
     * （架构文档 §5.2 提到过这个风险），又不会泄露在读哪些书。
     */
    private static void appendPrefsSummary(Context c, StringBuilder sb) {
        sb.append("== 偏好摘要（只统计键数量，不含任何路径或书名）==\n");
        try {
            // ⚠️ 文件名必须与 Prefs.NAME 一致（那边是 private，所以这里写死并加断言式注释）。
            // 写成 "prefs" 会读到一份空的、然后「总计 0 项」，看起来像数据丢了。
            SharedPreferences sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
            Map<String, Integer> byPrefix = new TreeMap<>();
            int total = 0;
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                String key = e.getKey();
                total++;
                int us = key.indexOf('_');
                String prefix = us > 0 ? key.substring(0, us + 1) : "(无前缀)";
                Integer n = byPrefix.get(prefix);
                byPrefix.put(prefix, n == null ? 1 : n + 1);
            }
            sb.append("总计        ").append(total).append(" 项\n");
            List<String> lines = new ArrayList<>();
            for (Map.Entry<String, Integer> e : byPrefix.entrySet()) {
                lines.add(e.getKey() + " " + e.getValue() + " 项");
            }
            int perLine = 4;
            for (int i = 0; i < lines.size(); i += perLine) {
                sb.append("  ");
                int end = Math.min(i + perLine, lines.size());
                for (int j = i; j < end; j++) {
                    sb.append(String.format(Locale.US, "%-16s", lines.get(j)));
                }
                sb.append('\n');
            }
        } catch (Throwable t) {
            sb.append("  (读取偏好失败: ").append(t.getClass().getSimpleName()).append(")\n");
        }
        sb.append('\n');
    }

    private static void appendLogTail(Context c, StringBuilder sb) {
        sb.append("== 日志末尾 ").append(LOG_TAIL_LINES).append(" 行 ==\n");
        File f = new File(c.getFilesDir(), "dbg.txt");
        if (!f.isFile()) {
            sb.append("（没有日志文件；Debug.ON 为 false 时不写日志）\n");
            return;
        }
        java.io.BufferedReader r = null;
        try {
            // 只读末尾：日志可能很大，全读进内存没必要
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - 64 * 1024);   // 末尾 64KB 足够覆盖 400 行
            raf.seek(from);
            byte[] buf = new byte[(int) (len - from)];
            raf.readFully(buf);
            raf.close();
            String tail = new String(buf, "UTF-8");
            String[] lines = tail.split("\n", -1);
            int start = Math.max(0, lines.length - LOG_TAIL_LINES);
            for (int i = start; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
        } catch (IOException | RuntimeException e) {
            sb.append("（读日志失败: ").append(e.getClass().getSimpleName()).append("）\n");
        } finally {
            if (r != null) {
                try { r.close(); } catch (IOException ignored) { }
            }
        }
    }
}
