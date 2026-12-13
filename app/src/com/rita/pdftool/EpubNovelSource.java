package com.rita.pdftool;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * EPUB 小说：zip → OPF（元数据 + 文件清单）→ spine（阅读顺序）→ XHTML（正文）。
 *
 * <h3>只做「读得懂」的那部分 EPUB 规范</h3>
 * EPUB 是「一个 zip + 一本 OPF 清单 + 一堆 XHTML」。真正要渲染排版得实现
 * 完整的 HTML/CSS 引擎（Android 没有内置的），那是另一个量级的工程。
 * 这里保留段落与包内位图的位置，由 {@link NovelTextView} 排版，不还原 XHTML/CSS 版式。
 *
 * <p>明确<b>不做</b>的（写在这里免得以后被当成 bug 查）：
 * <ul>
 *   <li>CSS 样式（字号/颜色/居中/首字下沉）——一律按纯文本段落排；</li>
 *   <li>远程图片、CSS 背景与 SVG 矢量图不渲染；正文中的包内位图单独交给阅读器绘制。</li>
 *   <li>加密 EPUB（DRM，{@code META-INF/encryption.xml}）——直接报错；</li>
 *   <li>脚注跳转、内部链接——链接文字保留，跳转不实现。</li>
 * </ul>
 *
 * <h3>容错</h3>
 * 真实 EPUB 的 OPF 经常有这些毛病，全部要兜住，否则「能打开的电子书」会被判成损坏：
 * <ul>
 *   <li>OPF 不在根目录（必须在 {@code META-INF/container.xml} 里找真实路径）；</li>
 *   <li>{@code spine} 缺 {@code toc} 属性 → 从 {@code manifest} 里找
 *       {@code properties="nav"} 或 {@code media-type="application/x-dtbncx+xml"}；</li>
 *   <li>没有 NCX/NAV（目录）→ 用 spine 的文档顺序，标题取每个文档的
 *       {@code <title>} 或 {@code <h1>}；</li>
 *   <li>路径带相对前缀（{@code ../Text/ch1.xhtml}）→ 按 OPF 所在目录归一。</li>
 * </ul>
 */
final class EpubNovelSource extends NovelSource {

