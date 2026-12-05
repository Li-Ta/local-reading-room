package com.rita.pdftool;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;

/**
 * 小说文本源抽象：把一个 txt / epub 暴露成「章节 + 纯文本」。
 *
 * <p>与 {@link ComicSource} 同一套思路：<b>只读取与解析，不碰任何 Android API</b>，
 * 所以 {@link TxtNovelSource} / {@link EpubNovelSource} 能在普通 JVM 上用
 * {@code javac}/{@code java} 直接跑（见 {@code tools/novel_test}）。
 *
 * <p>线程约定也照抄现有规矩（{@link PdfEngine} / {@link ComicSource}）：
 * 实例只在 {@code novel-load} 线程创建、使用、关闭，主线程只拿结果快照。
 *
 * <h3>为什么章节就是「页」</h3>
 * 阅读器要把位置存进 {@link Prefs#setProgress}，而它的语义是
 * 「第 page 页 / 共 total 页 / 页内比例 ratio」。把一章当成一页之后，
 * 进度、已读、打开时间、阅读时长全部复用既有体系，一个键都不用新造。
 */
abstract class NovelSource {

    /** 支持的文本扩展名（小写，带点）。**只认主人确认过的两种**。 */
    static final String[] NOVEL_EXT = {".txt", ".epub"};

    /** 单本 txt 读入上限：超过直接报错，避免把几百 MB 的日志当小说读进来。 */
    static final int MAX_TEXT_BYTES = 32 * 1024 * 1024;

    /** 章节标题 */
    abstract String title(int chapter);

    /** 章节正文（已去标签、已归一换行），失败返回空串 */
    abstract String text(int chapter);

    /** 插图锚定在旧版正文的字符坐标上，不插入会改变存档偏移的占位字符。 */
    static final class Illustration {
        final int offset;
        final String path;
        Illustration(int offset, String path) { this.offset = offset; this.path = path; }
    }

    java.util.List<Illustration> illustrations(int chapter) { return java.util.Collections.emptyList(); }

    /** 仅由后台解码线程调用。读不到时返回 null。 */
    byte[] readIllustration(String path) { return null; }

    abstract int chapterCount();

    /** 容器类型，报错文案用："txt" / "epub" */
    abstract String kind();

    abstract void close();

    /** 这本书的整体标题（文件名去掉扩展名，epub 优先用 OPF 里的 title） */
    abstract String bookTitle();

    // ============================================================
    //  扩展名与魔数
    // ============================================================

    /**
     * 是不是小说扩展名。
     *
     * <p>⚠️ 这里**特意不调 {@code Util.isNovelName}**：本层要与
     * {@link ComicSource} 一样做到「零 Android 依赖」，才能在 PC 上用普通
     * {@code javac/java} 直接测（{@code Util} 引了 {@code android.*}，
     * 带进来就必须挂 android.jar）。{@code Util} 那边反过来调这一个。
     */
    static boolean isNovelName(String name) {
        if (name == null) return false;
        String s = name.toLowerCase(java.util.Locale.US);
        for (String e : NOVEL_EXT) if (s.endsWith(e)) return true;
        return false;
    }

    /**
     * 按扩展名 + 魔数打开。扩展名只用来给报错文案，分派看内容。
     *
     * <p>⚠️ 不按后缀硬分派的原因与漫画那边一致：真实素材里 rename 过的文件很常见。
     * 但小说这边有一条例外——<b>txt 没有可靠的魔数</b>（任何字节都可能是文本），
     * 所以 {@code .txt} 只能靠后缀认，这是格式本身的限制，不是偷懒。
     */
    static NovelSource open(File f, File tmpDir) throws IOException {
        return open(f, tmpDir, TxtNovelSource.Encoding.AUTO);
    }

