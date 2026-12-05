package com.rita.pdftool;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * EPUB 封面提取（1.24.19）。
 *
 * <p>书架上的小说封面完全依赖 {@link EpubNovelSource#readCover}，
 * 而这条路只碰 zip 结构、不碰 Android，所以能在 PC 上直接验。
 *
 * <p>四条判据对应现实里的四种包：
 * <ol>
 *   <li>EPUB2 的 {@code <meta name="cover" content="id"/>}（最正统）；</li>
 *   <li>EPUB3 的 {@code properties="cover-image"}；</li>
 *   <li>两条都没写、只有文件名带 cover 的（现实里最多）；</li>
 *   <li>只有 SVG 封面 / 压根没封面 —— 必须返回 null，让书架退回文字标记。</li>
 * </ol>
 */
public final class EpubCoverTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }

    /** 假封面字节：只要能被 readCover 原样取出即可，这里不解码成位图 */
    private static final byte[] FAKE_JPG = {
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4, 5, 6, 7, 8
    };

    public static void main(String[] args) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "epub-cover-test-" + System.nanoTime());
        dir.mkdirs();
        try {
            // 1) EPUB2：meta name="cover"
            File e2 = buildEpub(new File(dir, "v2.epub"),
                    "<meta name=\"cover\" content=\"cover-img\"/>",
                    "<item id=\"cover-img\" href=\"images/cover.jpg\" media-type=\"image/jpeg\"/>",
                    null, true);
            checkBytes("EPUB2 meta[name=cover] 能取到封面", EpubNovelSource.readCover(e2));

            // 2) EPUB3：properties="cover-image"（没有 meta）
            File e3 = buildEpub(new File(dir, "v3.epub"), "",
                    "<item id=\"c1\" href=\"pic/front.jpg\" media-type=\"image/jpeg\" properties=\"cover-image\"/>",
                    null, true);
            checkBytes("EPUB3 properties=cover-image 能取到封面", EpubNovelSource.readCover(e3));

            // 3) 两条声明都没有，只有文件名带 cover
            File e4 = buildEpub(new File(dir, "guess.epub"), "",
                    "<item id=\"x\" href=\"img/the-cover-page.png\" media-type=\"image/png\"/>",
                    null, true);
            checkBytes("只靠文件名 cover 也能取到封面", EpubNovelSource.readCover(e4));

            // 4a) 没有封面：返回 null
            File none = buildEpub(new File(dir, "none.epub"), "",
                    "<item id=\"t\" href=\"ch1.xhtml\" media-type=\"application/xhtml+xml\"/>",
                    null, false);
            check("没有封面时返回 null", EpubNovelSource.readCover(none) == null);

            // 4b) 封面是 SVG：返回 null（BitmapFactory 解不了 SVG）
            File svg = buildEpub(new File(dir, "svg.epub"),
                    "<meta name=\"cover\" content=\"cv\"/>",
                    "<item id=\"cv\" href=\"cover.svg\" media-type=\"image/svg+xml\"/>",
                    null, false);
            check("SVG 封面返回 null（不画空白）", EpubNovelSource.readCover(svg) == null);

            // 5) 坏文件不能抛异常，只能返回 null（书架不能因为一本坏书整排空掉）
            File broken = new File(dir, "broken.epub");
            try (FileOutputStream out = new FileOutputStream(broken)) {
                out.write("not a zip at all".getBytes(StandardCharsets.UTF_8));
            }
            check("损坏的包返回 null 而不抛异常", EpubNovelSource.readCover(broken) == null);
            check("不存在的文件返回 null", EpubNovelSource.readCover(new File(dir, "nope.epub")) == null);
        } finally {
            delete(dir);
        }

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    private static void checkBytes(String name, byte[] got) {
        boolean ok = got != null && got.length == FAKE_JPG.length;
        if (ok) {
            for (int i = 0; i < FAKE_JPG.length; i++) {
                if (got[i] != FAKE_JPG[i]) { ok = false; break; }
            }
        }
        check(name + "（字节原样一致）", ok);
    }

    /**
     * 造一个最小可用的 epub。
     *
     * @param metaExtra 塞进 OPF 的额外 meta（EPUB2 的 cover 声明）
     * @param imgItem   封面在 manifest 里的条目；null 表示这本没有封面文件
     * @param withImage 是否真的把图片字节写进 zip
     */
    private static File buildEpub(File out, String metaExtra, String imgItem,
                                  String unused, boolean withImage) throws IOException {
        String opf = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">\n"
                + "  <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                + "    <dc:title>测试书</dc:title>\n"
                + "    " + metaExtra + "\n"
                + "  </metadata>\n"
                + "  <manifest>\n"
                + "    <item id=\"ch1\" href=\"ch1.xhtml\" media-type=\"application/xhtml+xml\"/>\n"
                + "    " + imgItem + "\n"
                + "  </manifest>\n"
                + "  <spine><itemref idref=\"ch1\"/></spine>\n"
                + "</package>\n";
        String container = "<?xml version=\"1.0\"?>\n"
                + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n"
                + "  <rootfiles><rootfile full-path=\"OEBPS/content.opf\""
                + " media-type=\"application/oebps-package+xml\"/></rootfiles>\n"
                + "</container>\n";
        String ch1 = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>第一章</title></head>\n"
                + "<body><h1>第一章</h1><p>正文内容。</p></body></html>\n";

        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(out))) {
            // mimetype 必须第一个且不压缩（真机上的阅读器会挑，这里照规矩写）
            ZipEntry mime = new ZipEntry("mimetype");
            zip.putNextEntry(mime);
            zip.write("application/epub+zip".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            put(zip, "META-INF/container.xml", container);
            put(zip, "OEBPS/content.opf", opf);
            put(zip, "OEBPS/ch1.xhtml", ch1);

            if (withImage && imgItem != null) {
                // 从 manifest 条目里猜出图片路径，保证两边一致
                String href = between(imgItem, "href=\"", "\"");
                if (href != null) {
                    ZipEntry img = new ZipEntry("OEBPS/" + href);
                    zip.putNextEntry(img);
                    zip.write(FAKE_JPG);
                    zip.closeEntry();
                }
            }
            if (!withImage && imgItem == null) {
                // 无封面的包：manifest 里就是没有图片条目
            }
        }
        return out;
    }

    private static void put(ZipOutputStream zip, String name, String text) throws IOException {
        ZipEntry e = new ZipEntry(name);
        zip.putNextEntry(e);
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return null;
        int start = i + a.length();
        int j = s.indexOf(b, start);
        return j < 0 ? null : s.substring(start, j);
    }

    private static void delete(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }
}
