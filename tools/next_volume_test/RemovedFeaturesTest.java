import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 已删功能的**回归守卫**（1.20.0）。
 *
 * <p>来由：1.17~1.19 连续删掉了书签、收藏、搜索框、筛选条。这些东西
 * 删掉后最容易「复活」——复制一段旧代码、补一个旧键、把注释里的写法抄回来，
 * 编译器一律不报错，只有下次审查时才会发现。
 *
 * <p>⚠️ 1.24.19 收藏**重新做了**（主人要求，三书架各一份，按路径存一个集合）。
 * 所以 {@code getFavRaw} / {@code setFavRaw} 这两个名字重新合法了，
 * 已从禁用表里移除。但**旧那套**依旧禁：bookmark 式双向索引（{@code bmidx} /
 * {@code bm_}）、干净的 {@code "fav"} 键、{@code "comic_fav"} 键、
 * 以及 {@code getComicFavRaw} 那套双方法命名——新实现只有一份
 * {@code getFav(int scope)}，scope 区分三个书架，不该再出现第二套。
 *
 * <p>这里直接扫源码文本，把「已经不存在的东西」钉成断言：
 * <ul>
 *   <li>类 / 方法 / 键名：{@code SearchField}、{@code getFavRaw}、
 *       {@code fav} / {@code comic_fav} / {@code bmidx} / {@code bm_} /
 *       {@code folder_filter} / {@code home_layout_fav}；</li>
 *   <li>资源名：{@code action_fav} / {@code action_unfav}；</li>
 *   <li>反向断言：{@code purgeRemovedStores} 还在（防止有人把迁移清理当死代码删了）。</li>
 * </ul>
 *
 * <p>扫码前会先把 {@code Prefs.purgeRemovedStores()} 整段挖掉——它是唯一
 * 允许出现这些键的地方（清理旧版本残留），不算违规。
 *
 * <p>纯文本扫描，不依赖 Android API，PC 上直接跑。
 */
public class RemovedFeaturesTest {

    static int passed = 0;
    static int failed = 0;

    /** 违规片段 → 说明 */
    static final String[][] FORBIDDEN = {
            {"SearchField", "搜索框类已删除（1.17.4）"},
            // 1.24.19：getFavRaw / setFavRaw 重新启用（新的路径集合实现），
            // 但分书架的**双方法**老写法不许回来 —— 一套 scope 参数就够。
            {"getComicFavRaw", "分书架的收藏双方法已废弃（1.24.19 改为 scope 参数）"},
            {"setComicFavRaw", "分书架的收藏双方法已废弃（1.24.19 改为 scope 参数）"},
            {"Prefs.Bookmark", "书签数据类已删除（1.19.1）"},
            {"bookmarkedPaths", "书签索引已删除（1.19.1）"},
            {"\"fav\"", "收藏键 fav 已删除（1.19.1）"},
            {"\"comic_fav\"", "漫画收藏键已删除（1.19.1）"},
            {"\"bmidx\"", "书签索引键已删除（1.19.1）"},
            {"\"bm_\"", "书签键前缀已删除（1.19.1）"},
            {"\"folder_filter\"", "筛选档位键已删除（1.19.0）"},
            {"\"home_layout_fav\"", "收藏页排布键已删除（1.19.1）"},
    };

    public static void main(String[] args) throws Exception {
        File root = findRoot();
        check("找到项目根", root != null);
        if (root == null) {
            finish();
            return;
        }

        File srcDir = new File(root, "app/src");
        File prefs = new File(srcDir, "com/rita/pdftool/Prefs.java");
        check("Prefs.java 存在", prefs.isFile());

        List<File> files = new ArrayList<>();
        collect(srcDir, files);
        check("扫描到 ≥ 30 个 java 文件（实际 " + files.size() + "）", files.size() >= 30);

        // 迁移清理方法里允许出现旧键；两个方法都要挖掉
        String prefsText = stripMethod(stripMethod(read(prefs), "purgeRemovedStores"),
                "purgeRemovedFeatures");
        check("Prefs 仍有 purgeRemovedStores（旧键清理不能被当死代码删）",
                read(prefs).contains("purgeRemovedStores"));

        int hits = 0;
        for (File f : files) {
            String text = f.equals(prefs) ? prefsText : read(f);
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                for (String[] rule : FORBIDDEN) {
                    if (lines[i].contains(rule[0])) {
                        hits++;
                        System.out.println("  ✗ " + rel(root, f) + ":" + (i + 1)
                                + " 出现 " + rule[0] + " —— " + rule[1]);
                    }
                }
            }
        }
        check("源码里没有已删功能的标识符 / 键（命中 " + hits + " 处）", hits == 0);

        File strings = new File(root, "app/res/values/strings.xml");
        String stringsText = read(strings);
        check("strings.xml 没有 action_fav", !stringsText.contains("name=\"action_fav\""));
        check("strings.xml 没有 action_unfav", !stringsText.contains("name=\"action_unfav\""));
        check("strings.xml 有「移出最近列表」文案",
                stringsText.contains("name=\"action_remove_recent\""));
        check("HomeView 用了 action_remove_recent",
                read(new File(srcDir, "com/rita/pdftool/HomeView.java"))
                        .contains("R.string.action_remove_recent"));

        finish();
    }

    /** 从当前目录向上找含 app/src/com/rita/pdftool/Prefs.java 的目录 */
    static File findRoot() {
        File d = new File("").getAbsoluteFile();
        for (int i = 0; i < 8 && d != null; i++) {
            if (new File(d, "app/src/com/rita/pdftool/Prefs.java").isFile()) return d;
            d = d.getParentFile();
        }
        return null;
    }

    static void collect(File dir, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    /** 把指定方法（含方法体）从文本里挖掉，用于豁免唯一允许出现旧键的迁移方法 */
    static String stripMethod(String text, String methodName) {
        int sig = text.indexOf(methodName + "(");
        if (sig < 0) return text;
        int brace = text.indexOf('{', sig);
        if (brace < 0) return text;
        int depth = 0;
        for (int i = brace; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return text.substring(0, brace) + text.substring(i + 1);
            }
        }
        return text;
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String rel(File root, File f) {
        return root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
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

    static void finish() {
        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }
}