    static NovelSource open(File f, File tmpDir, TxtNovelSource.Encoding encoding) throws IOException {
        if (f == null || !f.isFile()) throw new IOException("文件不存在");
        if (encoding != TxtNovelSource.Encoding.AUTO && isTxt(f.getName()))
            return new TxtNovelSource(f, encoding);
        byte[] h = readHead(f, 8);
        // epub 本质是 zip：PK\003\004 等
        if (h.length >= 4 && h[0] == 'P' && h[1] == 'K'
                && (h[2] == 3 || h[2] == 5 || h[2] == 7)
                && (h[3] == 4 || h[3] == 6 || h[3] == 8)) {
            return new EpubNovelSource(f, tmpDir);
        }
        String lower = f.getName().toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".txt")) return new TxtNovelSource(f);
        // 后缀是 epub 但魔数不对：这种文件通常是下载中断的半截包
        if (lower.endsWith(".epub")) {
            throw new IOException("这个 epub 文件不完整或已损坏（不是有效的压缩包）");
        }
        throw new IOException("不是可识别的小说格式");
    }

    /** 只看前 n 字节 */
    static byte[] readHead(File f, int n) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[n];
            int got = 0;
            while (got < n) {
                int r = in.read(b, got, n - got);
                if (r <= 0) break;
                got += r;
            }
            if (got == n) return b;
            byte[] out = new byte[got];
            System.arraycopy(b, 0, out, 0, got);
            return out;
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    // ============================================================
    //  编码探测
    // ============================================================

    /**
     * 猜一个纯文本文件的编码。
     *
     * <h3>为什么必须猜</h3>
     * 中文 txt 里 GBK/GB18030 存量极大（Windows 记事本默认就是 ANSI/GBK），
     * 按 UTF-8 硬读会整本乱码。而乱码和「文件本来就长这样」在界面上
     * 无法区分，用户只会说「你这个阅读器坏了」。
     *
     * <h3>判定顺序（先强后弱）</h3>
     * <ol>
     *   <li><b>BOM</b>：有就一票确定（UTF-8 / UTF-16LE / UTF-16BE）；</li>
     *   <li><b>严格 UTF-8 解码</b>：整段能过就是 UTF-8。UTF-8 的多字节结构
     *       约束强，GBK 中文几乎不可能碰巧通过；</li>
     *   <li><b>回落 GB18030</b>：它是 GBK 的超集且能完整编码 Unicode，
     *       比 GBK 更安全（GBK 有少量字符解不出来）。</li>
     * </ol>
     *
     * <p>⚠️ 反过来「先试 GBK」是错的：几乎所有 GBK 字节序列都合法，
     * 拿 UTF-8 文件去试 GBK 不会报错，只会得到一堆乱码——探测必须靠
     * <b>严格解码是否抛异常</b>，而不是「能不能解」。
     */
    static Charset detectCharset(byte[] data, int len) {
        if (len >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB
                && (data[2] & 0xFF) == 0xBF) {
            return Charset.forName("UTF-8");
        }
        if (len >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            return Charset.forName("UTF-16LE");
        }
        if (len >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            return Charset.forName("UTF-16BE");
        }
        // BOM-less UTF-16 with ASCII structure (headings / line breaks). Require a strong zero-byte pattern.
        int even = 0, odd = 0, pairs = Math.min(len / 2, 4096);
        for (int i = 0; i < pairs; i++) {
            if (data[2 * i] == 0) even++;
            if (data[2 * i + 1] == 0) odd++;
        }
        if (pairs >= 4 && len % 2 == 0) {
            if (odd >= 3 && odd * 10 >= pairs && odd > 4 * even) return Charset.forName("UTF-16LE");
            if (even >= 3 && even * 10 >= pairs && even > 4 * odd) return Charset.forName("UTF-16BE");
        }
        if (isValidUtf8(data, len)) return Charset.forName("UTF-8");
        return Charset.forName("GB18030");
    }

    /**
     * 严格判断这段字节是不是合法 UTF-8。
     * 用固定 16 KB CharBuffer 流式校验，避免对 32 MB 文件分配 64 MB 临时 CharBuffer。
     */
    static boolean isValidUtf8(byte[] data, int len) {
        try {
            java.nio.charset.CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(data, 0, len);
            java.nio.CharBuffer scratch = java.nio.CharBuffer.allocate(Math.min(Math.max(len, 64), 16384));
            while (true) {
                scratch.clear();
                java.nio.charset.CoderResult cr = dec.decode(in, scratch, true);
                if (cr.isError()) return false;
                if (cr.isUnderflow()) break;
            }
            scratch.clear();
            java.nio.charset.CoderResult fl = dec.flush(scratch);
            return !fl.isError();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 去掉 BOM 后的有效起点 */
    static boolean isTxt(String path) {
        return path != null && path.toLowerCase(java.util.Locale.ROOT).endsWith(".txt");
    }

    static int skipBom(byte[] d, int len, Charset cs) {
        String n = cs.name();
        if ("UTF-8".equals(n) && len >= 3 && (d[0] & 0xFF) == 0xEF
                && (d[1] & 0xFF) == 0xBB && (d[2] & 0xFF) == 0xBF) return 3;
        if (len >= 2 && (("UTF-16LE".equals(n) && (d[0] & 255) == 255 && (d[1] & 255) == 254)
                || ("UTF-16BE".equals(n) && (d[0] & 255) == 254 && (d[1] & 255) == 255))) return 2;
        return 0;
    }

    // ============================================================
    //  文本归一
    // ============================================================

    /**
     * 全文换行归一：CRLF / CR / LF 统一成 {@code \n}。
     *
     * <p>⚠️ 必须做：Windows 记事本存的是 CRLF，如果不归一，
     * 分段时「空行」会被 {@code \r} 干扰（{@code "\r\n\r\n"} 判成非空行），
     * 整本变成一大段；而阅读器按段缩进排版，一大段 = 几千字挤成一块。
     */
    static String normalizeNewlines(String s) {
        if (s == null) return "";
        if (s.indexOf('\r') < 0) return s;
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }
}