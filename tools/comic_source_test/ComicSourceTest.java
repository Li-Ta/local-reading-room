package com.rita.pdftool;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * {@link ComicSource} 三件套（zip / 7z / 目录）的 PC 侧验证（1.24.18）。
 *
 * <h3>为什么能脱离 Android 跑</h3>
 * {@code ComicSource} 的注释里就写着「不碰 Android 位图 API，只负责枚举与解压」，
 * 目的是让容器实现能在 PC 上单独测 —— 但这句话从 1.15.0 写下来到现在
 * （2026-11-21）**一条测试都没有**，等于只是承诺。
 *
 * <p>本测试只编译 {@code ComicSource} + {@code ZipComicSource} +
 * {@code SevenZComicSource} + {@code FolderComicSource} + {@code ImageFolder}
 * 与其依赖链（Util / Prefs / Debug 等），**不挂 Android 位图解码**，
 * 也就没有真机依赖。RAR 那份不在范围内 —— 它要加载原生 {@code libunrar_jni.so}，
 * 在 PC 上必然 {@code AVAILABLE=false}，只能验「缺失时给出的错误文案」。
 *
 * <h3>测什么</h3>
 * 每条对应一个真实踩过的坑或一条会被无声破坏的口径：
 * <ol>
 *   <li>扩展名与图片名判定：jpg/jpeg/png/webp/gif/bmp 全认，txt/dir 不认</li>
 *   <li>垃圾条目过滤：{@code __MACOSX/}、{@code .DS_Store}、{@code Thumbs.db}、
 *       {@code desktop.ini}、点开头文件</li>
 *   <li>自然序：{@code 第2话} 排在 {@code 第10话} 前（字典序会反，是漫画阅读的经典错页）</li>
 *   <li>嵌套目录：包内 {@code book/001.jpg} 这种也要能读，条目名保留完整路径</li>
 *   <li>GBK 包名回落：不带 UTF-8 标志的中文包名 —— 用 {@code kind()} 断言走了 GBK 分支</li>
 *   <li>空包 / 无图片：必须抛 IOException（而不是返回 count=0 让上层自己崩）</li>
 *   <li>魔数优先于扩展名：把 7z 存成 {@code .cbz} 也要开得起来</li>
 *   <li>7z：条目枚举 + 顺序 + 内容可读 + 加密包给出「加密的 7z 暂不支持」</li>
 *   <li>目录容器：只列直接子图、不递归、少于 5 张不算漫画</li>
 *   <li>.nomedia / 系统媒体目录 不当漫画</li>
 *   <li>构造期快照：打开后往目录里加图，count 不变</li>
 *   <li>read 全量字节一致：压缩 → 解压 → 与原文逐字节比对（顺序错位会当场红）</li>
 * </ol>
 *
 * <h3>怎么跑</h3>
 * <pre>
 *   bash tools/comic_source_test/run.sh
 * </pre>
 */
public class ComicSourceTest {

