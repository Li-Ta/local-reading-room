package com.rita.pdftool;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * RAR / CBR 容器（原生 UnRAR 7.1.6，RAR4 + RAR5）。
 *
 * <p>1.15.2 起换成原生库。之前的 junrar 只到 RAR4，而现代 WinRAR 默认打 RAR5，
 * 等于「RAR 支持」名存实亡。
 *
 * <p>解压走临时文件：UnRAR 的 C 接口是按「当前头」流式解压，没有随机读的流；
 * 每页解到 {@code cache/rar_tmp_*}，读完即删。同一本书一个目录，close 时清空。
 *
 * <p>线程约定与其它容器一致：只在 pdf-render 线程使用。
 */
final class RarComicSource extends ComicSource {

    private static final long MAX_EXTRACT_BYTES = 128L * 1024 * 1024;

    private final long handle;
    private final List<String> names;
    private final long[] sizes;
    /** 排序后的下标 -> 归档内下标 */
    private final int[] order;
    private final File tmpDir;
    private boolean closed;

    RarComicSource(File f, File cacheDir) throws IOException {
        if (!UnrarBridge.available()) {
            throw new IOException("RAR 支持库未加载（libunrar_jni.so 缺失）");
        }
        long h = UnrarBridge.nativeOpen(f.getAbsolutePath());
        if (h == 0) {
            throw new IOException("RAR 解析失败：" + safeErr());
        }
        boolean ok = false;
        try {
            this.handle = h;
            int n = UnrarBridge.nativeCount(h);
            names = new ArrayList<>(Math.max(0, n));
            sizes = new long[Math.max(0, n)];
            for (int i = 0; i < n; i++) {
                String nm = UnrarBridge.nativeName(h, i);
                names.add(nm == null ? "" : nm);
                sizes[i] = UnrarBridge.nativeSize(h, i);
            }
            if (UnrarBridge.nativeEncrypted(h)) {
                throw new IOException("加密的 RAR 暂不支持");
            }
            List<Integer> keep = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String nm = names.get(i);
                if (isJunk(nm) || !isImageName(nm)) continue;
                keep.add(i);
            }
            Collections.sort(keep, new Comparator<Integer>() {
                @Override public int compare(Integer a, Integer b) {
                    return Util.naturalCompare(names.get(a), names.get(b));
                }
            });
            if (keep.isEmpty()) {
                throw new IOException("压缩包里没有可读图片");
            }
            order = new int[keep.size()];
            for (int i = 0; i < order.length; i++) order[i] = keep.get(i);

            File dir = null;
            if (cacheDir != null) {
                dir = new File(cacheDir, "rar_tmp_" + Long.toHexString(System.nanoTime()));
                dir.mkdirs();
            }
            tmpDir = dir;
            ok = true;
        } finally {
            if (!ok) {
                closed = true;
                try { UnrarBridge.nativeClose(h); } catch (Throwable ignored) { }
            }
        }
    }

    private static String safeErr() {
        try {
            String e = UnrarBridge.nativeError();
            return e == null ? "unknown" : e;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    @Override int count() { return order.length; }

    @Override String name(int i) { return names.get(order[i]); }

    @Override long length(int i) { return sizes[order[i]]; }

    @Override InputStream open(int i) throws IOException {
        if (closed) throw new IOException("RAR 已关闭");
        if (tmpDir == null) throw new IOException("缺少缓存目录，无法解压 RAR");
        if (sizes[order[i]] > MAX_EXTRACT_BYTES) {
            throw new IOException("RAR 图片条目超过安全上限");
        }
        File out = new File(tmpDir, "e" + i + ".bin");
        int rc = UnrarBridge.nativeExtract(handle, order[i], out.getAbsolutePath());
        if (rc != 0) {
            // 22 = ERAR_MISSING_PASSWORD, 24 = ERAR_BAD_PASSWORD
            try { out.delete(); } catch (Throwable ignored) { }
            if (rc == 22 || rc == 24) throw new IOException("加密的 RAR 暂不支持");
            throw new IOException("RAR 解压失败 code=" + rc);
        }
        return buffered(new TempStream(out));
    }

    @Override String kind() { return "rar"; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { UnrarBridge.nativeClose(handle); } catch (Throwable ignored) { }
        if (tmpDir != null) {
            File[] fs = tmpDir.listFiles();
            if (fs != null) {
                for (File f : fs) { try { f.delete(); } catch (Throwable ignored) { } }
            }
            try { tmpDir.delete(); } catch (Throwable ignored) { }
        }
    }

    /** 读完就把解压出来的临时文件删掉。 */
    private static final class TempStream extends FileInputStream {
        private final File file;
        TempStream(File f) throws IOException {
            super(f);
            this.file = f;
        }
        @Override public void close() throws IOException {
            try {
                super.close();
            } finally {
                try { file.delete(); } catch (Throwable ignored) { }
            }
        }
    }
}
