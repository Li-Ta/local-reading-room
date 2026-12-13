package com.rita.pdftool;

/**
 * 备份文件的**格式层**：数据形状 + 序列化（1.14.19 从 {@code Prefs} 拆出）。
 *
 * <h3>为什么单独一个类</h3>
 *
 * <p>{@code Prefs} 原来 1760 行，把「设置项、按书键、进度、备份、清理」
 * 全塞在一个类里。其中**备份的 JSON 读写**是唯一一块「纯字符串、不碰 Android API」
 * 的活，偏偏它又是**换机时的唯一兼容面**：字段名错了、转义漏了、数字格式变了，
 * 都不会当场报错，而是等用户换台手机导入时才发现记录丢了一半。
 *
 * <p>拆出来之后：格式可以被 PC 侧测试直接锁死（{@code tools/next_volume_test/BackupJsonTest}），
 * 不用装机就能验证「引号/换行/反斜杠/控制字符」这些最容易出错的地方。
 *
 * <h3>格式（v1，别乱动）</h3>
 *
 * <pre>
 * {
 *   "app": "本地阅览室", "version": 1, "exportedAt": 1700000000000,
 *   "recent": ["/sdcard/..."],
 *   "progress":  [ {"path": "...", "page":0, "total":100, "ratio":0.5, "readSeconds":0, "openTime":0} ]
 * }
 * </pre>
 *
 * <p>⚠️ 字段名和层级是**磁盘上的契约**。策略（1.20.0 厘清）：
 * <b>只减字段不升版本</b>——旧版读到少字段会按缺省值处理，新版读到多字段直接忽略；
 * <b>加字段或改含义才升 {@link #VERSION}</b>，并在 {@code Prefs.parseBackup}
 * 里保留旧版解析分支。1.19.1 删掉 favourites / bookmarks 就属于「只减」。
 *
 * <p>注意：**解析方向**（{@code parseBackup}）仍留在 {@code Prefs} 里 —— 它依赖
 * Android 自带的 {@code org.json}，放在纯类里会让 PC 侧测试编不过。
 */

public final class BackupFormat {

    /** 纯工具类，不实例化 */
    private BackupFormat() { }

    /**
     * 备份文件格式版本。加载时按它判断能不能读——
     * 以后格式变了要升这个数，老版本读到更高的数就直接拒绝，别硬解析。
     */
    public static final int VERSION = 4;

    /** Report success only after the document provider has also closed its stream. */
    static String writeResult(java.util.concurrent.Callable<java.io.OutputStream> open, String text) {
        try (java.io.OutputStream os = open.call()) {
            if (os == null) throw new java.io.IOException("无法打开目标文件");
            os.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            os.flush();
        } catch (Exception failure) {
            String message = failure.getMessage();
            return "导出失败：" + (message == null || message.isEmpty() ? "无法写入目标文件" : message);
        }
        return "备份已导出";
    }

    /** 读写使用同一限制，超过时明确拒绝，不能默默截断。 */
    static int checkedCount(int count) {
        if (count > 50_000) throw new IllegalArgumentException("单个书籍记录列表超过 50000 条，无法完整处理");
        return count;
    }

    /** 备份文件里的一条阅读进度 */
    public static final class BackupProgress {
        public final String path;
        public final Prefs.Progress progress;
        public final long readSeconds;
        public final long openTime;
        public final Prefs.NovelPosition novel;
        public final boolean opened;

        public BackupProgress(String path, Prefs.Progress p, long readSeconds, long openTime) {
            this(path, p, readSeconds, openTime, null, false);
        }

        public BackupProgress(String path, Prefs.Progress p, long readSeconds, long openTime,
                              Prefs.NovelPosition novel, boolean opened) {
            this.path = path;
            this.novel = novel;
            this.opened = opened;
            this.progress = p;
            this.readSeconds = readSeconds;
            this.openTime = openTime;
        }
    }

    /**
     * 备份内容的纯数据形状。
     *
     * <p>只装「换机时真的想带走」的东西：每本书的阅读进度/页内位置/
     * 累计时长/最近打开时间、最近列表。
     *
     * <p>⚠️ 刻意<b>不</b>装以下内容：
     * <ul>
     *   <li>界面偏好（排序、深浅色、每本亮度等）——换机后多半想按新机重新设，</li>
     *   <li>缩略图与扫描缓存——可再生成，体积还大，</li>
     *   <li>绝对路径之外的文件本体——备份只是记录，不是打包 PDF。</li>
     * </ul>
     */
    public static final class Backup {
        public final java.util.List<String> recent = new java.util.ArrayList<>();
        public final java.util.List<String> comicRecent = new java.util.ArrayList<>();
        public final java.util.List<String> novelRecent = new java.util.ArrayList<>();
        public final java.util.List<String> pdfFavorites = new java.util.ArrayList<>();
        public final java.util.List<String> comicFavorites = new java.util.ArrayList<>();
        public final java.util.List<String> novelFavorites = new java.util.ArrayList<>();
        public final java.util.List<BackupProgress> progresses = new java.util.ArrayList<>();
        /** 旧备份里还带着已删除的 favourites / bookmarks 字段（1.20.0） */
        public boolean legacyRemovedFields;
        /**
         * 解析时被跳过的坏条目数（1.13.2）。
         *
         * <p>以前一条坏条目会抛异常、整份备份零导入；现在跳过并在这里计数，
         * 导入完成后如实告诉用户「有 N 条没读进去」，别让他以为全都恢复好了。
         */
        public int badEntries = 0;
        /** 仅供导出时告知用户，不写入备份文件。 */
        public int unresolvedRecords;
    }

