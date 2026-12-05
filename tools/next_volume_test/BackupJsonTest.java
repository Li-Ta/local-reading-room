import com.rita.pdftool.BackupFormat;
import com.rita.pdftool.Prefs;

/**
 * 备份 JSON 的**格式**（1.14.19 从 {@code Prefs} 拆出 BackupFormat 时补）。
 *
 * <p>为什么要测：备份是换机时唯一的数据出口，而它的失败方式是**静默**的——
 * 转义漏一个引号、换行没转、数字格式变了，都不会当场报错，等用户在新手机上
 * 导入时才发现「只恢复了一半」或者「整份文件损坏」。
 *
 * <p>这里锁三件事：
 * <ol>
 *   <li>字段名/层级不变（磁盘上的契约，改了历史备份就作废）；</li>
 *   <li>字符串转义：引号、反斜杠、换行、制表符、控制字符；</li>
 *   <li>数字不用科学计数法、整数不带 `.0`。</li>
 * </ol>
 *
 * <p>1.19.1：书签与收藏整体移除，这两个字段不再出现；转义/数字改用
 * 进度条目的 path 与 ratio 来锁（走的是同一套 jsonQuote/jsonNum）。
 *
 * <p>{@code Prefs.Progress} 的构造器是包级可见，这里走反射（和 ProgressTest 同一套做法）。
 */
public class BackupJsonTest {

    private static final String APP_NAME = "本地阅览室";
    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        testEmptyShape();
        testEscaping();
        testNumbers();
        testProgressShape();
        testFavoritesAndIllustration();

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    static BackupFormat.Backup emptyBackup() {
        return new BackupFormat.Backup();
    }

    /** 空备份也要是一份合法、结构完整的 JSON */
    static void testEmptyShape() {
        String json = BackupFormat.toJson(emptyBackup(), APP_NAME);
        check("含 app 字段", json.contains("\"app\": \"" + APP_NAME + "\""));
        check("含 version 字段且为 4", json.contains("\"version\": 4"));
        check("含 exportedAt", json.contains("\"exportedAt\": "));
        check("空 recent 渲染成 []", json.contains("\"recent\": []"));
        check("空 progress 渲染成 []", json.contains("\"progress\": [\n"));
        check("整体大括号闭合", json.trim().endsWith("}"));
        check("不再输出 favourites 字段", !json.contains("favourites"));
        check("不再输出 bookmarks 字段", !json.contains("bookmarks"));
    }

    /** 转义：一条含特殊字符的路径必须原样还原，否则整份 JSON 会被撕坏 */
    static void testEscaping() {
        BackupFormat.Backup b = emptyBackup();
        b.progresses.add(new BackupFormat.BackupProgress(
                "/sdcard/他说\"你好\"\n第二行\t制表\\反斜杠\u0001控制符.pdf", null, 0L, 0L));
        String json = BackupFormat.toJson(b, APP_NAME);

        check("双引号被转义", json.contains("\\\"你好\\\""));
        check("换行/制表转成字面量", json.contains("第二行\\t制表"));
        check("反斜杠被转义", json.contains("\\\\反斜杠"));
        check("控制字符转成 \\u0001", json.contains("\\u0001"));
        check("路径里没有裸换行", !json.contains("第二行\n"));
    }

    /** 数字：不用科学计数法，整数不带 .0 */
    static void testNumbers() throws Exception {
        java.lang.reflect.Constructor<?> c = Prefs.Progress.class
                .getDeclaredConstructor(int.class, int.class, float.class);
        c.setAccessible(true);

        BackupFormat.Backup b = emptyBackup();
        b.progresses.add(new BackupFormat.BackupProgress("/a.pdf",
                (Prefs.Progress) c.newInstance(0, 10, 0f), 0L, 0L));
        b.progresses.add(new BackupFormat.BackupProgress("/b.pdf",
                (Prefs.Progress) c.newInstance(5, 10, 0.5f), 0L, 0L));
        b.progresses.add(new BackupFormat.BackupProgress("/c.pdf",
                (Prefs.Progress) c.newInstance(9, 10, 1f), 0L, 0L));
        String json = BackupFormat.toJson(b, APP_NAME);

        check("0 → \"0\"", json.contains("\"ratio\": 0,"));
        check("0.5 → \"0.5\"", json.contains("\"ratio\": 0.5,"));
        check("1 → \"1\"（不带 .0）", json.contains("\"ratio\": 1,"));
        check("没有科学计数法", !json.contains("E-") && !json.contains("e-"));
    }

    /** 进度条目：有 Progress 时写四个字段，没有时只写时长/打开时间 */
    static void testProgressShape() throws Exception {
        java.lang.reflect.Constructor<?> c = Prefs.Progress.class
                .getDeclaredConstructor(int.class, int.class, float.class);
        c.setAccessible(true);

        BackupFormat.Backup b = emptyBackup();
        Object p = c.newInstance(10, 100, 0.4f);
        b.progresses.add(new BackupFormat.BackupProgress("/sdcard/y.pdf",
                (Prefs.Progress) p, 3600L, 1700000000000L));
        b.progresses.add(new BackupFormat.BackupProgress("/sdcard/z.pdf", null, 5L, 0L));

        String json = BackupFormat.toJson(b, APP_NAME);
        check("进度含 page/total/ratio",
                json.contains("\"page\": 10") && json.contains("\"total\": 100")
                        && json.contains("\"ratio\": 0.4"));
        check("进度含 readSeconds/openTime",
                json.contains("\"readSeconds\": 3600") && json.contains("\"openTime\": 1700000000000"));
        check("没有 Progress 的条目不带 page 字段",
                !json.contains("\"path\": \"/sdcard/z.pdf\", \"page\""));
    }

    static void testFavoritesAndIllustration() {
        BackupFormat.Backup b = emptyBackup();
        b.pdfFavorites.add("/Books/a.pdf");
        b.comicFavorites.add("/Books/Comic Folder");
        b.novelFavorites.add("/Books/b.epub");
        b.progresses.add(new BackupFormat.BackupProgress("/Books/b.epub", null, 0, 0,
                new Prefs.NovelPosition(0, 1, 0, .5f, false, 3), false));
        String json = BackupFormat.toJson(b, APP_NAME);
        check("分别保存三个书架的收藏，包括图片文件夹",
                json.contains("\"pdfFavorites\": [\"/Books/a.pdf\"]")
                && json.contains("\"comicFavorites\": [\"/Books/Comic Folder\"]")
                && json.contains("\"novelFavorites\": [\"/Books/b.epub\"]"));
        check("保存插图序号且保留正文锚点",
                json.contains("\"character\": 0") && json.contains("\"illustration\": 3"));
    }

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  ✓ " + name); }
        else { failed++; System.out.println("  ✗ " + name); }
    }
}
