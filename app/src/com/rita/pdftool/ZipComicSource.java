package com.rita.pdftool;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ZIP / CBZ 容器。
 *
 * <p>两个必须处理的老包问题：
 * <ol>
 *   <li><b>文件名编码</b>：Windows 自带压缩、老 WinRAR 打出来的包不带 UTF-8 标志，
 *       名字是 GBK。按 UTF-8 读会得到 U+FFFD，排序与「第几话」识别全错。
 *       先用 UTF-8 打开，发现替换字符就换 GBK 重开一次。</li>
 *   <li><b>垃圾条目</b>：macOS 的 {@code __MACOSX/}、{@code .DS_Store}、{@code Thumbs.db}
 *       会被当成图片。过滤在 {@link ComicSource#isJunk}。</li>
 * </ol>
 */
final class ZipComicSource extends ComicSource {

    private final File file;
    private ZipFile zip;
    private final List<ZipEntry> entries = new ArrayList<>();
    private boolean gbk;

    ZipComicSource(File f) throws IOException {
        this.file = f;
        IOException first = null;
        boolean triedGbk = false;
        try {
            openWith(false);
            if (entries.isEmpty() || hasReplacementChars()) {
                close();
                triedGbk = true;
                openWith(true);
            }
        } catch (IOException e) {
            first = e;
        }
        if (first != null) {
            try { close(); } catch (Throwable ignored) { }
            // ⚠️ 老包回落的**第二条入口**（1.24.18）：
            //
            // 老包（Windows 自带压缩 / 老 WinRAR）的条目名是 GBK 字节 + 不置 UTF-8 标志位。
            // 两个平台在**打开阶段**就各炸一种：
            //
            //   · PC（JDK 17+）严格校验中央目录，直接拒收：
            //     `invalid CEN header (bad entry name)`；
            //   · Android（libcore）宽容解码，GBK 字节按 UTF-8 解出来全是 U+FFFD，
            //     于是**五个不同文件名解码成同一个**，抛
            //     `Duplicate entry name: ����.jpg`。
            //
            // 两种情况原来的回落都走不到：前者的证据在异常消息里（entries 拿不到，
            // hasReplacementChars() 永远看不到东西），后者的证据是「重名」——
            // 而正常包的重名根本不该发生。所以认这两个特征，直接换 GBK 重开一次。
            if (!triedGbk && looksLikeGbkEntryNames(first)) {
                try {
                    openWith(true);
                } catch (IOException e2) {
                    try { close(); } catch (Throwable ignored) { }
                    throw describe(e2);
                }
            } else {
                throw describe(first);
            }
        }
        if (entries.isEmpty()) {
            try { close(); } catch (Throwable ignored) { }
            throw new IOException("压缩包里没有可读图片");
        }
    }

    private static boolean isEncryptError(Throwable t) {
        String m = String.valueOf(t.getMessage()).toLowerCase(java.util.Locale.US);
        return m.contains("encrypt") || m.contains("password") || m.contains("加密");
    }

    /**
     * 打开阶段失败的异常，看起来像「老包的 GBK 条目名」吗。
     *
     * <p>两种平台各有各的炸法，都要认（见构造函数的注释）：
     * <ul>
     *   <li>PC（JDK 17+）：{@code invalid CEN header (bad entry name)} / bad entry name</li>
     *   <li>Android（libcore）：{@code Duplicate entry name: ...} —— GBK 字节按 UTF-8
     *       解出 U+FFFD 后，多个不同名字塌成同一个，于是被当成重名</li>
     * </ul>
     *
     * <p>⚠️ 重名也可能来自真的坏包。这里只是「值得用 GBK 再试一次」的判据，
     * 不是结论 —— 重试失败时由 {@link #describe} 给出可读文案。
     *
     * <p>可见性是**包内**而不是 private，唯一的理由是可测：Android 那条
     * 「重名」分支在 PC 的 JDK {@code ZipFile} 上**根本不会发生**——实测
     * 真重名包在 JDK 上照样打开、两条 {@code a.jpg} 都在（见 ComicSourceTest 的 6d）。
     * 也就是说这条分支只能靠对着判据函数断言来守，PC 侧复现不出触发条件。
     */
    static boolean looksLikeGbkEntryNames(Throwable t) {
        // 加密是**另一件事**，跟条目名编码无关：重试一次必然是同一个错，
        // 白开一次包；而且「invalid CEN header (encrypted entry)」本身就含
        // 「invalid CEN header」，不先排掉就会被当成 GBK 包。
        // （1.24.18 写测试时实测踩到，见 ComicSourceTest 的 6d 反例。）
        if (isEncryptError(t)) return false;
        String m = String.valueOf(t.getMessage()).toLowerCase(java.util.Locale.US);
        return m.contains("bad entry name")
                || m.contains("duplicate entry name")
                || m.contains("invalid cen header");
    }

    /**
     * 把底层异常换成用户能看懂的一句。
     *
     * <p>{@code ZipFile} 在解析中央目录时就拒收加密条目，抛的是
     * 「invalid CEN header (encrypted entry)」这种英文底层消息，直接甩给用户没有意义。
     *
     * <p>包内可见（不是 private）的唯一理由是可测，见 {@link #looksLikeGbkEntryNames}。
     */
    static IOException describe(IOException e) {
        if (isEncryptError(e)) return new IOException("加密的 ZIP 暂不支持");
        String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.US);
        if (looksLikeGbkEntryNames(e)) {
            // 连 GBK 都解不开：多半是包名编码不是 CP936（如 Big5 / Shift-JIS）
            return new IOException("压缩包里的文件名编码无法识别（可能是繁体或日文编码）");
        }
        if (m.contains("end header") || m.contains("central directory")) {
            return new IOException("ZIP 文件不完整（缺少目录区，可能没下载完或被截断）");
        }
        return e;
    }

    private void openWith(boolean useGbk) throws IOException {
        gbk = useGbk;
        if (useGbk) {
            zip = new ZipFile(file, Charset.forName("GBK"));
        } else {
            zip = new ZipFile(file);
        }
        entries.clear();
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String n = e.getName();
            if (isJunk(n) || !isImageName(n)) continue;
            entries.add(e);
        }
        Collections.sort(entries, new java.util.Comparator<ZipEntry>() {
            @Override public int compare(ZipEntry a, ZipEntry b) {
                return Util.naturalCompare(a.getName(), b.getName());
            }
        });
    }

    /** UTF-8 解错时会出现替换字符；这是判断「该换 GBK 重开」最直接的证据。 */
    private boolean hasReplacementChars() {
        for (ZipEntry e : entries) {
            if (e.getName().indexOf('\uFFFD') >= 0) return true;
        }
        return false;
    }

    @Override int count() { return entries.size(); }

    @Override String name(int i) { return entries.get(i).getName(); }

    @Override long length(int i) { return entries.get(i).getSize(); }

    @Override InputStream open(int i) throws IOException {
        if (zip == null) throw new IOException("压缩包已关闭");
        InputStream in = zip.getInputStream(entries.get(i));
        if (in == null) throw new IOException("条目读取失败");
        return buffered(in);
    }

    @Override String kind() { return gbk ? "zip(gbk)" : "zip"; }

    @Override public void close() throws IOException {
        if (zip != null) {
            try { zip.close(); } catch (Throwable ignored) { }
            zip = null;
        }
    }
}