    private final ZipFile zip;
    private final String[] titles;
    private final String[] texts;
    private final List<List<Illustration>> chapterImages = new ArrayList<>();
    private final String book;
    private static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;
    private static final java.util.regex.Pattern IMAGE_TAG = java.util.regex.Pattern.compile(
            "(?is)<(?:[\\w.-]+:)?(img|image)(?=[\\s/>])(?:[^>'\"]|'[^']*'|\"[^\"]*\")*+>");
    private static final java.util.regex.Pattern ATTRIBUTE = java.util.regex.Pattern.compile(
            "([\\w:.-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    /** zip 内路径 → 条目名（文件名可能做了百分号编码，要按实际条目名读） */
    private final Map<String, String> lowerIndex = new HashMap<>();

    EpubNovelSource(File f, File tmpDir) throws IOException {
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry ze = e.nextElement();
                lowerIndex.put(ze.getName().toLowerCase(java.util.Locale.US), ze.getName());
            }

            String opfPath = findOpfPath(z);
            if (opfPath == null) throw new IOException("这个 EPUB 缺少 OPF 清单（不是有效电子书）");
            String opf = readText(z, opfPath);
            if (opf == null) throw new IOException("EPUB 清单读不出来");

            String baseDir = dirOf(opfPath);
            XmlNode packageXml = parseXml(opf);
            String metaTitle = firstText(packageXml, "title");
            this.book = (metaTitle != null && !metaTitle.isEmpty())
                    ? metaTitle : stripExt(f.getName());

            List<ManifestItem> manifest = parseManifest(packageXml, baseDir);
            checkEncryption(z, manifest);
            List<String> spine = parseSpine(packageXml);
            List<String> order = resolveOrder(spine, manifest);
            if (order.isEmpty()) throw new IOException("这个 EPUB 没有正文（spine 为空）");

            // NCX / NAV 目录：能解析就用它给章节起名，不能就用文档标题
            Map<String, String> tocNames = parseToc(z, manifest, baseDir);

            Map<String, Boolean> imageTypes = new HashMap<>();
            for (ManifestItem item : manifest) {
                String actual = resolveCase(item.href);
                if (actual != null) imageTypes.put(actual, isImage(item));
            }
            List<String> t = new ArrayList<>();
            List<String> x = new ArrayList<>();
            List<Illustration> pending = new ArrayList<>();
            long sourceChars = 0;
            for (String href : order) {
                ZipEntry chapterEntry = z.getEntry(href);
                if (chapterEntry != null && chapterEntry.getSize() > MAX_TEXT_BYTES)
                    throw new IOException("EPUB 单章超过 32 MB");
                String body = readText(z, href);
                if (body == null) throw new IOException("EPUB 正文条目无法读取：" + href);
                if ((sourceChars += body.length()) > MAX_TEXT_BYTES) throw new IOException("EPUB 正文过大");
                String cleaned = removeNonBody(body);
                String plain = plainText(cleaned);
                String name = tocNames.get(href);
                if (name == null || name.isEmpty()) name = firstHeading(body);
                if (name == null || name.isEmpty()) name = "第 " + (t.size() + 1) + " 节";
                String text = stripLeadingTitle(plain, name);
                List<Illustration> images = parseIllustrations(cleaned, href, plain, text, imageTypes);
                // 旧版跳过纯图页。将它们接到下一文字章开头，保持其余章节的存档章号。
                if (plain.isEmpty()) {
                    pending.addAll(images);
                    continue;
                }
                pending.addAll(images);
                chapterImages.add(pending);
                pending = new ArrayList<>();
                t.add(name);
                x.add(text);
            }
            if (!pending.isEmpty()) {
                if (x.isEmpty()) {
                    t.add(book);
                    x.add("");
                    chapterImages.add(pending);
                } else {
                    int last = x.size() - 1;
                    for (Illustration image : pending) {
                        chapterImages.get(last).add(new Illustration(x.get(last).length(), image.path));
                    }
                }
            }
            if (x.isEmpty()) throw new IOException("EPUB 里没有可读的正文或插图");
            this.titles = t.toArray(new String[0]);
            this.texts = x.toArray(new String[0]);
        } catch (IOException e) {
            if (z != null) { try { z.close(); } catch (Throwable ignored2) { } }
            throw e;
        } catch (Throwable tt) {
            if (z != null) { try { z.close(); } catch (Throwable ignored2) { } }
            throw new IOException("EPUB 解析失败：" + tt.getMessage());
        }
        this.zip = z;
    }

    @Override public String title(int i) {
        return (i >= 0 && i < titles.length) ? titles[i] : "";
    }

    @Override public String text(int i) {
        return (i >= 0 && i < texts.length) ? texts[i] : "";
    }

    private final Object zipLock = new Object();
    private boolean zipClosed;

    @Override List<Illustration> illustrations(int chapter) {
        return (chapter >= 0 && chapter < chapterImages.size())
                ? chapterImages.get(chapter) : java.util.Collections.emptyList();
    }

    @Override byte[] readIllustration(String path) {
        synchronized (zipLock) {
            if (zipClosed || zip == null) return null;
            return readBytesIn(zip, lowerIndex, path);
        }
    }

    private List<Illustration> parseIllustrations(String html, String document, String plain,
                                                String text, Map<String, Boolean> imageTypes) {
        List<String> paths = new ArrayList<>();
        java.util.regex.Matcher tags = IMAGE_TAG.matcher(html);
        StringBuffer marked = new StringBuffer();
        if (!tags.find()) return new ArrayList<>();
        tags.reset();
        String decoded = decodeEntities(html);
        String marker = "\uFDD0\uFDD1";
        while (decoded.contains(marker)) marker = "\uFDD0" + marker;
        while (tags.find()) {
            String attribute = "img".equalsIgnoreCase(tags.group(1)) ? "src" : "href";
            String ref = null;
            java.util.regex.Matcher attrs = ATTRIBUTE.matcher(tags.group());
            while (attrs.find()) {
                String name = attrs.group(1);
                if (name.equalsIgnoreCase(attribute)
                        || ("href".equals(attribute) && "xlink:href".equalsIgnoreCase(name))) {
                    ref = decodeEntities(attrs.group(2) != null ? attrs.group(2)
                            : attrs.group(3) != null ? attrs.group(3) : attrs.group(4)).trim();
                    break;
                }
            }
            // Resolve only local archive entries; never fetch a URL or read a device file.
            if (ref == null || ref.isEmpty() || ref.startsWith("//") || ref.indexOf(':') >= 0) continue;
            String path = resolveCase(normPath(dirOf(document), ref));
            if (path == null || !imageTypes.getOrDefault(path, isRasterPath(path))) continue;
            paths.add(path);
            tags.appendReplacement(marked, marker);
        }
        List<Illustration> out = new ArrayList<>();
        if (paths.isEmpty()) return out;
        tags.appendTail(marked);
        String annotated = plainText(marked.toString());
        int pos = 0, image = 0, removedPrefix = plain.length() - text.length();
        // Normalization still uses the original text. Align non-whitespace characters to
        // locate the next body character after each image, even across collapsed newlines.
        for (int i = 0; i < annotated.length() && image < paths.size(); ) {
            if (annotated.startsWith(marker, i)) {
                while (pos < plain.length() && Character.isWhitespace(plain.charAt(pos))) pos++;
                out.add(new Illustration(Math.max(0, pos - removedPrefix), paths.get(image++)));
                i += marker.length();
            } else {
                char c = annotated.charAt(i++);
                if (Character.isWhitespace(c)) continue;
                while (pos < plain.length() && Character.isWhitespace(plain.charAt(pos))) pos++;
                if (pos < plain.length() && plain.charAt(pos) == c) pos++;
            }
        }
        return out;
    }

    @Override public int chapterCount() { return texts.length; }

    @Override public String kind() { return "epub"; }

    @Override public String bookTitle() { return book; }

    @Override public void close() {
        synchronized (zipLock) {
            if (zipClosed) return;
            zipClosed = true;
            try { if (zip != null) zip.close(); } catch (Throwable ignored) { }
        }
    }

    // ============================================================
    //  封面（1.24.19）
    // ============================================================

    /**
     * 只取封面图字节，不解析正文。
     *
     * <p>为什么单开一条「只读封面」的路：打开整本要把 spine 里每个 XHTML
     * 抽成纯文本，几十章的书要几百毫秒；书架滚动时每本都这么做会明显发卡。
     * 封面只要 container → OPF → manifest → 一张图，三跳就完事。
     *
     * <p>返回 {@code null} 表示这本没有可用的封面。**SVG 封面也返回 null** ——
     * Android 的 {@code BitmapFactory} 解不了 SVG，硬塞进去只会画出一片空白，
     * 还不如让书架退回文字标记。
     */
    static byte[] readCover(File f) {
        if (f == null || !f.isFile()) return null;
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            Map<String, String> index = new HashMap<>();
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry ze = e.nextElement();
                index.put(ze.getName().toLowerCase(java.util.Locale.US), ze.getName());
            }
            String opfPath = findOpfIn(z, index);
            if (opfPath == null) return null;
            String opf = readTextIn(z, index, opfPath);
            if (opf == null) return null;
            XmlNode packageXml = parseXml(opf);
            String href = coverHrefIn(packageXml, parseManifest(packageXml, dirOf(opfPath)), index);
            if (href == null) return null;
            byte[] raw = readBytesIn(z, index, href);
            return (raw == null || raw.length == 0) ? null : raw;
        } catch (Throwable t) {
            // 封面读不出来不该连累书架：宁可没有图，也不能整排都空着
            return null;
        } finally {
            if (z != null) { try { z.close(); } catch (Throwable ignored) { } }
        }
    }

    /**
     * 找封面的 zip 内路径，按「可信度从高到低」三跳。
     *
     * <ol>
     *   <li>{@code <meta name="cover" content="id"/>} —— EPUB2 的通行写法，
     *       也是唯一带显式声明的；</li>
     *   <li>{@code properties="cover-image"} —— EPUB3 标准；</li>
     *   <li>文件名里带 {@code cover} 的图片 —— 现实里大量包两条都不写，
     *       只能按命名猜。猜错最多是显示一张插图，比没有封面好。</li>
     * </ol>
     */
    private static String coverHrefIn(XmlNode opf, List<ManifestItem> manifest,
                                      Map<String, String> index) {
        String coverId = null;
        for (XmlNode meta : opf.elements("meta")) {
            if ("cover".equalsIgnoreCase(meta.attr("name").trim())) {
                coverId = meta.attr("content");
                if (!coverId.isEmpty()) break;
            }
        }
        if (coverId != null) {
            String id = coverId.trim();
            for (ManifestItem it : manifest) {
                if (id.equals(it.id) && isImage(it)) {
                    String real = resolveIn(index, it.href);
                    if (real != null) return real;
                }
            }
        }
        for (ManifestItem it : manifest) {
            if (it.properties != null && it.properties.contains("cover-image") && isImage(it)) {
                String real = resolveIn(index, it.href);
                if (real != null) return real;
            }
        }
        for (ManifestItem it : manifest) {
            if (!isImage(it) || it.href == null) continue;
            String n = it.href.toLowerCase(java.util.Locale.US);
            int slash = n.lastIndexOf('/');
            String base = slash >= 0 ? n.substring(slash + 1) : n;
            if (base.contains("cover")) {
                String real = resolveIn(index, it.href);
                if (real != null) return real;
            }
        }
        return null;
    }

    /** 是不是能画的位图（SVG 排除，见 {@link #readCover} 的注释） */
    private static boolean isImage(ManifestItem it) {
        String mt = it.mediaType == null ? "" : it.mediaType.toLowerCase(java.util.Locale.US);
        if (mt.startsWith("image/")) return !mt.contains("svg");
        return isRasterPath(it.href);
    }

    private static boolean isRasterPath(String path) {
        String h = path == null ? "" : path.toLowerCase(java.util.Locale.US);
        return h.endsWith(".jpg") || h.endsWith(".jpeg") || h.endsWith(".png")
                || h.endsWith(".gif") || h.endsWith(".webp") || h.endsWith(".bmp");
    }

    /** 读 zip 内某个条目的原始字节（不解码） */
    private static byte[] readBytesIn(ZipFile z, Map<String, String> index, String path) {
        String real = resolveIn(index, path);
        if (real == null) return null;
        ZipEntry e = z.getEntry(real);
        if (e == null || e.isDirectory() || e.getSize() > MAX_IMAGE_BYTES) return null;
        try (InputStream in = z.getInputStream(e)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                if (bos.size() > MAX_IMAGE_BYTES - r) return null;
                bos.write(buf, 0, r);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    // ============================================================
    //  容器解析
    // ============================================================

    /** 从 META-INF/container.xml 找 OPF 的真实路径 */
    private String findOpfPath(ZipFile z) throws IOException { return findOpfIn(z, lowerIndex); }

    /** {@link #findOpfPath} 的静态版：封面提取要能不建实例地走这条路 */
    private static String findOpfIn(ZipFile z, Map<String, String> index) throws IOException {
        String xml = readTextIn(z, index, "META-INF/container.xml");
        if (xml != null) {
            for (XmlNode root : parseXml(xml).elements("rootfile")) {
                String real = resolveIn(index, root.attr("full-path"));
                if (real != null) return real;
            }
        }
        // 兜底：先找根目录/一层目录下的 .opf（最常见），没有再放宽到任意层级
        for (Map.Entry<String, String> e : index.entrySet()) {
            String n = e.getKey();
            if (n.endsWith(".opf") && n.indexOf('/') == n.lastIndexOf('/')) {
                return e.getValue();
            }
        }
        for (Map.Entry<String, String> e : index.entrySet()) {
            if (e.getKey().endsWith(".opf")) return e.getValue();
        }
        return null;
    }

    /** 清单项 */
    private static final class ManifestItem {
        String id = "";
        String href = "";
        String mediaType = "";
        String properties = "";
    }

    private static List<ManifestItem> parseManifest(XmlNode opf, String baseDir) {
        List<ManifestItem> out = new ArrayList<>();
        for (XmlNode manifest : opf.elements("manifest")) for (XmlNode item : manifest.children) {
            if (!"item".equals(item.name)) continue;
            ManifestItem it = new ManifestItem();
            it.id = item.attr("id");
            it.href = item.attr("href");
            it.mediaType = item.attr("media-type");
            it.properties = item.attr("properties");
            if (!it.href.isEmpty()) { it.href = normPath(baseDir, it.href); out.add(it); }
        }
        return out;
    }

    private static List<String> parseSpine(XmlNode opf) throws IOException {
        List<String> out = new ArrayList<>();
        for (XmlNode spine : opf.elements("spine")) for (XmlNode item : spine.children) {
            if (!"itemref".equals(item.name)) continue;
            String id = item.attr("idref");
            if (id.isEmpty()) throw new IOException("EPUB 正文清单缺少 idref");
            out.add(id);
        }
        return out;
    }

    /** idref → 实际 zip 路径，并过滤掉非文档项（图片/样式） */
    private List<String> resolveOrder(List<String> spine, List<ManifestItem> manifest) throws IOException {
        Map<String, ManifestItem> byId = new HashMap<>();
        for (ManifestItem it : manifest) {
            if (it.id != null) byId.put(it.id, it);
        }
        List<String> out = new ArrayList<>();
        for (String id : spine) {
            ManifestItem it = byId.get(id);
            if (it == null) throw new IOException("EPUB 正文清单缺少条目：" + id);
            if (!isDocument(it)) continue;
            String real = resolveCase(it.href);
            if (real == null) throw new IOException("EPUB 正文章节缺失：" + it.href);
            out.add(real);
        }
        // 仅兼容完全缺少 spine 的旧书；存在的正文引用缺失时必须报错，不能静默漏章。
        if (spine.isEmpty()) {
            List<ManifestItem> docs = new ArrayList<>();
            for (ManifestItem it : manifest) if (isDocument(it)) docs.add(it);
            java.util.Collections.sort(docs, (a, b) -> naturalCompare(a.href, b.href));
            for (ManifestItem it : docs) {
                String real = resolveCase(it.href);
                if (real == null) throw new IOException("EPUB 正文章节缺失：" + it.href);
                out.add(real);
            }
        }
        return out;
    }

    private static boolean isDocument(ManifestItem it) {
        String mt = it.mediaType == null ? "" : it.mediaType.toLowerCase(java.util.Locale.US);
        if (mt.contains("xhtml") || mt.contains("html")) return true;
        String h = it.href == null ? "" : it.href.toLowerCase(java.util.Locale.US);
        return h.endsWith(".xhtml") || h.endsWith(".html") || h.endsWith(".htm");
    }

    /**
     * 解析 NCX 或 NAV 目录，给出 文档路径 → 章节标题。
     *
     * <p>优先 NAV（EPUB3，XHTML 格式的目录页），再 NCX（EPUB2）。
     * 两者都没有就返回空表，调用方回落到文档标题。
     */
    private Map<String, String> parseToc(ZipFile z, List<ManifestItem> manifest, String baseDir) {
        Map<String, String> out = new HashMap<>();
        String navPath = null;
        String ncxPath = null;
        for (ManifestItem it : manifest) {
            String props = it.properties == null ? "" : it.properties;
            String mt = it.mediaType == null ? "" : it.mediaType.toLowerCase(java.util.Locale.US);
            if (props.contains("nav") && navPath == null) navPath = resolveCase(it.href);
            if (mt.contains("dtbncx") && ncxPath == null) ncxPath = resolveCase(it.href);
        }
        if (navPath != null) parseNav(readText(z, navPath), dirOf(navPath), out);
        if (out.isEmpty() && ncxPath != null) parseNcx(readText(z, ncxPath), dirOf(ncxPath), out);
        return out;
    }

    private void parseNav(String xml, String base, Map<String, String> out) {
        if (xml == null) return;
        try {
            for (XmlNode link : parseXml(xml).elements("a")) addToc(out, base, link.attr("href"), link.allText());
        } catch (IOException ignored) { /* Optional navigation; chapter headings remain available. */ }
    }

    private void parseNcx(String xml, String base, Map<String, String> out) {
        if (xml == null) return;
        try {
            for (XmlNode point : parseXml(xml).elements("navPoint")) {
                String label = "", src = "";
                for (XmlNode child : point.children) {
                    if ("navLabel".equals(child.name)) label = child.allText();
                    if ("content".equals(child.name)) src = child.attr("src");
                }
                addToc(out, base, src, label);
            }
        } catch (IOException ignored) { }
    }

    private void addToc(Map<String, String> out, String base, String href, String label) {
        label = label.replaceAll("[\\s\\u3000]+", " ").trim();
        if (href.isEmpty() || href.startsWith("#") || label.isEmpty()) return;
        String real = resolveCase(normPath(base, href));
        if (real != null && !out.containsKey(real)) out.put(real, label);
    }

    private void checkEncryption(ZipFile z, List<ManifestItem> manifest) throws IOException {
        if (z.getEntry("META-INF/encryption.xml") == null) return;
        String xml = readText(z, "META-INF/encryption.xml");
        if (xml == null) throw new IOException("EPUB 加密声明无法读取");
        // Font obfuscation is not DRM: https://www.w3.org/TR/epub-33/#sec-resource-obfuscation
        for (XmlNode encrypted : parseXml(xml).elements("EncryptedData")) {
            List<XmlNode> methods = encrypted.elements("EncryptionMethod"), refs = encrypted.elements("CipherReference");
            boolean fontOnly = methods.size() == 1 && refs.size() == 1;
            String algorithm = methods.isEmpty() ? "" : methods.get(0).attr("Algorithm");
            fontOnly &= "http://www.idpf.org/2008/embedding".equals(algorithm)
                    || "http://ns.adobe.com/pdf/enc#RC".equals(algorithm);
            String resource = refs.isEmpty() ? null : resolveCase(normPath("", refs.get(0).attr("URI")));
            boolean font = false;
            for (ManifestItem item : manifest) {
                if (resource == null || !resource.equals(resolveCase(item.href))) continue;
                String type = item.mediaType.toLowerCase(java.util.Locale.ROOT);
                String path = item.href.toLowerCase(java.util.Locale.ROOT);
                font = !isDocument(item) && (type.startsWith("font/") || type.contains("font")
                        || path.endsWith(".ttf") || path.endsWith(".otf") || path.endsWith(".woff") || path.endsWith(".woff2"));
                break;
            }
            if (!fontOnly || !font) throw new IOException("这本 EPUB 带 DRM 加密，暂不支持");
        }
    }

    /** Bounded, offline SAX parsing for EPUB metadata (also runs on the desktop JVM). */
    private static XmlNode parseXml(String xml) throws IOException {
        if (xml == null || xml.contains("<!ENTITY")) throw new IOException("EPUB XML 含不支持的实体声明");
        try {
            // https://developer.android.com/reference/javax/xml/parsers/SAXParserFactory
            javax.xml.parsers.SAXParserFactory factory = javax.xml.parsers.SAXParserFactory.newInstance();
            factory.setNamespaceAware(false); // Tolerate legacy books with undeclared dc: prefixes.
            org.xml.sax.XMLReader reader = factory.newSAXParser().getXMLReader();
            for (String feature : new String[]{"http://xml.org/sax/features/external-general-entities",
                    "http://xml.org/sax/features/external-parameter-entities",
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd"}) {
                try { reader.setFeature(feature, false); } catch (org.xml.sax.SAXException ignored) { }
            }
            reader.setEntityResolver((publicId, systemId) -> new org.xml.sax.InputSource(new java.io.StringReader("")));
            XmlNode root = new XmlNode("");
            java.util.ArrayDeque<XmlNode> stack = new java.util.ArrayDeque<>();
            stack.push(root);
            org.xml.sax.helpers.DefaultHandler handler = new org.xml.sax.helpers.DefaultHandler() {
                int nodes;
                @Override public void startElement(String uri, String local, String name, org.xml.sax.Attributes attrs)
                        throws org.xml.sax.SAXException {
                    if (++nodes > 50000 || stack.size() > 64) throw new org.xml.sax.SAXException("XML 结构过大");
                    XmlNode node = new XmlNode(localName(name));
                    for (int i = 0; i < attrs.getLength(); i++) node.attrs.put(attrs.getQName(i), attrs.getValue(i));
                    stack.peek().children.add(node); stack.peek().content.add(node); stack.push(node);
                }
                @Override public void characters(char[] text, int start, int length) { stack.peek().content.add(new String(text, start, length)); }
                @Override public void endElement(String uri, String local, String name) { stack.pop(); }
                @Override public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
                @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
            };
            reader.setContentHandler(handler); reader.setErrorHandler(handler);
            reader.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
            return root;
        } catch (Exception e) { throw new IOException("EPUB XML 无法解析：" + e.getMessage(), e); }
    }

    private static String localName(String name) { int colon = name.indexOf(':'); return name.substring(colon + 1); }
    private static String firstText(XmlNode root, String name) {
        List<XmlNode> nodes = root.elements(name); return nodes.isEmpty() ? "" : nodes.get(0).allText().trim();
    }
    private static final class XmlNode {
        final String name;
        final Map<String, String> attrs = new HashMap<>();
        final List<XmlNode> children = new ArrayList<>();
        final List<Object> content = new ArrayList<>();
        XmlNode(String name) { this.name = name; }
        String attr(String name) { String value = attrs.get(name); return value == null ? "" : value; }
        List<XmlNode> elements(String target) {
            List<XmlNode> result = new ArrayList<>();
            if (name.equals(target)) result.add(this);
            for (XmlNode child : children) result.addAll(child.elements(target));
            return result;
        }
        String allText() {
            StringBuilder text = new StringBuilder();
            for (Object part : content) text.append(part instanceof XmlNode ? ((XmlNode) part).allText() : part);
            return text.toString();
        }
    }

    // ============================================================
    //  XHTML → 纯文本
    // ============================================================

    /**
     * 把 XHTML 正文抽成纯文本。
     *
     * <p>要点：
     * <ul>
     *   <li>去掉 {@code <head>}（含 style/script）、注释、CDATA；</li>
     *   <li>块级标签（p/div/br/h1~h6/li/tr）转成换行——<b>这是段落能分开的唯一依据</b>；</li>
     *   <li>{@code &lt; &gt; &amp; &quot; &nbsp; &#xxx;} 等实体还原成真字符；</li>
     *   <li>行内标签（span/b/i/em/a）直接删掉，不产生换行。</li>
     * </ul>
     *
     * <p>⚠️ 顺序不能换：先删 script/style 的<b>内容</b>，再删标签。
     * 反过来会把 {@code <style>} 里的 CSS 文本当成正文留在页面上。
     */
    private static final java.util.regex.Pattern RE_COMMENT = java.util.regex.Pattern.compile("(?is)<!--.*?-->");
    private static final java.util.regex.Pattern RE_HEAD = java.util.regex.Pattern.compile("(?is)<head\\b[^>]*>.*?</head\\s*>");
    private static final java.util.regex.Pattern RE_SCRIPT = java.util.regex.Pattern.compile("(?is)<script.*?</script>");
    private static final java.util.regex.Pattern RE_STYLE = java.util.regex.Pattern.compile("(?is)<style.*?</style>");
    private static final java.util.regex.Pattern RE_CDATA = java.util.regex.Pattern.compile("(?is)<!\\[CDATA\\[.*?\\]\\]>");
    private static final java.util.regex.Pattern RE_DOCTYPE = java.util.regex.Pattern.compile("(?is)<!DOCTYPE.*?>");
    private static final java.util.regex.Pattern RE_BR = java.util.regex.Pattern.compile("(?i)<br\\s*/?>");
    private static final java.util.regex.Pattern RE_BLOCK_CLOSE = java.util.regex.Pattern.compile("(?i)</(p|div|h[1-6]|li|tr|blockquote|section|article|pre)>");
    private static final java.util.regex.Pattern RE_BLOCK_OPEN = java.util.regex.Pattern.compile("(?i)<(p|div|h[1-6]|li|tr|blockquote|section|article|pre)(\\s[^>]*)?>");
    private static final java.util.regex.Pattern RE_ANY_TAG = java.util.regex.Pattern.compile("(?s)<[^>]+>");
    private static final java.util.regex.Pattern RE_TAB_NBSP = java.util.regex.Pattern.compile("[\\t\\u00A0]+");
    private static final java.util.regex.Pattern RE_MULTI_SPACE = java.util.regex.Pattern.compile(" {2,}");
    private static final java.util.regex.Pattern RE_NL_SPACE = java.util.regex.Pattern.compile(" *\\n *");
    private static final java.util.regex.Pattern RE_MULTI_NL = java.util.regex.Pattern.compile("\\n{3,}");
    private static final java.util.regex.Pattern RE_HEADING_SPACE = java.util.regex.Pattern.compile("[\\s\\u3000]+");

    static String htmlToText(String html) {
        return html == null ? "" : plainText(removeNonBody(html));
    }

    private static String removeNonBody(String html) {
        String s = RE_COMMENT.matcher(html).replaceAll("");
        s = RE_HEAD.matcher(s).replaceAll("");
        s = RE_SCRIPT.matcher(s).replaceAll("");
        s = RE_STYLE.matcher(s).replaceAll("");
        s = RE_CDATA.matcher(s).replaceAll("");
        s = RE_DOCTYPE.matcher(s).replaceAll("");
        return s;
    }

    private static String plainText(String s) {
        // Strip image tags as a whole, including > in a quoted attribute.
        s = IMAGE_TAG.matcher(s).replaceAll("");
        // 块级 → 换行
        s = RE_BR.matcher(s).replaceAll("\n");
        s = RE_BLOCK_CLOSE.matcher(s).replaceAll("\n");
        s = RE_BLOCK_OPEN.matcher(s).replaceAll("\n");
        // 其余标签全删
        s = RE_ANY_TAG.matcher(s).replaceAll("");
        s = decodeEntities(s);
        s = NovelSource.normalizeNewlines(s);
        // 收拾空白：行内连续空格压一个，两个以上空行压成一个
        s = RE_TAB_NBSP.matcher(s).replaceAll(" ");
        s = RE_MULTI_SPACE.matcher(s).replaceAll(" ");
        s = RE_NL_SPACE.matcher(s).replaceAll("\n");
        s = RE_MULTI_NL.matcher(s).replaceAll("\n\n");
        return s.trim();
    }

    /** Decode once: an escaped literal such as &amp;#65; stays literal. */
    static String decodeEntities(String text) {
        if (text == null) return "";
        if (text.indexOf('&') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            if (text.charAt(i) == '&') {
                int end = i + 1;
                while (end < text.length() && end - i <= 34 && ";&<> \t\r\n".indexOf(text.charAt(end)) < 0) end++;
                if (end < text.length() && text.charAt(end) == ';') {
                    String key = text.substring(i + 1, end);
                    String val = key.equals("nbsp") ? " " : EpubEntities.NAMES.get(key);
                    if (key.startsWith("#")) try {
                        boolean hex = key.length() > 2 && (key.charAt(1) == 'x' || key.charAt(1) == 'X');
                        int cp = Integer.parseInt(key.substring(hex ? 2 : 1), hex ? 16 : 10);
                        val = cp > 0 && Character.isValidCodePoint(cp) && (cp < 0xd800 || cp > 0xdfff)
                                ? new String(Character.toChars(cp)) : "\ufffd";
                    } catch (NumberFormatException ignored) { }
                    if (val != null) { out.append(val); i = end + 1; continue; }
                }
            }
            out.append(text.charAt(i++));
        }
        return out.toString();
    }

    /**
     * 去掉正文开头那行「章标题」——它跟阅读器自己画的章名重复了。
     *
     * <h3>为什么会有重复</h3>
     * EPUB 的正文文件普遍以 {@code <h2>第一章 起步</h2>} 开头（h1~h3 都见过），
     * 这是排版习惯，不是错误。而 {@code NovelTextView} 会在每章第一屏顶上
     * 用大字自绘章名，于是屏幕上出现两行一模一样的字。
     * TXT 链路没这毛病——{@code TxtNovelSource.splitChapters()} 把标题行
     * 吃进了 {@code titles[]}，正文里本来就没有它。EPUB 这边要补上同一步。
     *
     * <h3>判定为什么要宽松</h3>
     * 书名/目录里的写法跟正文里常差一口气：目录写 {@code 第一章 起步}、
     * 正文写 {@code 第一章　起步}（全角空格），或者正文多了书名号。
     * 所以比较时把<b>所有空白字符去掉</b>再比——只有整行完全同义才删，
     * 不会误删「第一章 起步（下）」这类真正正文的第一句。
     *
     * <p>⚠️ 删完若正文变空就把原样还回去：宁可重复一行标题，
     * 也不能让一章变成空白页。
     */
    static String stripLeadingTitle(String plain, String title) {
        if (plain == null || plain.isEmpty()) return "";
        if (title == null || title.isEmpty()) return plain;
        String want = squash(title);
        if (want.isEmpty()) return plain;

        int i = 0;
        int n = plain.length();
        while (i < n && Character.isWhitespace(plain.charAt(i))) i++;
        if (i >= n) return plain;
        int nl = plain.indexOf('\n', i);
        String firstLine = (nl < 0) ? plain.substring(i) : plain.substring(i, nl);
        if (!squash(firstLine).equals(want)) return plain;

        String rest = (nl < 0) ? "" : plain.substring(nl + 1);
        // 后面只剩空白 → 把这行留着当正文，别让章节变空（顺手去掉尾随空行）
        if (rest.trim().isEmpty()) return plain.trim();
        return rest.trim();
    }

    /** 去掉全部空白（含全角空格 U+3000），用于「同义比较」 */
    private static String squash(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == '\u3000') continue;
            sb.append(c);
        }
        return sb.toString();
    }

    /** 取第一个 h1/h2 当标题（没有目录时用） */
    static String firstHeading(String html) {
        if (html == null) return "";
        String lower = html.toLowerCase(java.util.Locale.US);
        for (String tag : new String[]{"h1", "h2", "h3", "title"}) {
            int s = lower.indexOf("<" + tag);
            if (s < 0) continue;
            int gt = html.indexOf('>', s);
            if (gt < 0) continue;
            int e = lower.indexOf("</" + tag, gt);
            if (e < 0) continue;
            String t = decodeEntities(RE_ANY_TAG.matcher(html.substring(gt + 1, e)).replaceAll("")).trim();
            t = RE_HEADING_SPACE.matcher(t).replaceAll(" ");
            if (!t.isEmpty() && t.length() <= 80) return t;
        }
        return "";
    }

    // ============================================================
    //  小工具
    // ============================================================

    /** 读 zip 内某个条目为 UTF-8 文本；不存在返回 null */
    private String readText(ZipFile z, String path) { return readTextIn(z, lowerIndex, path); }

    private static String readTextIn(ZipFile z, Map<String, String> index, String path) {
        String real = resolveIn(index, path);
        if (real == null) return null;
        ZipEntry e = z.getEntry(real);
        if (e == null || e.isDirectory() || e.getSize() > MAX_TEXT_BYTES) return null;
        try (InputStream in = z.getInputStream(e)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(
                    e.getSize() > 0 ? (int) Math.min(e.getSize(), 1 << 20) : 8192);
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                if (bos.size() > MAX_TEXT_BYTES - r) return null;
                bos.write(buf, 0, r);
            }
            byte[] raw = bos.toByteArray();
            // XHTML 规范要求 UTF-8，但现实里有 GBK 的；用同一套探测
            java.nio.charset.Charset cs = detectCharset(raw, raw.length);
            int skip = skipBom(raw, raw.length, cs);
            return new String(raw, skip, raw.length - skip, cs);
        } catch (Throwable t) {
            return null;
        }
    }

    /** zip 内路径大小写不敏感匹配（有些包无视大小写） */
    private String resolveCase(String path) { return resolveIn(lowerIndex, path); }

    private static String resolveIn(Map<String, String> index, String path) {
        if (path == null) return null;
        String p = path;
        while (p.startsWith("./")) p = p.substring(2);
        String hit = index.get(p.toLowerCase(java.util.Locale.US));
        if (hit != null) return hit;
        // 百分号编码（%20 之类）
        try {
            // href 是归档内路径。URLDecoder 默认按表单处理，需保留字面加号。
            String dec = java.net.URLDecoder.decode(p.replace("+", "%2B"), "UTF-8");
            String d2 = index.get(dec.toLowerCase(java.util.Locale.US));
            if (d2 != null) return d2;
        } catch (Throwable ignored) { }
        return null;
    }

    /** 相对路径归一到 zip 内的绝对路径 */
    static String normPath(String baseDir, String href) {
        String h = href;
        int hash = h.indexOf('#');
        if (hash >= 0) h = h.substring(0, hash);
        int q = h.indexOf('?');
        if (q >= 0) h = h.substring(0, q);
        if (h.startsWith("/")) return h.substring(1);
        String joined = (baseDir == null || baseDir.isEmpty()) ? h : baseDir + "/" + h;
        // 消掉 ../ 与 ./（不用 java.nio.file.Path：Android API 26+ 才有）
        List<String> parts = new ArrayList<>();
        for (String seg : joined.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
                continue;
            }
            parts.add(seg);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    static String dirOf(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(0, i) : "";
    }

    static String stripExt(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    /**
     * 自然序比较（`ch2` 排在 `ch10` 前面）。
     *
     * <p>与 {@code Util.naturalCompare} 同一套口径，但这里自己实现一份：
     * 本层不能引 {@code Util}（它牵着 {@code android.*}），否则 PC 侧测试
     * 就得挂 android.jar，这一层「零依赖可单测」的约定就没了。
     */
    static int naturalCompare(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i, sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                long na = Long.parseLong(a.substring(si, i));
                long nb = Long.parseLong(b.substring(sj, j));
                if (na != nb) return na < nb ? -1 : 1;
                continue;
            }
            char la = Character.toLowerCase(ca), lb = Character.toLowerCase(cb);
            if (la != lb) return la < lb ? -1 : 1;
            i++;
            j++;
        }
        return (a.length() - i) - (b.length() - j);
    }

    /** 取某个标签内的文本（去标签、解实体、压空白） */
    static String tagText(String xml, String tag) {
        if (xml == null) return "";
        String lower = xml.toLowerCase(java.util.Locale.US);
        int s = lower.indexOf("<" + tag.toLowerCase(java.util.Locale.US));
        if (s < 0) return "";
        int gt = xml.indexOf('>', s);
        if (gt < 0) return "";
        int e = lower.indexOf("</" + tag.toLowerCase(java.util.Locale.US), gt);
        if (e < 0) return "";
        return decodeEntities(xml.substring(gt + 1, e).replaceAll("(?s)<[^>]+>", ""))
                .replaceAll("[\\s\\u3000]+", " ").trim();
    }

    /** 取标签属性值；pos 指向 "name=" 的位置 */
    /** Attribute-only compatibility helper for HTML fragments; metadata uses SAX above. */
    static String attr(String tag, String name) {
        if (tag == null || name == null) return null;
        java.util.regex.Matcher match = ATTRIBUTE.matcher(tag);
        while (match.find()) {
            if (!name.equals(match.group(1))) continue;
            String value = match.group(2) != null ? match.group(2)
                    : match.group(3) != null ? match.group(3) : match.group(4);
            return decodeEntities(value);
        }
        return null;
    }

    static String stripTags(String s) {
        return s == null ? "" : s.replaceAll("(?s)<[^>]+>", "");
    }
}
