package com.rita.pdftool;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;

/**
 * 小说数据层的 PC 侧测试（不需要设备、不需要 Android SDK）。
 *
 * <p>做法与 {@code next_volume_test} 一致：<b>直接编译并运行生产代码</b>
 * （`NovelSource.java` / `TxtNovelSource.java`），不是复制一份逻辑来测。
 *
 * <p>为什么这一层值得单独测：编码探测和分章全是「输入错一个字节、
 * 输出整本乱码」的类型，装到手机上肉眼很难判对错——乱码和渣排版看着都像"这书就这样"。
 */
public class NovelSourceTest {

    static int pass = 0, fail = 0;

    static void ok(String name, boolean cond, String detail) {
        if (cond) { pass++; System.out.println("  ✓ " + name); }
        else { fail++; System.out.println("  ✗ " + name + "  << " + detail); }
    }

    static void eq(String name, Object want, Object got) {
        ok(name, want == null ? got == null : want.equals(got),
                "期望=" + want + " 实际=" + got);
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("novel-test").toFile();

        System.out.println("=== 编码探测 ===");
        byte[] utf8 = "第一章 测试\n\n中文内容".getBytes("UTF-8");
        eq("UTF-8 判定", Charset.forName("UTF-8"), NovelSource.detectCharset(utf8, utf8.length));

        byte[] gbk = "第一章 测试\n\n中文内容".getBytes("GB18030");
        eq("GB18030 判定", Charset.forName("GB18030"),
                NovelSource.detectCharset(gbk, gbk.length));

        byte[] bom = new byte[utf8.length + 3];
        bom[0] = (byte) 0xEF; bom[1] = (byte) 0xBB; bom[2] = (byte) 0xBF;
        System.arraycopy(utf8, 0, bom, 3, utf8.length);
        eq("UTF-8 BOM", Charset.forName("UTF-8"), NovelSource.detectCharset(bom, bom.length));
        eq("UTF-8 BOM 跳过 3 字节", 3,
                NovelSource.skipBom(bom, bom.length, Charset.forName("UTF-8")));

        byte[] u16 = "第一章".getBytes("UTF-16LE");
        byte[] u16bom = new byte[u16.length + 2];
        u16bom[0] = (byte) 0xFF; u16bom[1] = (byte) 0xFE;
        System.arraycopy(u16, 0, u16bom, 2, u16.length);
        eq("UTF-16LE BOM", Charset.forName("UTF-16LE"),
                NovelSource.detectCharset(u16bom, u16bom.length));

        ok("纯 ASCII 按 UTF-8", NovelSource.isValidUtf8("hello".getBytes("UTF-8"), 5), "");

        System.out.println("=== 换行归一 ===");
        eq("CRLF", "a\nb", NovelSource.normalizeNewlines("a\r\nb"));
        eq("单独 CR", "a\nb", NovelSource.normalizeNewlines("a\rb"));
        eq("已经是 LF 时原样", "a\nb", NovelSource.normalizeNewlines("a\nb"));

        System.out.println("=== txt 分章 ===");
        String withHeads = "前言部分\n\n第一章 开始\n正文一\n\n第二章 继续\n正文二\n";
        TxtNovelSource.Split s1 = TxtNovelSource.splitChapters(withHeads);
        eq("认出 3 段", 3, s1.texts.length);
        eq("第一段标题", "前言", s1.titles[0]);
        eq("第二段标题", "第一章 开始", s1.titles[1]);
        eq("第三段标题", "第二章 继续", s1.titles[2]);
        ok("正文归属正确", s1.texts[1].contains("正文一") && !s1.texts[1].contains("正文二"),
                s1.texts[1]);

        String chineseNum = "第一节 起\n甲\n第十回 落\n乙";
        TxtNovelSource.Split s2 = TxtNovelSource.splitChapters(chineseNum);
        eq("中文数字章节", 2, s2.texts.length);
        eq("第一节标题", "第一节 起", s2.titles[0]);
        eq("第十回标题", "第十回 落", s2.titles[1]);

        // 关键反例：正文里的「第二天」「第三回合」不能被当标题
        String tricky = "第一章 真标题\n他第二天醒来，第三回合又输了。\n第三天走了。";
        TxtNovelSource.Split s3 = TxtNovelSource.splitChapters(tricky);
        eq("误判防护：只切 1 章", 1, s3.texts.length);
        ok("正文完整保留", s3.texts[0].contains("第二天") && s3.texts[0].contains("第三回合"),
                s3.texts[0]);
        String rounds = "开局了。\n第二回合他赢了。\n第三回合他输了。\n一切都结束了。";
        TxtNovelSource.Split fight = TxtNovelSource.splitChapters("第一章 对决\n" + rounds);
        eq("行首的回合不分章", 1, fight.texts.length);
        eq("连续回合正文逐字保留", rounds, fight.texts[0]);
        TxtNovelSource.Split consecutive = TxtNovelSource.splitChapters(
                "第一章开端\n第二回：转折\n正文\n第三章");
        eq("连续标题和末尾标题均保留", "第一章开端|第二回：转折|第三章",
                String.join("|", consecutive.titles));
        eq("正文和章名保持对应", "|正文|", String.join("|", consecutive.texts));
        TxtNovelSource.Split volumes = TxtNovelSource.splitChapters("第一卷 上\n第二卷 下\n第一章 初见\n正文");
        eq("连续卷标题不覆盖", "第一卷 上\n第二卷 下\n正文", volumes.texts[0]);

        String noHead = repeat("字", 9000);
        TxtNovelSource.Split s4 = TxtNovelSource.splitChapters(noHead);
        eq("无标题按字数切块", 3, s4.texts.length);
        eq("兜底标题", "第 1 节", s4.titles[0]);

        String volume = "第一章 上\n正文\n第二卷 转折\n第二章 下\n正文2";
        TxtNovelSource.Split s5 = TxtNovelSource.splitChapters(volume);
        eq("卷不单独成章", 2, s5.texts.length);
        ok("卷标题带到下一章开头", s5.texts[1].startsWith("第二卷"),
                s5.texts[1]);
        ok("上一章没被卷标题污染", !s5.texts[0].contains("第二卷"), s5.texts[0]);

        System.out.println("=== 超长单章截断 ===");
        String huge = repeat("a", 120500) + "𠮷👩🏽‍💻";
        eq("超长章尾正文保留", huge, TxtNovelSource.splitChapters("第一章 开始\n" + huge).texts[0]);
        String rare = "ASCII letters before 𠮷👩🏽‍💻";
        for (String enc : new String[]{"UTF-16LE", "UTF-16BE"}) {
            byte[] encoded = rare.getBytes(Charset.forName(enc));
            Charset detected = NovelSource.detectCharset(encoded, encoded.length);
            eq("无 BOM 的 " + enc, enc, detected.name());
            eq("无 BOM 不丢首字", 0, NovelSource.skipBom(encoded, encoded.length, detected));
        }
        eq("命名实体及补充平面字符", "©≠𠮷# &#65; �", EpubNovelSource.decodeEntities("&copy;&ne;&#x20BB7;&#35; &amp;#65; &#xD800;"));

        System.out.println("=== 完整 txt 文件 ===");
        File f1 = new File(tmp, "小说A.txt");
        Files.write(f1.toPath(), ("第一章 开端\n内容甲\n\n第二章 结局\n内容乙")
                .getBytes("GB18030"));
        TxtNovelSource t1 = new TxtNovelSource(f1);
        eq("GBK 文件章数", 2, t1.chapterCount());
        eq("书名去扩展名", "小说A", t1.bookTitle());
        eq("kind", "txt", t1.kind());
        ok("中文没乱码", t1.text(0).contains("内容甲"), t1.text(0));
        t1.close();

        System.out.println("=== XHTML → 文本 ===");
        String html = "<html><head><style>p{color:red}</style></head><body>"
                + "<h1>标题一</h1><p>第一段</p><p>第二&amp;段</p><br/>尾"
                + "<script>var x=1</script></body></html>";
        String plain = EpubNovelSource.htmlToText(html);
        ok("去掉 style 内容", !plain.contains("color:red"), plain);
        ok("去掉 script 内容", !plain.contains("var x"), plain);
        ok("实体还原", plain.contains("第二&段"), plain);
        ok("段落分开", plain.contains("第一段\n") && plain.contains("标题一"), plain);
        ok("br 转换行", plain.contains("尾"), plain);

        eq("nbsp", "a b", EpubNovelSource.decodeEntities("a&nbsp;b"));
        eq("&amp;lt; 只解一层", "&lt;", EpubNovelSource.decodeEntities("&amp;lt;"));
        eq("十进制实体", "A", EpubNovelSource.decodeEntities("&#65;"));
        eq("十六进制实体", "A", EpubNovelSource.decodeEntities("&#x41;"));

        System.out.println("=== 删掉正文开头的重复章名 ===");
        // 屏上会画两遍：NovelTextView 自绘的章名 + 正文第一行自带的 <h2>
        eq("完全同名要删", "正文一\n正文二",
                EpubNovelSource.stripLeadingTitle("第一章 起步\n正文一\n正文二", "第一章 起步"));
        eq("全角空格也算同名", "正文一",
                EpubNovelSource.stripLeadingTitle("第一章　起步\n正文一", "第一章 起步"));
        // 正文第一行是同名前缀但还有别的字 → 是真正文，不能删
        eq("前缀相同但不是同名要留", "第一章 起步（下）\n正文",
                EpubNovelSource.stripLeadingTitle("第一章 起步（下）\n正文", "第一章 起步"));
        eq("开头的空行不影响判定", "正文",
                EpubNovelSource.stripLeadingTitle("\n\n第一章 起步\n正文", "第一章 起步"));
        // ⚠️ 整章只有标题一行 → 保住它，不能让这一章变空白
        eq("只剩标题就留着", "第一章 起步",
                EpubNovelSource.stripLeadingTitle("第一章 起步", "第一章 起步"));
        eq("标题就是最后一行", "第一章 起步",
                EpubNovelSource.stripLeadingTitle("第一章 起步\n\n", "第一章 起步"));
        eq("标题为空不删", "正文", EpubNovelSource.stripLeadingTitle("正文", ""));

        System.out.println("=== epub 路径 ===");
        eq("相对归一", "OEBPS/Text/ch1.xhtml",
                EpubNovelSource.normPath("OEBPS/Text", "../Text/ch1.xhtml"));
        eq("去掉 ./", "ch1.xhtml", EpubNovelSource.normPath("", "./ch1.xhtml"));
        eq("目录", "OEBPS", EpubNovelSource.dirOf("OEBPS/content.opf"));
        eq("无目录", "", EpubNovelSource.dirOf("content.opf"));
        eq("去扩展名", "book", EpubNovelSource.stripExt("book.epub"));
        eq("属性取值", "ch1.xhtml", EpubNovelSource.attr("<a href=\"ch1.xhtml\">", "href"));

        System.out.println("=== epub 端到端 ===");
        File ep = makeEpub(tmp);
        try {
            EpubNovelSource es = new EpubNovelSource(ep, tmp);
            eq("epub 章数", 2, es.chapterCount());
            eq("epub 书名取 OPF", "测试之书", es.bookTitle());
            eq("epub kind", "epub", es.kind());
            ok("第一章标题来自 NCX", es.title(0).contains("开端"), es.title(0));
            ok("正文不含标签", !es.text(0).contains("<"), es.text(0));
            ok("正文有内容", es.text(0).contains("甲甲"), es.text(0));
            es.close();
        } catch (Throwable t) {
            ok("epub 打开", false, String.valueOf(t));
        }

        System.out.println();
        System.out.println("通过 " + pass + " / " + (pass + fail));
        if (fail > 0) System.exit(1);
    }

