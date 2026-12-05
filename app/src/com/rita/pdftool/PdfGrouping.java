package com.rita.pdftool;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PDF 分组逻辑（纯 Java，不碰 Android API，方便在电脑上直接跑测试）。
 *
 * 解决的问题：像
 *     Download/PDF/示例系列/第一季/xxx.pdf
 *     Download/PDF/示例系列/第二季/yyy.pdf
 * 这种嵌了两层文件夹的漫画，之前会被拆成「第一季」「第二季」两条互不相干的
 * 记录。现在按「库根的直接子目录」归并，两条合成一条「示例系列」。
 *
 * 分组步骤：
 *   1. computeLibRoot：求所有 PDF 的公共父目录，再把「自己不含 PDF 且只有
 *      一条去路」的层级下探掉，避免把 Download 这种泛目录当库根。
 *   2. build：库根下每个含 PDF 的直接子目录 = 一个条目（内部整棵子树摊平）；
 *      库根里散落的 PDF 合成一个条目，用库根名。
 */
public class PdfGrouping {

    /** 一个显示条目：标题 + 该条目下的全部 PDF（已摊平并排好序） */
    public static class Group {
        public String path = "";
        public String title = "";
        public final List<File> files = new ArrayList<>();
        public int subDirs;        // 内部包含几个子文件夹（>0 说明是合并来的）
        public String cover;       // 封面（首个文件）
        public long latest;        // 最新修改时间

        /** 统计 + 排序，构建完必须调用一次 */
        public void finish() {
            latest = 0;
            Set<String> dirs = new LinkedHashSet<>();
            for (File f : files) {
                latest = Math.max(latest, f.lastModified());
                String parent = f.getParent();
                if (parent != null && !parent.equals(path)) dirs.add(parent);
            }
            subDirs = dirs.size();
            sortFiles();
            if (!files.isEmpty()) cover = files.get(0).getAbsolutePath();
        }

        /** 同一条目内按「相对路径 → 文件名」自然序，保证第一季排在第二季前面 */
        public void sortFiles() {
            final String base = (path == null || path.isEmpty()) ? "" : path + "/";
            Collections.sort(files, (a, b) -> {
                int c = Util.naturalCompare(relPath(a, base), relPath(b, base));
                return c != 0 ? c : Util.naturalCompare(a.getName(), b.getName());
            });
        }

        private static String relPath(File f, String base) {
            String p = f.getAbsolutePath();
            return (!base.isEmpty() && p.startsWith(base)) ? p.substring(base.length()) : f.getName();
        }
    }

    /**
     * 求库根：所有 PDF 的公共父目录；若它自己不含 PDF、且只有一个子目录含 PDF，
     * 就继续往里下探（最多下探到文件所在的那一层）。
     */
    public static File computeLibRoot(List<File> files) {
        if (files == null || files.isEmpty()) return null;

        List<String> common = null;
        for (File f : files) {
            List<String> chain = new ArrayList<>();
            File d = f.getParentFile();
            while (d != null) {
                chain.add(0, d.getAbsolutePath());   // 根在前
                d = d.getParentFile();
            }
            if (common == null) {
                common = chain;
            } else {
                int lim = Math.min(common.size(), chain.size());
                int n = 0;
                while (n < lim && common.get(n).equals(chain.get(n))) n++;
                if (n == 0) return null;                 // 连盘符都不一样，放弃分组
                common = new ArrayList<>(common.subList(0, n));
            }
        }
        if (common == null || common.isEmpty()) return null;

        File root = new File(common.get(common.size() - 1));
        while (true) {
            if (hasDirectPdf(files, root)) break;
            List<File> kids = childDirsWithPdf(files, root);
            if (kids.size() != 1) break;
            root = kids.get(0);
        }
        return root;
    }

    /** 漫画或小说集中在同一个目录时，保留该目录入口；存储根的散书仍直接显示。 */
    static File computeShelfLibRoot(List<File> files, File storageRoot) {
        File root = computeLibRoot(files);
        if (root == null || root.equals(storageRoot) || root.getParentFile() == null) return root;
        for (File f : files) {
            if (!root.equals(f.getParentFile())) return root;
        }
        return root.getParentFile();
    }

