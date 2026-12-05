import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「恢复默认设置」的白名单完整性护栏（1.13.5）。
 *
 * <p>为什么要有这套测试：{@code Prefs.resetToDefaults()} 用的是**白名单**——
 * 只有列进 {@code PREF_KEYS} 的键才会被恢复。白名单的好处是「忘了加」最多
 * 让某项设置没恢复（用户再点一次），坏处是**忘了加本身没有任何提示**，
 * 功能会静默地只做一半。
 *
 * <p>这个测试把「忘了加」变成构建失败：它拿 {@code Prefs.java} 的源码扫出
 * 所有走 SharedPreferences 的键，逐个要求分类——
 * <ul>
 *   <li>用户攒下的<b>数据</b>（最近/收藏/进度/阅读时长/书签/每日统计）：
 *       必须**不**在 PREF_KEYS 里。放进来就是把「改设置」写成了「删数据」。</li>
 *   <li>其余<b>设置项</b>：必须在 PREF_KEYS 里。</li>
 * </ul>
 * 新加一个设置却忘了往 PREF_KEYS 加，这里立刻红；往白名单里塞了数据键，也立刻红。
 *
 * <p>另外两条小护栏：白名单里不许有重复，也不许有 Prefs.java 里根本不存在的键
 * （拼错一个字母的话，恢复默认会静默漏掉那一项，跟忘了加一样的病）。
 *
 * <p>用法: bash tools/next_volume_test/run.sh
 */
public class ResetDefaultsTest {

    static int passed = 0;
    static int failed = 0;

    /**
     * 用户攒下的数据，**不能**被「恢复默认设置」碰。
     *
     * <p>加新前缀时要想清楚：这个键是「设置」还是「用户的数据」？
     * 想不清楚就先按数据算（宁可恢复默认少做一点，也别擦掉找不回来的东西）。
     */
    static final String[] DATA_PREFIXES = {
            "ds_",     // 每日阅读秒数统计
            "bm_",     // 书签内容
            "bmidx",   // 书签路径索引（用 startsWith 匹配，涵盖 bmidx 与 bmidx_migrated）
            "pg2_",    // 阅读进度（新键）
            "pg_",     // 阅读进度（老键，path.hashCode）
            "rt_",     // 每本阅读时长
            "ot_",     // 每本打开时间
            "comicrtl_", // 每本漫画的翻页方向
            "vert_",   // 每本的阅读模式
            "br_",     // 每本的亮度
            "read_",   // 每本「已读」标记（1.22.0，「新」角标用；打开过就算读过）
            // 每本小说读到第几章（1.23.0）。⚠️ 扫描器抓不到它（代码里写的是
            // 常量 K_NOVEL_CH 拼 keyOf(path)，没有字符串字面量落在 sp.getX 参数里），
            // 所以这里登记主要是表态：这是用户数据，绝不能被「恢复默认设置」清掉。
            "nch_", "nbk_",
    };

    /** 不按前缀、单独列的数据键 */
    static final String[] DATA_KEYS = {
            "recent",        // 书架最近列表
            "comic_recent",  // 漫画页最近（1.16.2）
            "novel_recent",  // 小说页最近（1.23.0）——与上面两个同性质，是用户数据不是设置
            // 收藏（1.24.19）：三份独立，与最近列表同性质 —— 是用户数据，不是设置。
            // ⚠️ 与 1.19.1 删掉的 fav 不是一回事：那套已整体移除，这里是新的路径集合。
            "fav_pdf", "fav_comic", "fav_novel",
            "purged_fav_bm",         // 收藏/书签的一次性清理标记（1.19.1）
            "purged_recent_nonpdf",  // 非 PDF 最近记录的一次性清理标记（1.21.3）
            "excluded_split_done",   // 排除名单拆两份的一次性迁移标记（1.21.8）
            "partial_comic_folders", // 部分删除失败时继续保留图片漫画
            "seen_at",       // 「新」角标的时间基线（1.22.0，用户看到过哪些内容的状态）
    };

    /**
     * 动态键的前缀：个数不固定（一个分组一个），没法写进 {@code PREF_KEYS}，
     * 只能由 {@code resetToDefaults()} 扫快照按前缀清。这里登记它们，
     * 免得「所有设置键都在白名单里」那条把它们当成漏项。
     */
    static final String[] DYNAMIC_PREFIXES = {
            "novel_style_book_", // 单本排版也是可恢复的设置
            "sec_",    // 「更多」页分组折叠状态
    };

    static boolean isDynamic(String key) {
        for (String p : DYNAMIC_PREFIXES) if (key.startsWith(p)) return true;
        return false;
    }