    /**
     * 把 {@link Backup} 拼成一段可读的 JSON（手写，不引依赖）。
     *
     * <p>1.14.19 从 {@code Prefs} 搬到这里：它是**纯字符串活**，不碰任何
     * Android API，正适合放在能被 PC 侧测试直接跑的地方（{@code BackupJsonTest}）。
     */
    public static String toJson(Backup b, String appName) {
        checkedCount(b.progresses.size());
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"app\": ").append(jsonQuote(appName)).append(",\n");
        sb.append("  \"version\": ").append(VERSION).append(",\n");
        sb.append("  \"exportedAt\": ").append(System.currentTimeMillis()).append(",\n");

        sb.append("  \"recent\": ").append(jsonStringArray(b.recent)).append(",\n");

        sb.append("  \"comicRecent\": ").append(jsonStringArray(b.comicRecent)).append(",\n");
        sb.append("  \"novelRecent\": ").append(jsonStringArray(b.novelRecent)).append(",\n");

        sb.append("  \"pdfFavorites\": ").append(jsonStringArray(b.pdfFavorites)).append(",\n");
        sb.append("  \"comicFavorites\": ").append(jsonStringArray(b.comicFavorites)).append(",\n");
        sb.append("  \"novelFavorites\": ").append(jsonStringArray(b.novelFavorites)).append(",\n");
        sb.append("  \"progress\": [\n");
        for (int k = 0; k < b.progresses.size(); k++) {
            BackupProgress bp = b.progresses.get(k);
            sb.append("    {\"path\": ").append(jsonQuote(bp.path));
            if (bp.progress != null) {
                sb.append(", \"page\": ").append(bp.progress.page)
                  .append(", \"total\": ").append(bp.progress.total)
                  .append(", \"ratio\": ").append(jsonNum(bp.progress.ratio));
            }
            if (bp.novel != null) {
                sb.append(", \"chapter\": ").append(bp.novel.chapter)
                  .append(", \"chapters\": ").append(bp.novel.chapters)
                  .append(", \"character\": ").append(bp.novel.character)
                  .append(", \"chapterFraction\": ").append(jsonNum(bp.novel.chapterFraction))
                  .append(", \"finished\": ").append(bp.novel.finished);
                if (bp.novel.illustration >= 0) sb.append(", \"illustration\": ").append(bp.novel.illustration);
            }
            if (bp.opened) sb.append(", \"opened\": true");
            sb.append(", \"readSeconds\": ").append(bp.readSeconds)
              .append(", \"openTime\": ").append(bp.openTime)
              .append('}');
            sb.append(k + 1 < b.progresses.size() ? ",\n" : "\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    static BackupProgress mergeRecords(BackupProgress a, BackupProgress b) {
        BackupProgress furthest = isFurther(b, a.progress, a.novel) ? b : a;
        return new BackupProgress(a.path, furthest.progress, Math.max(a.readSeconds, b.readSeconds),
                Math.max(a.openTime, b.openTime), furthest.novel, a.opened || b.opened);
    }

    /** 小说比较先看章，再看字符；旧记录没有锚点则退回章内页码。 */
    static boolean isFurther(BackupProgress incoming, Prefs.Progress local, Prefs.NovelPosition localNovel) {
        if (incoming.novel != null) {
            Prefs.NovelPosition remote = incoming.novel;
            if (localNovel == null) return true;
            if (remote.chapter != localNovel.chapter) return remote.chapter > localNovel.chapter;
            if (remote.finished != localNovel.finished) {
                if (!remote.finished && remote.chapters > localNovel.chapters) return true;
                return remote.finished;
            }
            if (remote.character >= 0 && localNovel.character >= 0) {
                if (remote.character != localNovel.character) return remote.character > localNovel.character;
                if (remote.illustration >= 0 && localNovel.illustration >= 0)
                    return remote.illustration > localNovel.illustration;
                if (remote.illustration != localNovel.illustration)
                    return remote.chapterFraction > localNovel.chapterFraction;
                return false;
            }
            if (remote.character >= 0 && incoming.progress != null && local != null
                    && incoming.progress.page == local.page && incoming.progress.ratio == local.ratio) return true;
        } else if (localNovel != null) {
            // V1 只有章内页码，没有章号。不能用它覆盖已知章节。
            return false;
        }
        Prefs.Progress p = incoming.progress;
        return p != null && (local == null || p.page > local.page
                || (p.page == local.page && p.ratio > local.ratio + 0.01f));
    }

    private static String jsonStringArray(java.util.List<String> list) {
        checkedCount(list.size());
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(jsonQuote(list.get(i)));
        }
        return sb.append(']').toString();
    }

    /** JSON 字符串字面量：只转义必须要转义的那几个字符 */
    private static String jsonQuote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /** 浮点数：避开 `1.0E-4` 这种科学计数法，并拦截 NaN/Infinity 防导出非法 JSON */
    private static String jsonNum(float f) {
        if (!Float.isFinite(f) || f == 0f) return "0";
        String s = String.format(java.util.Locale.US, "%.4f", f);
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        return end == 0 ? "0" : s.substring(0, end);
    }

}