    /** Scan scope determines the base, so the only folder is never flattened away. */
    static File scanDisplayRoot(List<File> files, String selected, File primary) {
        if (!selected.isEmpty()) return new File(Util.canonicalPath(selected));
        String prefix = primary.getAbsolutePath();
        if (!prefix.endsWith(File.separator)) prefix += File.separator;
        for (File file : files) {
            if (!file.getAbsolutePath().startsWith(prefix)) {
                List<File> anchors = new ArrayList<>(files);
                anchors.add(new File(primary, ".scan-root"));
                return computeLibRoot(anchors);
            }
        }
        return primary;
    }

    /** 按库根分组（根层：常用系统目录会翻译成中文） */
    public static List<Group> build(List<File> files, File libRoot) {
        return build(files, libRoot, true);
    }

    /**
     * 按库根分组。
     *
     * @param translateCommon 是否把 Download/Documents 等常用系统目录翻成中文。
     *        **只在根层为 true**。进入层级后（{@link #foldersInside}）必须传 false，
     *        否则用户自己建的子目录若也叫 Download 会被显示成「下载」，
     *        同级若再有真名「下载」的目录就出现两条同名条目，无法区分。
     */
    public static List<Group> build(List<File> files, File libRoot, boolean translateCommon) {
        List<Group> out = new ArrayList<>();
        if (files == null || files.isEmpty()) return out;

        if (libRoot == null) {                            // 无法分组：全放一个条目
            Group g = new Group();
            g.path = "";
            g.title = "全部 PDF";
            g.files.addAll(files);
            g.finish();
            out.add(g);
            return out;
        }

        final String rootPath = libRoot.getAbsolutePath();
        Map<String, Group> byDir = new LinkedHashMap<>();
        Group loose = null;

        for (File f : files) {
            File child = childOf(libRoot, f);
            if (child == null) {
                if (loose == null) {                      // 直接躺在库根里的散文件
                    loose = new Group();
                    loose.path = rootPath;
                    loose.title = shortName(rootPath, translateCommon);
                }
                loose.files.add(f);
            } else {
                String cp = child.getAbsolutePath();
                Group g = byDir.get(cp);
                if (g == null) {
                    g = new Group();
                    g.path = cp;
                    g.title = shortName(cp, translateCommon);
                    byDir.put(cp, g);
                }
                g.files.add(f);
            }
        }

        out.addAll(byDir.values());
        if (loose != null) out.add(loose);
        for (Group g : out) g.finish();
        Collections.sort(out, (a, b) -> Util.naturalCompare(a.title, b.title));
        return out;
    }

    /** 含 PDF 的直接子目录（childOf 的去重版） */
    public static List<File> childDirsWithPdf(List<File> files, File dir) {
        Set<String> seen = new LinkedHashSet<>();
        List<File> out = new ArrayList<>();
        for (File f : files) {
            File child = childOf(dir, f);
            if (child != null && seen.add(child.getAbsolutePath())) out.add(child);
        }
        return out;
    }

    // ==================== 进入层级时「该显示什么」 ====================

    /**
     * 点进某条目后要展示的子文件夹列表。
     * 返回空列表 = 这一层没有子文件夹可展示，直接显示九宫格。
     *
     * 例：点进「示例系列」→ [第一季, 第二季]；点进「第一季」→ 空（直接出文件）。
     */
    public static List<Group> foldersInside(Group g) {
        if (g == null || g.path == null || g.path.isEmpty()) return new ArrayList<>();
        // ⚠️ translateCommon = false：进入层级后用户目录名一律原样显示（见 build 的注释）
        List<Group> kids = build(g.files, new File(g.path), false);
        // 唯一一条就是「本目录散文件」→ 没有真子文件夹
        if (kids.size() == 1 && g.path.equals(kids.get(0).path)) return new ArrayList<>();

        // 「本目录散文件」那条改个中性标题，并排到最前（它是本层的直接文件，不是子目录）
        List<Group> rest = new ArrayList<>();
        Group loose = null;
        for (Group k : kids) {
            if (k.path.equals(g.path)) {
                k.title = "本目录文件";
                loose = k;
            } else {
                rest.add(k);
            }
        }
        Collections.sort(rest, (a, b) -> Util.naturalCompare(a.title, b.title));
        if (loose != null) rest.add(0, loose);
        return rest;
    }

    // ==================== 系列折叠（1.9.2）====================