    static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    /** 造一个最小但结构完整的 epub（container + OPF + NCX + 两个 XHTML） */
    static File makeEpub(File dir) throws Exception {
        File f = new File(dir, "测试书.epub");
        java.util.zip.ZipOutputStream out =
                new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(f));
        // mimetype 必须第一个且不压缩（规范要求；这里为了真实感照做）
        java.util.zip.ZipEntry mt = new java.util.zip.ZipEntry("mimetype");
        out.putNextEntry(mt);
        out.write("application/epub+zip".getBytes("UTF-8"));
        out.closeEntry();

        put(out, "META-INF/container.xml",
                "<?xml version=\"1.0\"?><container><rootfiles>"
                        + "<rootfile full-path=\"OEBPS/content.opf\" "
                        + "media-type=\"application/oebps-package+xml\"/></rootfiles></container>");

        put(out, "OEBPS/content.opf",
                "<?xml version=\"1.0\"?><package><metadata>"
                        + "<dc:title>测试之书</dc:title></metadata><manifest>"
                        + "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>"
                        + "<item id=\"c1\" href=\"Text/ch1.xhtml\" media-type=\"application/xhtml+xml\"/>"
                        + "<item id=\"c2\" href=\"Text/ch2.xhtml\" media-type=\"application/xhtml+xml\"/>"
                        + "</manifest><spine toc=\"nav\">"
                        + "<itemref idref=\"c1\"/><itemref idref=\"c2\"/>"
                        + "</spine></package>");

        put(out, "OEBPS/nav.xhtml",
                "<html><body><nav><ol>"
                        + "<li><a href=\"Text/ch1.xhtml\">第一章 开端</a></li>"
                        + "<li><a href=\"Text/ch2.xhtml\">第二章 结局</a></li>"
                        + "</ol></nav></body></html>");

        put(out, "OEBPS/Text/ch1.xhtml",
                "<html><head><title>x</title></head><body>"
                        + "<h1>开端</h1><p>甲甲</p><p>乙乙</p></body></html>");
        put(out, "OEBPS/Text/ch2.xhtml",
                "<html><body><h1>结局</h1><p>丙丙</p></body></html>");
        out.close();
        return f;
    }

    static void put(java.util.zip.ZipOutputStream out, String name, String body)
            throws Exception {
        out.putNextEntry(new java.util.zip.ZipEntry(name));
        out.write(body.getBytes("UTF-8"));
        out.closeEntry();
    }
}