    public static void main(String[] args) throws Exception {
        String prefs = readAll(findSource("Prefs.java"));
        String more = readAll(findSource("MoreView.java"));

        Set<String> keys = extractKeys(prefs);
        List<String> whitelist = extractWhitelist(prefs);

        check("从 Prefs.java 扫到了键（防止正则失效导致空跑全绿）", keys.size() >= 20);
        check("扫到了白名单（PREF_KEYS）", whitelist.size() >= 20);

        // 1) 白名单无重复
        Set<String> uniq = new LinkedHashSet<>(whitelist);
        check("白名单无重复项", uniq.size() == whitelist.size());

        // 2) 白名单里每个键都真的在 Prefs.java 里出现过（防拼错）
        List<String> typos = new ArrayList<>();
        for (String k : whitelist) {
            if (!keys.contains(k)) typos.add(k);
        }
        check("白名单里的键都在 Prefs.java 里真实存在" + (typos.isEmpty() ? "" : " —— 可疑: " + typos),
                typos.isEmpty());

        // 3) 数据键不得进白名单
        List<String> leaked = new ArrayList<>();
        for (String k : whitelist) {
            if (isData(k)) leaked.add(k);
        }
        check("白名单里没有用户数据键（最近/收藏/进度/书签/统计）"
                        + (leaked.isEmpty() ? "" : " —— 误入: " + leaked),
                leaked.isEmpty());

        // 4) 每个设置键都要在白名单里（动态键除外，它们由 resetToDefaults 扫前缀清）
        List<String> missing = new ArrayList<>();
        for (String k : keys) {
            if (isData(k) || isDynamic(k)) continue;
            if (!whitelist.contains(k)) missing.add(k);
        }
        check("所有设置键都在白名单里（新增设置没漏）"
                        + (missing.isEmpty() ? "" : " —— 漏了: " + missing),
                missing.isEmpty());

        // 5) 入口确实接上了（不然白名单再全也没人调用）
        check("Prefs 暴露了 resetToDefaults()",
                prefs.contains("public static int resetToDefaults()"));
        check("resetToDefaults 用 apply 而不是 commit（非关键写入，不阻塞主线程）",
                methodBody(prefs, "public static int resetToDefaults()").contains(".apply()"));
        // 动态键没法列白名单，必须靠扫快照按前缀清——逐个核对 resetToDefaults 里真的处理了
        for (String p : DYNAMIC_PREFIXES) {
            check("resetToDefaults 里按前缀清了 \"" + p + "\"",
                    methodBody(prefs, "public static int resetToDefaults()")
                            .contains("startsWith(\"" + p + "\")"));
        }
        check("MoreView 有「恢复默认设置」入口",
                more.contains("\"恢复默认设置\""));
        check("MoreView 恢复默认后重建界面（亮度/深色是构造时读的）",
                methodBody(more, "private void confirmResetDefaults()").contains("recreate()"));
        // 1.17.2：书签功能整体移除，这条改为「确认框写明了不会动数据」
        check("确认框写明了不会动用户数据",
                methodBody(more, "private void confirmResetDefaults()").contains("不会动的"));

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /** 是「用户数据」而非「设置」 */
    static boolean isData(String key) {
        if (key.equals("txt_enc_")) return true;
        for (String d : DATA_KEYS) if (d.equals(key)) return true;
        for (String p : DATA_PREFIXES) if (key.startsWith(p)) return true;
        // sec_ 是「更多」页分组折叠状态，属于界面状态，要恢复 → 不算数据
        return false;
    }

    /**
     * 从源码里扫出所有交给 SharedPreferences 的键。
     *
     * <p>抓两类调用：{@code sp.getXxx(参数...)} 与 {@code putXxx(参数...)}，
     * 把**参数区里所有的字符串字面量**都算成键。不要求字面量紧贴左括号，
     * 因为真实代码里常有这种写法：
     * <pre>sp.getInt("home_layout_recent", LAYOUT_GRID)</pre>
     * 动态键（如 {@code "sec_" + key}）会抓到前缀那段，正是我们要的样子。
     */
    static Set<String> extractKeys(String src) {
        Set<String> out = new LinkedHashSet<>();
        Pattern[] calls = {
                Pattern.compile("sp\\.get[A-Za-z]+\\s*\\((.*?)\\)\\s*[;{]", Pattern.DOTALL),
                Pattern.compile("\\.put[A-Za-z]+\\s*\\((.*?)\\)\\s*;", Pattern.DOTALL),
                Pattern.compile("sp\\.contains\\s*\\((.*?)\\)\\s*[;)]", Pattern.DOTALL),
        };
        Pattern literal = Pattern.compile("\"([a-zA-Z0-9_]+)\"");
        for (Pattern call : calls) {
            Matcher cm = call.matcher(src);
            while (cm.find()) {
                Matcher lm = literal.matcher(cm.group(1));
                while (lm.find()) out.add(lm.group(1));
            }
        }
        return out;
    }

    /** 取 PREF_KEYS 数组里的字符串字面量 */
    static List<String> extractWhitelist(String src) {
        List<String> out = new ArrayList<>();
        int at = src.indexOf("PREF_KEYS = {");
        if (at < 0) return out;
        int end = src.indexOf("};", at);
        if (end < 0) return out;
        Matcher m = Pattern.compile("\"([a-zA-Z0-9_]+)\"")
                .matcher(src.substring(at, end));
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** 粗略取一个方法的方法体（到下一个以 4 空格缩进的 } 为止，够用了） */
    static String methodBody(String src, String signature) {
        int at = src.indexOf(signature);
        if (at < 0) return "";
        int end = src.indexOf("\n    }", at);
        return end < 0 ? src.substring(at) : src.substring(at, end);
    }

    static File findSource(String name) {
        File p = new File(".").getAbsoluteFile();
        for (int i = 0; i < 6 && p != null; i++) {
            File f = new File(p, "app/src/com/rita/pdftool/" + name);
            if (f.isFile()) return f;
            p = p.getParentFile();
        }
        throw new RuntimeException("找不到 " + name + "，请在项目根目录运行");
    }

    static String readAll(File f) throws Exception {
        return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }
}