    /**
     * 一个「漫画系列」：共享名字前缀的一组文件。
     *
     * <p>比如同一个目录下的
     * {@code 示例A 1-5話.pdf / 示例A 12-17話.pdf / 示例A 105-111話.pdf …}
     * 会折叠成一条「示例A · 21 本 · 读到第 118 話」。
     */
    public static class Series {
        /** 系列名（去掉话数后缀的那部分，已 trim） */
        public String name = "";
        /** 所在目录 */
        public String dir = "";
        public final List<File> files = new ArrayList<>();
        /** 本系列里「话数」能覆盖到的范围，用于显示进度 */
        public int minChapter = Integer.MAX_VALUE;
        public int maxChapter = Integer.MIN_VALUE;
        /** 有没有成功解析出话数（全都没解析出来就不显示话数区间） */
        public boolean hasChapters = false;

        public String title() {
            if (files.size() == 1) return Util.displayName(files.get(0).getAbsolutePath());
            if (hasChapters) return name + " · " + files.size() + " 本 · " + minChapter + "–" + maxChapter + " 話";
            return name + " · " + files.size() + " 本";
        }
    }

    /**
     * 从文件名里抠出系列名和话数。
     *
     * <p>匹配这些真实存在的形态（本机实测样本）：
     * <pre>
     *   示例A 1-5話.pdf          → ("示例A", 1)
     *   示例A 117話.pdf          → ("示例A", 117)
     *   示例A 112-113話.pdf      → ("示例A", 112)
     *   示例系列 14-15話.pdf     → ("示例系列", 14)
     *   第12話 xxx.pdf          → (前缀, 12)
     * </pre>
     *
     * <p>策略：找**第一个**「数字（-数字）? 話/话/回/集/卷/册/章」的位置，
     * 它前面那段当系列名、它里面的第一个数字当起始话数。
     * 找不到就返回 null（这个文件不参与折叠）。
     *
     * <p>⚠️ 系列名去掉尾部空白和常见分隔符后再 trim，这样
     * {@code "示例A "} 和 {@code "示例A"} 会归到同一个系列。
     */
    private static final java.util.regex.Pattern SERIES_CHAPTER_RE =
            java.util.regex.Pattern.compile("(\\d+)\\s*(?:[-~—–～]\\s*\\d+\\s*)?[話话回集卷册章]");
    private static final java.util.regex.Pattern SERIES_TRAIL_RE =
            java.util.regex.Pattern.compile("[\\s\\-_·:：.。]+$");

    static Series parseSeries(File f) {
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        if (stem.isEmpty()) return null;

        // 数字（可能带 -/~/～ 连接第二段）后跟单位
        java.util.regex.Matcher m = SERIES_CHAPTER_RE.matcher(stem);
        if (!m.find()) return null;

        String prefix = stem.substring(0, m.start()).trim();
        // 去掉尾部的分隔符（"示例A -" / "示例A：" 之类）
        prefix = SERIES_TRAIL_RE.matcher(prefix).replaceAll("").trim();
        // 前缀太短（比如只有 "第"）就当解析失败，避免把一堆无关文件折叠在一起
        if (prefix.length() < 2) return null;

        Series s = new Series();
        s.name = prefix;
        s.dir = f.getParent();
        s.files.add(f);
        try {
            s.minChapter = Integer.parseInt(m.group(1));
            s.maxChapter = s.minChapter;
            s.hasChapters = true;
        } catch (NumberFormatException ignored) { }
        return s;
    }

