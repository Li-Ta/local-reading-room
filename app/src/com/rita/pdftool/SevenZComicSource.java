package com.rita.pdftool;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 7z / CB7 容器（Apache Commons Compress，纯 Java）。
 *
 * <p>只支持**未加密**的 7z。通过 {@code RandomAccessFile.getChannel()} 打开，
 * 绕过 {@code new SevenZFile(File)} 内部对 API 26 {@code File.toPath()} 的调用，
 * 保证 minSdk 24（Android 7.x）可用。
 */
final class SevenZComicSource extends ComicSource {

    private final SevenZFile z;
    private final List<SevenZArchiveEntry> entries = new ArrayList<>();

    SevenZComicSource(File f) throws IOException {
        SevenZFile open = null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            FileChannel ch = raf.getChannel();
            open = new SevenZFile(ch, f.getName());
            raf = null; // 交由 SevenZFile.close() 关闭通道
            SevenZArchiveEntry e;
            while ((e = open.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (isJunk(n) || !isImageName(n)) continue;
                entries.add(e);
            }
        } catch (IOException ioe) {
            if (open != null) { try { open.close(); } catch (Throwable ignored) { } }
            if (raf != null) { try { raf.close(); } catch (Throwable ignored) { } }
            String msg = String.valueOf(ioe.getMessage());
            if (msg.toLowerCase(java.util.Locale.US).contains("encrypt")
                    || msg.contains("password")) {
                throw new IOException("加密的 7z 暂不支持");
            }
            throw new IOException("7z 解析失败：" + msg);
        } catch (Throwable t) {
            if (open != null) { try { open.close(); } catch (Throwable ignored) { } }
            if (raf != null) { try { raf.close(); } catch (Throwable ignored) { } }
            throw new IOException("7z 解析失败：" + t);
        }
        if (entries.isEmpty()) {
            try { open.close(); } catch (Throwable ignored) { }
            throw new IOException("压缩包里没有可读图片");
        }
        Collections.sort(entries, new java.util.Comparator<SevenZArchiveEntry>() {
            @Override public int compare(SevenZArchiveEntry a, SevenZArchiveEntry b) {
                return Util.naturalCompare(a.getName(), b.getName());
            }
        });
        // 加密探测：排序后再用已打开的 SevenZFile 试读首图条目 1 字节，
        // 固实包顺手预热首图所在块，避免无序定位浪费解压
        try {
            probeEncrypted(open, entries.get(0));
        } catch (IOException enc) {
            try { open.close(); } catch (Throwable ignored) { }
            throw enc;
        }
        this.z = open;
    }

    /** 试读 1 字节，命中密码保护就抛「加密的 7z 暂不支持」。 */
    private static void probeEncrypted(SevenZFile zf, SevenZArchiveEntry first) throws IOException {
        InputStream in = null;
        try {
            in = zf.getInputStream(first);
            if (in != null) {
                in.read();
            }
        } catch (IOException ioe) {
            String m = String.valueOf(ioe.getMessage()).toLowerCase(java.util.Locale.US);
            if (m.contains("password") || m.contains("encrypt")) {
                throw new IOException("加密的 7z 暂不支持");
            }
            // 其它错误交给正式索引阶段，别在这里误判
        } catch (Throwable ignored) {
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) { } }
        }
    }

    @Override int count() { return entries.size(); }

    @Override String name(int i) { return entries.get(i).getName(); }

    @Override long length(int i) { return entries.get(i).getSize(); }

    @Override InputStream open(int i) throws IOException {
        InputStream in;
        try {
            in = z.getInputStream(entries.get(i));
        } catch (IOException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.US);
            if (m.contains("password") || m.contains("encrypt")) {
                throw new IOException("加密的 7z 暂不支持");
            }
            throw e;
        }
        if (in == null) throw new IOException("条目读取失败");
        return buffered(in);
    }

    @Override String kind() { return "7z"; }

    @Override public void close() throws IOException {
        try { z.close(); } catch (Throwable ignored) { }
    }
}