    private static int pass = 0, fail = 0;
    private static final List<File> TEMPS = new ArrayList<>();

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + (detail == null || detail.isEmpty() ? "" : "   " + detail));
        if (ok) pass++; else fail++;
    }

    // ================= 素材构造 =================

    private static File tempDir() throws IOException {
        File d = Files.createTempDirectory("comic_src_test").toFile();
        TEMPS.add(d);
        return d;
    }

    /** 一张能骗过「是不是图片」但内容可辨识的假图（不真解码，只要能读）。 */
    private static byte[] fakeImage(int seed, int size) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        // 前面放 PNG 魔数，避免哪天有人真的去嗅探文件头
        b[0] = (byte) 0x89; b[1] = 'P'; b[2] = 'N'; b[3] = 'G';
        return b;
    }

    private static File writeFile(File dir, String name, byte[] data) throws IOException {
        File f = new File(dir, name);
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(data);
        }
        return f;
    }

    /** 把条目列表（名 → 内容）打进 zip。 */
    private static File makeZip(File dir, String name, Object[][] entries, Charset cs)
            throws IOException {
        File f = new File(dir, name);
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f), cs)) {
            for (Object[] e : entries) {
                String entryName = (String) e[0];
                byte[] data = (byte[]) e[1];
                ZipEntry ze = new ZipEntry(entryName);
                ze.setTime(1600000000000L);   // 固定时间，避免 zip 里带当前时间
                z.putNextEntry(ze);
                z.write(data);
                z.closeEntry();
            }
        }
        return f;
    }

    private static File make7z(File dir, String name, Object[][] entries, char[] password)
            throws IOException {
        File f = new File(dir, name);
        try (SevenZOutputFile out = password == null
                ? new SevenZOutputFile(f) : new SevenZOutputFile(f, password)) {
            out.setContentCompression(SevenZMethod.LZMA2);
            for (Object[] e : entries) {
                SevenZArchiveEntry ae = out.createArchiveEntry(new File((String) e[0]), (String) e[0]);
                out.putArchiveEntry(ae);
                out.write((byte[]) e[1]);
                out.closeArchiveEntry();
            }
            out.finish();
        }
        return f;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    /**
     * 手搓一个「条目名用指定编码、且不带 UTF-8 标志位」的 zip（1.24.18）。
     *
     * <p>为什么不直接用 {@code ZipOutputStream(charset)}：那条路在某些 JDK 上
     * 会顺手置 UTF-8 标志位（0x800），那就不是「Windows 自带压缩 / 老 WinRAR」
     * 打出来的真实形态了，测不出坑。这里连本地文件头与中央目录都自己拼，
     * 保证 flag_bits 恒为 0。
     *
     * <p>代价是只能写 STORE（不压缩）—— 对「名字编码」这个被测点没有影响，
     * {@code ZipFile} 读 STORE 与 DEFLATE 走同一条名字解码路径。
     */
    private static File makeRawZip(File dir, String name, Object[][] entries, String charset)
            throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream central = new java.io.ByteArrayOutputStream();
        for (Object[] e : entries) {
            String entryName = (String) e[0];
            byte[] data = (byte[]) e[1];
            byte[] nb = entryName.getBytes(charset);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(data);
            int offset = out.size();
            // 本地文件头：flags=0、method=0（STORE）
            writeLE(out, 0x04034b50L, 4);
            writeLE(out, 20, 2);          // version
            writeLE(out, 0, 2);           // flags = 0 ← 关键
            writeLE(out, 0, 2);           // method = STORE
            writeLE(out, 0, 2);           // time
            writeLE(out, 0x21, 2);        // date（1980-01-01）
            writeLE(out, crc.getValue(), 4);
            writeLE(out, data.length, 4); // compressed size
            writeLE(out, data.length, 4); // uncompressed size
            writeLE(out, nb.length, 2);
            writeLE(out, 0, 2);           // extra len
            out.write(nb);
            out.write(data);

            writeLE(central, 0x02014b50L, 4);
            writeLE(central, 20, 2);      // version made by
            writeLE(central, 20, 2);      // version needed
            writeLE(central, 0, 2);       // flags = 0
            writeLE(central, 0, 2);       // method
            writeLE(central, 0, 2);       // time
            writeLE(central, 0x21, 2);    // date
            writeLE(central, crc.getValue(), 4);
            writeLE(central, data.length, 4);
            writeLE(central, data.length, 4);
            writeLE(central, nb.length, 2);
            writeLE(central, 0, 2);       // extra
            writeLE(central, 0, 2);       // comment
            writeLE(central, 0, 2);       // disk
            writeLE(central, 0, 2);       // internal attrs
            writeLE(central, 0, 4);       // external attrs
            writeLE(central, offset, 4);
            central.write(nb);
        }
        int cdOff = out.size();
        out.write(central.toByteArray());
        writeLE(out, 0x06054b50L, 4);
        writeLE(out, 0, 2);
        writeLE(out, 0, 2);
        writeLE(out, entries.length, 2);
        writeLE(out, entries.length, 2);
        writeLE(out, central.size(), 4);
        writeLE(out, cdOff, 4);
        writeLE(out, 0, 2);
        return writeFile(dir, name, out.toByteArray());
    }

    private static void writeLE(java.io.ByteArrayOutputStream o, long v, int bytes) {
        for (int i = 0; i < bytes; i++) o.write((int) ((v >> (8 * i)) & 0xFF));
    }

    /** 名字列表，方便断言。 */
    private static String names(ComicSource s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.count(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(s.name(i));
        }
        return sb.toString();
    }

    private static void closeQuietly(ComicSource s) {
        if (s != null) { try { s.close(); } catch (Throwable ignored) { } }
    }

    // ================= 用例 =================

    public static void main(String[] args) throws Exception {
        testExtAndNames();
        testZipBasic();
        testZipJunkAndNesting();
        testZipNaturalOrder();
        testZipGbk();
        testZipEmpty();
        testMagicBeatsExtension();
        testSevenZ();
        testSevenZEncrypted();
        testFolderSource();
        testFolderSnapshot();
        testRarMissingNative();

        System.out.println();
        System.out.println("=== 汇总: PASS=" + pass + "  FAIL=" + fail + " ===");
        cleanup();
        if (fail > 0) System.exit(1);
    }

    /** 1. 扩展名与图片名判定。 */
    private static void testExtAndNames() {
        System.out.println("--- 1. 扩展名与图片名判定 ---");
        for (String n : new String[]{"a.jpg", "a.JPEG", "a.png", "a.webp", "a.gif", "a.bmp"}) {
            check("图片名 " + n, ComicSource.isImageName(n), "");
        }
        for (String n : new String[]{"a.txt", "a.pdf", "a.jpg.txt", "jpg", null, ""}) {
            check("非图片名 " + n, !ComicSource.isImageName(n), "");
        }
        for (String n : new String[]{"a.cbz", "a.zip", "a.7z", "a.cb7", "a.rar", "a.cbr", "A.CBZ"}) {
            check("容器名 " + n, ComicSource.isComicName(n), "");
        }
        for (String n : new String[]{"a.pdf", "a.txt", "a.zipx", null}) {
            check("非容器名 " + n, !ComicSource.isComicName(n), "");
        }
        check("isComicName 与 Util 口径同源",
                ComicSource.isComicName("x.cbz") == Util.isComicContainerName("x.cbz")
                        && ComicSource.isComicName("x.pdf") == Util.isComicContainerName("x.pdf"),
                "");
    }

    /** 2 + 12. ZIP 基本读回：顺序、条目名、长度、内容逐字节。 */
    private static void testZipBasic() throws Exception {
        System.out.println("--- 2. ZIP 基本读回（含内容逐字节） ---");
        File dir = tempDir();
        byte[] a = fakeImage(1, 3000), b = fakeImage(2, 5000), c = fakeImage(3, 7000);
        File z = makeZip(dir, "basic.cbz", new Object[][]{
                {"001.jpg", a}, {"002.png", b}, {"003.webp", c}}, Charset.forName("UTF-8"));
        ComicSource s = ComicSource.open(z, dir);
        try {
            check("count=3", s.count() == 3, "count=" + s.count());
            check("kind=zip", "zip".equals(s.kind()), s.kind());
            check("顺序按自然序", "001.jpg | 002.png | 003.webp".equals(names(s)), names(s));
            check("length 是解压后大小",
                    s.length(0) == a.length && s.length(1) == b.length && s.length(2) == c.length,
                    s.length(0) + "/" + s.length(1) + "/" + s.length(2));
            check("第 1 条内容逐字节一致", Arrays.equals(a, readAll(s.open(0))), "");
            check("第 2 条内容逐字节一致", Arrays.equals(b, readAll(s.open(1))), "");
            check("第 3 条内容逐字节一致", Arrays.equals(c, readAll(s.open(2))), "");
        } finally {
            closeQuietly(s);
        }
        // close 之后再读必须给可读文案，而不是 NPE —— 渲染线程关引擎与本测试竞争时，
        // 用户看到的是「条目读取失败」这类话，不是崩溃栈。
        String afterClose = null;
        try {
            s.open(0).close();
        } catch (IOException e) {
            afterClose = e.getMessage();
        } catch (Throwable t) {
            afterClose = t.getClass().getSimpleName();
        }
        check("close 后再 open 给可读文案", "压缩包已关闭".equals(afterClose), afterClose);
    }

    /** 3 + 4. 垃圾条目与嵌套目录。 */
    private static void testZipJunkAndNesting() throws Exception {
        System.out.println("--- 3/4. 垃圾条目过滤 + 嵌套目录 ---");
        File dir = tempDir();
        byte[] img = fakeImage(9, 1200);
        File z = makeZip(dir, "junk.zip", new Object[][]{
                {"__MACOSX/._001.jpg", img},
                {"book/.DS_Store", new byte[32]},
                {"book/Thumbs.db", new byte[32]},
                {"book/desktop.ini", new byte[32]},
                {"book/.hidden.jpg", img},
                {"book/001.jpg", img},
                {"book/002.jpg", img},
                {"readme.txt", new byte[10]},
        }, Charset.forName("UTF-8"));
        ComicSource s = ComicSource.open(z, dir);
        try {
            check("只剩 2 张真图", s.count() == 2, "count=" + s.count());
            check("保留嵌套路径", "book/001.jpg | book/002.jpg".equals(names(s)), names(s));
        } finally {
            closeQuietly(s);
        }

        check("isJunk __MACOSX/ 前缀", ComicSource.isJunk("__MACOSX/x.jpg"), "");
        check("isJunk 中段 __MACOSX/", ComicSource.isJunk("a/__MACOSX/x.jpg"), "");
        check("isJunk .DS_Store", ComicSource.isJunk("a/.DS_Store"), "");
        check("isJunk Thumbs.db", ComicSource.isJunk("a/Thumbs.db"), "");
        check("isJunk desktop.ini", ComicSource.isJunk("a/desktop.ini"), "");
        check("isJunk 点开头", ComicSource.isJunk("a/.hidden.jpg"), "");
        check("isJunk 正常图不过滤", !ComicSource.isJunk("a/001.jpg"), "");
        check("isJunk null", ComicSource.isJunk(null), "");
        check("isJunk 反斜杠分隔的点文件", ComicSource.isJunk("a\\.hidden.jpg"), "");
    }

    /** 5. 自然序：漫画错页最常见的坑。 */
    private static void testZipNaturalOrder() throws Exception {
        System.out.println("--- 5. 自然序（第2话 必须排在 第10话 前） ---");
        File dir = tempDir();
        byte[] img = fakeImage(7, 500);
        File z = makeZip(dir, "order.cbz", new Object[][]{
                {"第10话.jpg", img}, {"第2话.jpg", img}, {"第1话.jpg", img},
                {"第21话.jpg", img}, {"第3话.jpg", img}}, Charset.forName("UTF-8"));
        ComicSource s = ComicSource.open(z, dir);
        try {
            String expect = "第1话.jpg | 第2话.jpg | 第3话.jpg | 第10话.jpg | 第21话.jpg";
            check("话数按数值排", expect.equals(names(s)), names(s));
        } finally {
            closeQuietly(s);
        }

        // 前导零：001 / 01 / 1 三个同时存在时，0 少的优先（Util 的口径）
        check("naturalCompare 前导零", Util.naturalCompare("1.jpg", "01.jpg") < 0,
                "" + Util.naturalCompare("1.jpg", "01.jpg"));
        check("naturalCompare 位数优先",
                Util.naturalCompare("9.jpg", "10.jpg") < 0, "");
        check("naturalCompare 大小写不敏感",
                Util.naturalCompare("A.jpg", "a.jpg") == 0, "");

        // ---- 5b. 中文数字页名：**现状如实钉住**，不是「通过」 ----
        //
        // 实测（2026-11-21，真包探针）：`第一页/第二页/第三页…` 这种命名的包，
        // 打开后读到的顺序是 一 → 三 → 二。因为 `naturalCompare` 只认 ASCII 0-9，
        // 中文数字一律当普通文字按 Unicode 码位比：
        //   一 U+4E00 < 三 U+4E09 < 二 U+4E8C
        // 所以「一 < 二」看起来是对的、真正的错位出现在「二 vs 三」。
        //
        // 这不在 1.24.18 的修复范围内（要动 naturalCompare 就得往那条
        // 已写死「只认 ASCII 数字」的传递性契约里塞中文数字表，全工程排序
        // 都会受影响，风险远大于收益）。留一条断言把现状钉住：
        // 哪天有人真去修了，这条会红，提醒他同步改文档与这条注释。
        check("5b: 二 vs 三 仍是码位序（已知局限，1.24.18 未修）",
                Util.naturalCompare("第二页.jpg", "第三页.jpg") > 0,
                "cmp(二,三)=" + Util.naturalCompare("第二页.jpg", "第三页.jpg"));
        check("5b: 一 vs 二 恰好正确（别被前一条骗到）",
                Util.naturalCompare("第一页.jpg", "第二页.jpg") < 0, "");
        System.out.println("        ↳ 建议命名成 001.jpg / p1.jpg 这类 ASCII 数字，"
                + "或由打包工具补零");
    }

    /** 6. GBK 包名：不带 UTF-8 标志的中文条目名要能回落。 */
    private static void testZipGbk() throws Exception {
        System.out.println("--- 6. GBK 条目名回落 ---");
        File dir = tempDir();
        byte[] img = fakeImage(11, 800);
        // ⚠️ 用 GBK 写条目名、且 ZipOutputStream 用 GBK 字符集 →
        // 中央目录里不会带 UTF-8 标志位，等价于 Windows 自带压缩/老 WinRAR 的行为。
        File z = makeZip(dir, "gbk.cbz", new Object[][]{
                {"漫画/第1页.jpg", img}, {"漫画/第2页.jpg", img}}, Charset.forName("GBK"));
        ComicSource s = ComicSource.open(z, dir);
        try {
            check("GBK 包读到了 2 张", s.count() == 2, "count=" + s.count());
            check("kind 标记走了 GBK 分支", "zip(gbk)".equals(s.kind()), s.kind());
            check("中文条目名没变成替换字符",
                    s.name(0).indexOf('\uFFFD') < 0, s.name(0));
            check("中文条目名内容正确", "漫画/第1页.jpg".equals(s.name(0)), s.name(0));
            check("内容可读", Arrays.equals(img, readAll(s.open(0))), "");
        } finally {
            closeQuietly(s);
        }

        // ---- 6b. 真实老包：手搓出来、flags 恒为 0 的 GBK 包 ----
        //
        // ⚠️ 上面那条用的是 ZipOutputStream(GBK)，在 JDK 17 上**很可能**
        // 会顺手置 UTF-8 标志位 —— 那就绕过了真正要测的那条路。真正的老包
        // （Windows 自带压缩 / 老 WinRAR）是「GBK 字节 + 不置标志位」，
        // JDK 17+ 会直接拒收整个中央目录（invalid CEN header (bad entry name)），
        // Android 的 libcore 则解出替换字符 U+FFFD。
        // 1.24.18 修的就是「前者那条路原来根本走不到」。
        File raw = makeRawZip(dir, "raw_gbk.cbz", new Object[][]{
                {"漫画/第1页.jpg", img}, {"漫画/第2页.jpg", img}}, "GBK");
        ComicSource s2 = null;
        String err2 = null;
        try {
            s2 = ComicSource.open(raw, dir);
        } catch (IOException e) {
            err2 = e.getMessage();
        }
        check("无 UTF-8 标志的 GBK 包能打开", s2 != null, err2);
        if (s2 != null) {
            try {
                check("6b: count=2", s2.count() == 2, "count=" + s2.count());
                check("6b: 条目名正确", "漫画/第1页.jpg".equals(s2.name(0)), s2.name(0));
                check("6b: 内容可读", Arrays.equals(img, readAll(s2.open(0))), "");
            } finally {
                closeQuietly(s2);
            }
        }

        // ---- 6c. 名字编码不是 GBK（Big5 例）：要给可读文案 ----
        File big5 = makeRawZip(dir, "raw_big5.cbz", new Object[][]{
                {"第一頁.jpg", img}, {"第二頁.jpg", img}}, "Big5");
        ComicSource s3 = null;
        String err3 = null;
        try {
            s3 = ComicSource.open(big5, dir);
        } catch (IOException e) {
            err3 = e.getMessage();
        }
        // 现状如实记录：GBK 能「解」出字节（只是乱码），所以不会抛异常，
        // 会以 zip(gbk) 打开、名字是乱码。这不是本次要解决的（需要编码探测），
        // 但必须留一条断言把现状钉住，免得哪天改了行为没人知道。
        check("6c: 非 GBK 编码现状（GBK 能解开字节，名字乱码但不报错）",
                s3 != null && "zip(gbk)".equals(s3.kind()), err3);
        if (s3 != null) closeQuietly(s3);

        // ---- 6d. Android 平台的炸法：同名条目 ----
        //
        // 真机实测（2211133C / API 37）：同一个 GBK 包用外部打开，Android 的
        // libcore 把 GBK 字节按 UTF-8 宽容解成 U+FFFD，五个不同名字塌成同一个，
        // 于是抛 `Duplicate entry name: ����.jpg`（不是 JDK 那句 bad entry name）。
        // 真机上这条路径原来同样走不到回落 → 用户看到「打不开这个文件」。
        //
        // ⚠️ PC 上**复现不出**这条触发路径：实测真重名 zip 在 JDK 的 ZipFile 上
        // 正常打开、两条同名条目都在，压根不抛异常（本组最后一条断言即此事）。
        // 所以这里只能直接对着**判据函数**断言（1.24.18 起包内可见）。
        check("6d: 认得出 Android 的重名消息",
                ZipComicSource.looksLikeGbkEntryNames(
                        new java.util.zip.ZipException("Duplicate entry name: ����.jpg")),
                "Duplicate entry name");
        check("6d: 认得出 JDK 的坏条目名消息",
                ZipComicSource.looksLikeGbkEntryNames(
                        new java.util.zip.ZipException("invalid CEN header (bad entry name)")),
                "bad entry name");
        // 反例：无关的坏包不能被误判成 GBK 包，否则会白重试一次、
        // 还把真正的错误原因藏进「编码无法识别」这句文案里。
        check("6d: 截断包不被误判成 GBK 包",
                !ZipComicSource.looksLikeGbkEntryNames(
                        new java.util.zip.ZipException("invalid END header (bad central directory offset)")),
                "end header");
        check("6d: 加密包不被误判成 GBK 包",
                !ZipComicSource.looksLikeGbkEntryNames(
                        new java.util.zip.ZipException("invalid CEN header (encrypted entry)")),
                "encrypted entry");
        // 大连锁：判据为真时 describe 要给出「编码无法识别」，而不是甩英文原文；
        // 判据为假时原样返回 —— 防止哪天有人把判断顺序调换。
        check("6d: GBK 也解不开时文案是「编码无法识别」",
                "压缩包里的文件名编码无法识别（可能是繁体或日文编码）".equals(
                        ZipComicSource.describe(
                                new java.util.zip.ZipException("Duplicate entry name: x")).getMessage()),
                "");

        // 真重名包在 PC 上的**现状**也要钉住，免得哪天 JDK 收紧了没人知道：
        // 现在它是能打开的（两条 a.jpg），于是页面里会出现两张一样的图。
        File dup = makeRawZip(dir, "dup.cbz", new Object[][]{
                {"a.jpg", img}, {"a.jpg", img}}, "UTF-8");
        ComicSource s4 = null;
        String err4 = null;
        try {
            s4 = ComicSource.open(dup, dir);
        } catch (IOException e) {
            err4 = e.getMessage();
        }
        check("6d: 真重名包现状（PC 打开成功，两条同名）",
                s4 != null && s4.count() == 2, err4);
        if (s4 != null) closeQuietly(s4);
    }

    /** 7. 空包 / 无图片：必须抛 IOException。 */
    private static void testZipEmpty() throws Exception {
        System.out.println("--- 7. 空包与无图片 ---");
        File dir = tempDir();

        File empty = makeZip(dir, "empty.zip", new Object[][]{}, Charset.forName("UTF-8"));
        String err = null;
        try {
            closeQuietly(ComicSource.open(empty, dir));
        } catch (IOException e) {
            err = e.getMessage();
        }
        check("空 zip 抛异常", err != null, err);
        check("空 zip 文案是「没有可读图片」", "压缩包里没有可读图片".equals(err), err);

        File noImg = makeZip(dir, "noimg.zip", new Object[][]{
                {"a.txt", new byte[4]}, {"b.pdf", new byte[4]}}, Charset.forName("UTF-8"));
        String err2 = null;
        try {
            closeQuietly(ComicSource.open(noImg, dir));
        } catch (IOException e) {
            err2 = e.getMessage();
        }
        check("只有非图片也抛「没有可读图片」", "压缩包里没有可读图片".equals(err2), err2);

        // 截断的 zip：只写一半字节
        byte[] full = Files.readAllBytes(makeZip(dir, "full.zip", new Object[][]{
                {"001.jpg", fakeImage(1, 4000)}}, Charset.forName("UTF-8")).toPath());
        File cut = writeFile(dir, "cut.zip", Arrays.copyOf(full, full.length / 2));
        String err3 = null;
        try {
            closeQuietly(ComicSource.open(cut, dir));
        } catch (IOException e) {
            err3 = e.getMessage();
        }
        check("截断 zip 抛异常", err3 != null, err3);
        check("截断 zip 文案提示不完整或没下载完",
                err3 != null && (err3.contains("不完整") || err3.contains("目录区")),
                err3);

        String err4 = null;
        try {
            closeQuietly(ComicSource.open(new File(dir, "nope.cbz"), dir));
        } catch (IOException e) {
            err4 = e.getMessage();
        }
        check("文件不存在抛「文件不存在」", "文件不存在".equals(err4), err4);
    }

    /** 8. 魔数优先于扩展名。 */
    private static void testMagicBeatsExtension() throws Exception {
        System.out.println("--- 8. 魔数优先于扩展名 ---");
        File dir = tempDir();
        byte[] img = fakeImage(13, 900);

        // 造一个 7z，然后改名成 .cbz
        File seven = make7z(dir, "really.7z", new Object[][]{{"p1.jpg", img}}, null);
        File fakeZip = new File(dir, "disguised.cbz");
        Files.copy(seven.toPath(), fakeZip.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        ComicSource s = ComicSource.open(fakeZip, dir);
        try {
            check("7z 改名 .cbz 仍按 7z 打开", "7z".equals(s.kind()), s.kind());
            check("内容仍是那张图", Arrays.equals(img, readAll(s.open(0))), "");
        } finally {
            closeQuietly(s);
        }

        // 造一个 zip，改名成 .7z
        File zip = makeZip(dir, "really.zip", new Object[][]{{"p1.jpg", img}}, Charset.forName("UTF-8"));
        File fake7z = new File(dir, "disguised.cb7");
        Files.copy(zip.toPath(), fake7z.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        ComicSource s2 = ComicSource.open(fake7z, dir);
        try {
            check("zip 改名 .cb7 仍按 zip 打开", s2.kind().startsWith("zip"), s2.kind());
        } finally {
            closeQuietly(s2);
        }

        check("looksLikeComic 认 zip", ComicSource.looksLikeComic(zip), "");
        check("looksLikeComic 认 7z", ComicSource.looksLikeComic(seven), "");
        check("looksLikeComic 不认文本", !ComicSource.looksLikeComic(
                writeFile(dir, "x.txt", "hello".getBytes("UTF-8"))), "");
    }

    /** 9. 7z：枚举、顺序、内容、错误文案。 */
    private static void testSevenZ() throws Exception {
        System.out.println("--- 9. 7z 容器 ---");
        File dir = tempDir();
        byte[] a = fakeImage(21, 4000), b = fakeImage(22, 6000);
        File seven = make7z(dir, "book.7z", new Object[][]{
                {"10.jpg", a}, {"2.jpg", b}, {"Thumbs.db", new byte[8]}}, null);
        ComicSource s = ComicSource.open(seven, dir);
        try {
            check("count=2（Thumbs.db 被过滤）", s.count() == 2, "count=" + s.count());
            check("kind=7z", "7z".equals(s.kind()), s.kind());
            check("自然序", "2.jpg | 10.jpg".equals(names(s)), names(s));
            check("内容逐字节一致", Arrays.equals(a, readAll(s.open(1))), "");
        } finally {
            closeQuietly(s);
        }
    }

    /** 10. 加密 7z：打开阶段就要定性，不能等翻页时炸。 */
    private static void testSevenZEncrypted() throws Exception {
        System.out.println("--- 10. 加密 7z ---");
        File dir = tempDir();
        File enc;
        try {
            enc = make7z(dir, "enc.7z", new Object[][]{
                    {"001.jpg", fakeImage(31, 3000)}}, "pw123".toCharArray());
        } catch (Throwable t) {
            // 某些 commons-compress 版本写加密 7z 会直接拒；那就跳过这一条，
            // 但要说出来，别静默变成「PASS」。
            check("跳过：本机 commons-compress 不支持写加密 7z（" + t + "）", true, "");
            return;
        }
        String err = null;
        ComicSource s = null;
        try {
            s = ComicSource.open(enc, dir);
        } catch (IOException e) {
            err = e.getMessage();
        } finally {
            closeQuietly(s);
        }
        check("加密 7z 抛异常", err != null, err);
        check("文案是「加密的 7z 暂不支持」", "加密的 7z 暂不支持".equals(err), err);
    }

    /** 11 + 13 + 14. 目录容器。 */
    private static void testFolderSource() throws Exception {
        System.out.println("--- 11. 目录容器 ---");
        File dir = tempDir();
        File book = new File(dir, "book");
        book.mkdirs();
        for (int i = 1; i <= 7; i++) {
            writeFile(book, "p" + i + ".jpg", fakeImage(40 + i, 300));
        }
        writeFile(book, ".hidden.jpg", fakeImage(1, 100));
        writeFile(book, "Thumbs.db", new byte[8]);
        File sub = new File(book, "sub");
        sub.mkdirs();
        writeFile(sub, "q1.jpg", fakeImage(60, 200));

        ComicSource s = ComicSource.open(book, dir);
        try {
            check("kind=folder", "folder".equals(s.kind()), s.kind());
            check("只列直接子图（7 张）", s.count() == 7, "count=" + s.count());
            check("不递归进 sub", !names(s).contains("sub"), names(s));
            check("自然序", "p1.jpg".equals(s.name(0)) && "p7.jpg".equals(s.name(6)), names(s));
            check("length 是磁盘大小", s.length(0) == 300, "" + s.length(0));
        } finally {
            closeQuietly(s);
        }

        // 少于 5 张：不是漫画
        File few = new File(dir, "few");
        few.mkdirs();
        for (int i = 0; i < 4; i++) writeFile(few, "p" + i + ".jpg", fakeImage(i, 100));
        check("4 张不算漫画目录", !ImageFolder.isComicFolder(few), "");
        String err = null;
        try {
            closeQuietly(ComicSource.open(few, dir));
        } catch (IOException e) {
            err = e.getMessage();
        }
        // ⚠️ FolderComicSource 构造只看 ImageFolder.list() 是否为空，
        // 「够不够 5 张」的判断在 ImageFolder.isComicFolder —— 两者分工不同，别混。
        // 这里记录现状：4 张目录能被 open，但书架不会把它当漫画列出来。
        check("4 张目录 open 行为记录（现状：可打开）", err == null, err);

        // .nomedia：明确不是书
        File noMedia = new File(dir, "nm");
        noMedia.mkdirs();
        for (int i = 0; i < 6; i++) writeFile(noMedia, "p" + i + ".jpg", fakeImage(i, 100));
        writeFile(noMedia, ".nomedia", new byte[0]);
        check(".nomedia 目录不算漫画", !ImageFolder.isComicFolder(noMedia), "");

        // 系统媒体目录名
        File dcim = new File(dir, "DCIM");
        dcim.mkdirs();
        for (int i = 0; i < 6; i++) writeFile(dcim, "p" + i + ".jpg", fakeImage(i, 100));
        check("DCIM 不算漫画", !ImageFolder.isComicFolder(dcim), "");

        // 点开头目录
        File dotted = new File(dir, ".cache");
        dotted.mkdirs();
        for (int i = 0; i < 6; i++) writeFile(dotted, "p" + i + ".jpg", fakeImage(i, 100));
        check("点开头目录不算漫画", !ImageFolder.isComicFolder(dotted), "");
    }

    /** 12b. 构造期快照：打开后加图，页数不变。 */
    private static void testFolderSnapshot() throws Exception {
        System.out.println("--- 12. 目录容器构造期快照 ---");
        File dir = tempDir();
        File book = new File(dir, "snap");
        book.mkdirs();
        for (int i = 0; i < 6; i++) writeFile(book, "p" + i + ".jpg", fakeImage(i, 200));
        ComicSource s = ComicSource.open(book, dir);
        try {
            int before = s.count();
            for (int i = 6; i < 10; i++) writeFile(book, "p" + i + ".jpg", fakeImage(i, 200));
            check("打开后加图，count 不变", s.count() == before,
                    before + " -> " + s.count());
        } finally {
            closeQuietly(s);
        }
        ComicSource s2 = ComicSource.open(book, dir);
        try {
            check("重新打开才看到新图（10 张）", s2.count() == 10, "count=" + s2.count());
        } finally {
            closeQuietly(s2);
        }
    }

    /** 15. RAR 在 PC 上没有原生库：要给出可读文案，而不是 UnsatisfiedLinkError。 */
    private static void testRarMissingNative() throws Exception {
        System.out.println("--- 15. RAR 原生库缺失时的文案 ---");
        check("PC 上没有 libunrar_jni", !UnrarBridge.available(), "");
        File dir = tempDir();
        // 伪造一个 RAR 头（Rar!\x1a\x07\x00），足够让魔数判定进 RarComicSource
        byte[] rarHead = new byte[64];
        rarHead[0] = 'R'; rarHead[1] = 'a'; rarHead[2] = 'r'; rarHead[3] = '!';
        rarHead[4] = 0x1A; rarHead[5] = 0x07; rarHead[6] = 0x00;
        File rar = writeFile(dir, "fake.cbr", rarHead);
        String err = null;
        try {
            closeQuietly(ComicSource.open(rar, dir));
        } catch (IOException e) {
            err = e.getMessage();
        } catch (Throwable t) {
            err = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        check("RAR 头被识别", ComicSource.looksLikeComic(rar), "");
        check("缺原生库给可读文案（不是 UnsatisfiedLinkError）",
                err != null && err.contains("支持库未加载"), err);
    }

    private static void cleanup() {
        for (File f : TEMPS) deleteTree(f);
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        // 忽略失败：临时目录，系统会在重启时清
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}