    /**
     * 把一组文件按「同目录 + 同系列名」折叠。
     *
     * <p>只折叠**至少 2 本**的系列——单本没有折叠意义，直接平铺。
     *
     * <p>返回的顺序：先按原来的排序顺序保留「非系列文件」，系列整体插在
     * 它第一个成员原本出现的位置，这样视觉顺序不会跳。
     */
    public static List<Object> foldSeries(List<File> sorted) {
        List<Object> out = new ArrayList<>();
        if (sorted == null || sorted.isEmpty()) return out;

        // key = dir + "\u0000" + name
        Map<String, Series> byKey = new LinkedHashMap<>();
        Map<String, Integer> firstIndex = new LinkedHashMap<>();
        String[] keys = new String[sorted.size()];

        for (int i = 0; i < sorted.size(); i++) {
            File f = sorted.get(i);
            Series parsed = parseSeries(f);
            if (parsed == null) continue;
            String key = parsed.dir + "\u0000" + parsed.name.toLowerCase();
            keys[i] = key;
            Series s = byKey.get(key);
            if (s == null) {
                byKey.put(key, parsed);
                firstIndex.put(key, i);
            } else {
                s.files.add(f);
                if (parsed.hasChapters) {
                    s.hasChapters = true;
                    s.minChapter = Math.min(s.minChapter, parsed.minChapter);
                    s.maxChapter = Math.max(s.maxChapter, parsed.maxChapter);
                }
            }
        }

        // 只保留 ≥2 本的
        Map<String, Series> keep = new LinkedHashMap<>();
        for (Map.Entry<String, Series> e : byKey.entrySet()) {
            if (e.getValue().files.size() >= 2) keep.put(e.getKey(), e.getValue());
        }
        if (keep.isEmpty()) {
            out.addAll(sorted);
            return out;
        }

        for (int i = 0; i < sorted.size(); i++) {
            File f = sorted.get(i);
            String key = keys[i];
            Series s = key == null ? null : keep.get(key);
            if (s == null) { out.add(f); continue; }
            if (firstIndex.get(key) != null && firstIndex.get(key) == i) {
                s.files.sort((a, b) -> Util.naturalCompare(a.getName(), b.getName()));
                out.add(s);
            }
        }
        return out;
    }

    /** 从文件名里取「话数」，取不到返回 -1（排序用） */
    public static int chapterOf(File f) {
        Series s = parseSeries(f);
        return (s != null && s.hasChapters) ? s.minChapter : -1;
    }

    /**
     * 根层条目。只有一条、且那条就是这个目录自己的散文件时返回空 = 直接显示九宫格，
     * 免得让用户对着一条「PDF」白点一次。
     */
    public static List<Group> rootFolders(List<Group> rootEntries, File libRoot) {
        if (rootEntries == null || rootEntries.isEmpty()) return new ArrayList<>();
        if (rootEntries.size() == 1) {
            String rp = (libRoot == null) ? null : libRoot.getAbsolutePath();
            Group only = rootEntries.get(0);
            if (rp == null || rp.equals(only.path)) return new ArrayList<>();
        }
        return rootEntries;
    }

    /** dir 里是否有直接躺着的 PDF */
    public static boolean hasDirectPdf(List<File> files, File dir) {
        String p = dir.getAbsolutePath();
        for (File f : files) {
            String fp = f.getParent();
            if (fp != null && fp.equals(p)) return true;
        }
        return false;
    }

    /** f 属于 dir 的哪个直接子目录；f 直接躺在 dir 里则返回 null */
    public static File childOf(File dir, File f) {
        String dp = dir.getAbsolutePath();
        File prev = null;
        File d = f.getParentFile();
        while (d != null) {
            if (d.getAbsolutePath().equals(dp)) return prev;
            prev = d;
            d = d.getParentFile();
        }
        return null;
    }

    /** 目录名（常用目录转中文）。'/' 和 '\' 都认，方便在 PC 上直接跑测试 */
    public static String shortName(String path) {
        return shortName(path, false);
    }

    /**
     * 目录名。{@code translateCommon} = true 时把 Download/Documents 等
     * 常用系统目录翻成中文。
     *
     * <p>⚠️ **翻译只该作用于库根那一层**（1.9.1 修）。
     *
     * <p>原来无条件翻译，于是用户自己的子目录如果也叫 {@code Download}，
     * 在层级里会显示成「下载」；更糟的是同一层若还有一个真的叫「下载」的
     * 目录，就会出现**两条标题完全相同的条目**，用户分不清点哪个。
     * 系统目录名换成中文是「帮助理解」，用户自己建的目录名就该原样显示。
     */
    public static String shortName(String path, boolean translateCommon) {
        if (path == null) return "";
        if (path.equals("/") || path.isEmpty()) return "内部存储";
        int i = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String n = i >= 0 ? path.substring(i + 1) : path;
        if (n.isEmpty()) return "内部存储";
        if (!translateCommon) return n;
        switch (n) {
            case "Download": return "下载";
            case "Documents": return "文档";
            case "Pictures": return "图片";
            case "Movies": return "视频";
            case "Music": return "音乐";
            case "DCIM": return "相机";
            case "Books": return "书籍";
            default: return n;
        }
    }
}
