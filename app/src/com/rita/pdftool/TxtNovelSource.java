package com.rita.pdftool;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯文本 txt 小说（只做读入 + 分章 + 编码探测）。
 *
 * <h3>分章策略：先认标题，认不出来按字数切</h3>
 * 中文小说 txt 有两种形态，两种都得能读：
 * <ol>
 *   <li><b>有章节标题</b>：{@code 第一章 xxx} / {@code 第 12 回} / {@code 第三节}。
 *       按标题切，章节名原样用作标题——这是绝大多数网络小说下载的形态。</li>
 *   <li><b>整本一大坨</b>：没有标题，或者只是用空行隔开。这种按
 *       {@link #CHARS_PER_CHAPTER} 个字切块，标题给「第 N 节」。</li>
 * </ol>
 *
 * <p>⚠️ 切块兜底不能省。若认不出标题就不分章，整本会变成「一章」，
 * 而阅读器的进度是「章 = 页」——一章意味着进度条永远 0%，「已读」永远不出现，
 * 用户翻到结尾也不知道自己读到哪。
 *
 * <h3>为什么全部读进内存</h3>
 * 小说普遍几 MB，最大的也远小于 {@link #MAX_TEXT_BYTES}(32MB)。
 * 流式分章要处理「跨缓冲区半行」，复杂度换不来实际收益；
 * 而按内存换简单，能让分章逻辑在 PC 上被直接测（无 IO 依赖）。
 */
final class TxtNovelSource extends NovelSource {

    /** 认不出章节标题时，每块多少字。约等于手机一屏 3~5 屏的阅读量。 */
    static final int CHARS_PER_CHAPTER = 4000;

    /**
     * 章节标题正则。
     *
     * <p>刻意**不**用「^第.{1,6}[章节回卷]」这种宽泛写法：
     * 正文里「第二天」「第三回合」会被误判成章节标题，一本小说切成几百段。
     * 「回、节、篇、集」后需有分隔符或到行尾。「第一章开端」这样的紧凑章名仍可识别。
     *
     * <p>⚠️ 量词里**不含「卷」**：卷不是章。中文排版里「第二卷」下面可能还有
     * 好几章，把卷当章会切出一堆只有标题、没有正文的空章。卷由
     * {@link #VOLUME_HEAD} 单独认，并作为分隔行带到下一章开头。
     */
    private static final Pattern CHAPTER_HEAD = Pattern.compile(
            "^[\\s\\u3000]*第[0-9０-９零一二三四五六七八九十百千万两]{1,10}"
                    + "(?:章.{0,63}|[节回篇集](?:[\\s\\u3000:：、.．\\-—].{0,62})?)$");

    /** 卷标题（只当分隔提示，不单独成章；带到下一章开头） */
    private static final Pattern VOLUME_HEAD = Pattern.compile(
            "^[\\s\\u3000]*第[0-9０-９零一二三四五六七八九十百千万两]{1,10}卷.*$");

    private final String[] titles;
    private final String[] texts;
    private final String book;
    private volatile NovelTextCleaner.Compiled cleaner;
    private String[] cleanedCache;

    enum Encoding {
        AUTO("自动识别", null), UTF8("UTF-8", "UTF-8"), GB("GB18030", "GB18030"),
        BIG5("Big5", "Big5"), LE("UTF-16LE", "UTF-16LE"), BE("UTF-16BE", "UTF-16BE");
        final String label, charset;
        Encoding(String label, String charset) { this.label = label; this.charset = charset; }
        static Encoding fromKey(String key) {
            for (Encoding e : values()) if (e.name().equals(key)) return e;
            return AUTO;
        }
    }

    TxtNovelSource(File f) throws IOException { this(f, Encoding.AUTO); }

    TxtNovelSource(File f, Encoding encoding) throws IOException {
        if (f == null || !f.isFile()) throw new IOException("文件不存在");
        if (f.length() > MAX_TEXT_BYTES) {
            throw new IOException("文件太大（" + (f.length() / 1024 / 1024)
                    + " MB），单本上限 " + (MAX_TEXT_BYTES / 1024 / 1024) + " MB");
        }
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        this.book = dot > 0 ? name.substring(0, dot) : name;

        byte[] raw = readAll(f);
        String all = decode(raw, raw.length, encoding, true);
        raw = null; // 及时释放原始字节数组，降低大 TXT 峰值内存

        Split split = splitChapters(all);
        this.titles = split.titles;
        this.texts = split.texts;
        if (this.texts.length == 0) throw new IOException("文件是空的，没有可读内容");
    }

    static String preview(File file, Encoding encoding) throws IOException {
        if (encoding == Encoding.AUTO) {
            if (file.length() > MAX_TEXT_BYTES) throw new IOException("文件超过 32 MB");
            byte[] head = readHead(file, 8192);
            java.nio.charset.Charset cs = detectCharsetStream(file, head);
            return previewText(decode(head, head.length, cs, file.length() <= head.length, false));
        }
        byte[] head = readHead(file, 8192);
        return previewText(decode(head, head.length, encoding, file.length() <= head.length));
    }

    /** 流式检测文件编码：与 detectCharset 语义完全一致，但只需 64 KB 滚动缓冲而非整文件读入内存。 */
    private static java.nio.charset.Charset detectCharsetStream(File file, byte[] head) throws IOException {
        int n = head.length;
        if (n >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF) {
            return java.nio.charset.StandardCharsets.UTF_8;
        }
        if (n >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE) {
            return java.nio.charset.StandardCharsets.UTF_16LE;
        }
        if (n >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF) {
            return java.nio.charset.StandardCharsets.UTF_16BE;
        }
        java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        byte[] rawBuf = new byte[65536];
        java.nio.ByteBuffer inBuf = java.nio.ByteBuffer.allocate(65536 + 16);
        java.nio.CharBuffer scratch = java.nio.CharBuffer.allocate(65536);
        try (InputStream in = new FileInputStream(file)) {
            long total = 0;
            int r;
            while ((r = in.read(rawBuf)) > 0) {
                total += r;
                if (total > MAX_TEXT_BYTES) throw new IOException("文件超过 32 MB");
                inBuf.put(rawBuf, 0, r);
                inBuf.flip();
                while (true) {
                    scratch.clear();
                    java.nio.charset.CoderResult cr = dec.decode(inBuf, scratch, false);
                    if (cr.isError()) return java.nio.charset.Charset.forName("GB18030");
                    if (cr.isUnderflow()) break;
                }
                inBuf.compact();
            }
            inBuf.flip();
            scratch.clear();
            if (dec.decode(inBuf, scratch, true).isError()) return java.nio.charset.Charset.forName("GB18030");
            scratch.clear();
            if (dec.flush(scratch).isError()) return java.nio.charset.Charset.forName("GB18030");
            return java.nio.charset.StandardCharsets.UTF_8;
        }
    }

    private static String previewText(String text) {
        int end = NovelCharacters.boundary(text, 0, Math.min(text.length(), 550));
        return text.substring(0, end).trim();
    }

    static String decode(byte[] raw, int length, Encoding encoding, boolean end) throws IOException {
        java.nio.charset.Charset cs = encoding == Encoding.AUTO ? detectCharset(raw, length)
                : java.nio.charset.Charset.forName(encoding.charset);
        return decode(raw, length, cs, end, encoding != Encoding.AUTO);
    }

    private static String decode(byte[] raw, int length, java.nio.charset.Charset cs,
                                 boolean end, boolean strict) throws IOException {
        int skip = skipBom(raw, length, cs);
        String text;
        if (end && !strict) text = new String(raw, skip, length - skip, cs);
        else {
            java.nio.charset.CharsetDecoder decoder = cs.newDecoder();
            if (!strict) decoder.onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE);
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(raw, skip, length - skip);
            try {
                if (end) text = decoder.decode(bytes).toString();
                else {
                    // A sampled prefix can end mid-character. Decode without flushing that tail.
                    java.nio.CharBuffer chars = java.nio.CharBuffer.allocate((int) Math.ceil(
                            (length - skip) * decoder.maxCharsPerByte()) + 2);
                    java.nio.charset.CoderResult result = decoder.decode(bytes, chars, false);
                    if (result.isError()) result.throwException();
                    chars.flip();
                    text = chars.toString();
                }
            } catch (java.nio.charset.CharacterCodingException e) {
                throw new IOException("内容不符合 " + cs.name() + " 编码，请试试其他编码", e);
            }
        }
        return normalizeNewlines(text).replace('\u00A0', ' ');
    }

    synchronized void setCleaner(NovelTextCleaner.Compiled next) {
        this.cleaner = (next != null && next.isActive()) ? next : null;
        this.cleanedCache = null;
    }

    /** 未经净化的原始章节正文（供净化规则编辑实时预览使用）。 */
    String rawText(int i) {
        return (i >= 0 && i < texts.length) ? texts[i] : "";
    }

    @Override public String title(int i) {
        return (i >= 0 && i < titles.length) ? titles[i] : "";
    }

    @Override public synchronized String text(int i) {
        if (i < 0 || i >= texts.length) return "";
        NovelTextCleaner.Compiled active = this.cleaner;
        if (active == null || !active.isActive()) return texts[i];
        if (cleanedCache == null) cleanedCache = new String[texts.length];
        if (cleanedCache[i] == null) {
            cleanedCache[i] = active.clean(texts[i]);
        }
        return cleanedCache[i];
    }

    @Override public int chapterCount() { return texts.length; }

    @Override public String kind() { return "txt"; }

    @Override public String bookTitle() { return book; }

    @Override public void close() { /* 全在内存里，没有句柄要放 */ }

    // ============================================================
    //  分章
    // ============================================================

    /** 分章结果（纯数据，便于单独测） */
    static final class Split {
        final String[] titles;
        final String[] texts;
        Split(List<String> t, List<String> x) {
            titles = t.toArray(new String[0]);
            texts = x.toArray(new String[0]);
        }
    }

    /**
     * 把全文切成章节。
     *
     * <p>规则：遇到章节标题行就开新章；标题行之前的序章/前言单独成章（标题「前言」），
     * 连续出现的标题也要保留。一整本都没标题时按字数切。
     *
     * <p>卷标题（「第二卷 …」）**不属于任何一章**：它挂起在 {@code pendingVolume} 里，
     * 等下一个章节标题出现时<b>带到新章开头</b>。这样做是因为卷在书里是
     * 「下一段的界碑」——排在上一章末尾会被读者当成上一章的内容，
     * 而它明明是下面几章的抬头。
     */
    private static final Pattern SPACE_COLLAPSE = Pattern.compile("[\\s\\u3000]+");

    static Split splitChapters(String all) {
        List<String> titles = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        if (all == null || all.trim().isEmpty()) return new Split(titles, texts);

        // 用 indexOf('\n') 游标遍历，避免 all.split("\n", -1) 瞬间分配几十万行 String[]
        StringBuilder cur = new StringBuilder();
        String curTitle = null;
        StringBuilder pendingVolume = new StringBuilder();
        boolean sawHead = false;
        Matcher chMatcher = CHAPTER_HEAD.matcher("");
        Matcher volMatcher = VOLUME_HEAD.matcher("");
        int len = all.length();
        int pos = 0;

        while (pos <= len) {
            int nl = all.indexOf('\n', pos);
            int end = nl < 0 ? len : nl;
            // 不分配子串先跳过首尾空白检查长度，绝大多数正文行 > 80 字直接跳过正则
            int s = pos, e = end;
            while (s < e && all.charAt(s) <= ' ') s++;
            while (e > s && all.charAt(e - 1) <= ' ') e--;
            int trimmedLen = e - s;
            boolean matched = false;
            if (trimmedLen > 0 && trimmedLen <= 80) {
                String t = all.substring(s, e);
                if (chMatcher.reset(t).matches()) {
                    sawHead = true;
                    String body = cur.toString().trim();
                    if (!body.isEmpty() || curTitle != null) {
                        titles.add(curTitle == null ? "前言" : curTitle);
                        texts.add(body);
                    }
                    curTitle = SPACE_COLLAPSE.matcher(t).replaceAll(" ");
                    cur.setLength(0);
                    if (pendingVolume.length() > 0) {
                        cur.append(pendingVolume);
                        pendingVolume.setLength(0);
                    }
                    matched = true;
                } else if (volMatcher.reset(t).matches()) {
                    pendingVolume.append(SPACE_COLLAPSE.matcher(t).replaceAll(" ")).append('\n');
                    matched = true;
                }
            }
            if (!matched) {
                cur.append(all, pos, end).append('\n');
            }
            if (nl < 0) break;
            pos = nl + 1;
        }
        if (!sawHead) return chunk(all);
        // 最后一个标题后面即使没有正文，也不能无声丢弃。
        if (pendingVolume.length() > 0) cur.append('\n').append(pendingVolume);
        titles.add(curTitle);
        texts.add(cur.toString().trim());
        // Keep chapter indices stable for existing progress; do not discard long chapter tails.

        return new Split(titles, texts);
    }

    /** 按字数切块（兜底） */
    static Split chunk(String all) {
        List<String> titles = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        String s = all == null ? "" : all;
        int i = 0;
        int seq = 1;
        while (i < s.length()) {
            int end = Math.min(s.length(), i + CHARS_PER_CHAPTER);
            // 尽量切在换行处，别把句子劈开
            if (end < s.length()) {
                int nl = s.lastIndexOf('\n', end);
                if (nl > i + CHARS_PER_CHAPTER / 2) end = nl;
            }
            end = NovelCharacters.boundary(s, i, end);
            if (end == i) end = NovelCharacters.next(s, i);
            String piece = s.substring(i, end).trim();
            if (piece.length() > 0) {
                titles.add("第 " + seq + " 节");
                texts.add(piece);
                seq++;
            }
            i = end;
        }
        return new Split(titles, texts);
    }

    private static byte[] readAll(File f) throws IOException {
        long len = f.length();
        if (len > MAX_TEXT_BYTES) throw new IOException("文件超过单本上限");
        try (InputStream in = new FileInputStream(f)) {
            if (len > 0) {
                byte[] exact = new byte[(int) len];
                int off = 0, r;
                while (off < exact.length && (r = in.read(exact, off, exact.length - off)) > 0) {
                    off += r;
                }
                if (off == exact.length && in.read() < 0) return exact;
                // 文件长度变化时落回动态缓冲
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(exact.length + 8192);
                bos.write(exact, 0, off);
                byte[] buf = new byte[16384];
                while ((r = in.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                    if (bos.size() > MAX_TEXT_BYTES) throw new IOException("文件超过单本上限");
                }
                return bos.toByteArray();
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) {
                bos.write(buf, 0, r);
                if (bos.size() > MAX_TEXT_BYTES) throw new IOException("文件超过单本上限");
            }
            return bos.toByteArray();
        }
    }
}
