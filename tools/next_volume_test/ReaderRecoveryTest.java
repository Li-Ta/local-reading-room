package com.rita.pdftool;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;

public final class ReaderRecoveryTest {
    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        check(ReaderProgress.value(0, 0f, 1, false) == 0, "single page");
        for (int total : new int[]{2, 3, 5, 100, 1001}) {
            check(ReaderProgress.value(total - 1, 0f, total, false) == 1000, "last page");
            for (int page = 0; page < total; ++page) {
                int value = ReaderProgress.value(page, 0f, total, false);
                check(ReaderProgress.page(value, total) == page, "slider round trip");
            }
        }
        check(ReaderProgress.value(1, .5f, 3, true) == 500, "vertical fractional page");
        check(LocalDocuments.comicMime("application/vnd.comicbook+zip"), "CBZ without extension");
        check(LocalDocuments.comicMime("application/zip; charset=UTF-8"), "ZIP parameters");
        check(!LocalDocuments.comicMime("application/epub+zip"), "EPUB belongs to novels");
        for (int operation = 0; operation < 3; ++operation) {
            int fail = operation;
            String message = BackupFormat.writeResult(() -> new java.io.OutputStream() {
                public void write(int value) throws java.io.IOException { if (fail == 0) throw new java.io.IOException(); }
                public void flush() throws java.io.IOException { if (fail == 1) throw new java.io.IOException(); }
                public void close() throws java.io.IOException { if (fail == 2) throw new java.io.IOException(); }
            }, "书架");
            check(message.startsWith("导出失败") && !message.contains("null"), "message-less error " + operation);
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        check(BackupFormat.writeResult(() -> bytes, "书架").equals("备份已导出")
                && bytes.toString("UTF-8").equals("书架"), "successful backup");
        File cache = Files.createTempDirectory("reader-order").toFile();
        File root = new File(cache, "pdf-order");
        String dir = new File(cache, "书架").getAbsolutePath();
        ArrayList<String> paths = new ArrayList<>();
        for (int i = 0; i < 10000; i++) {
            paths.add(new File(dir, "关于目录恢复的第" + i + "卷（长路径、中文及空格） A+B.pdf").getAbsolutePath());
        }
        try {
            String key = ReadOrderStore.save(cache, dir, paths);
            check(key != null && key.length() == 36, "bounded activity state");
            check(paths.equals(ReadOrderStore.load(cache, dir, key)), "restore ten thousand entries in order");
            check(ReadOrderStore.load(cache, dir + "2", key) == null, "wrong directory");
            check(ReadOrderStore.load(cache, dir, "../" + key) == null, "invalid key");
            File entry = new File(root, key);
            Files.write(entry.toPath(), new byte[]{0, 10, 1});
            check(ReadOrderStore.load(cache, dir, key) == null, "damaged cache");
            Files.delete(entry.toPath());
            check(ReadOrderStore.load(cache, dir, key) == null, "evicted cache");
        } finally {
            File[] entries = root.listFiles();
            if (entries != null) for (File entry : entries) Files.deleteIfExists(entry.toPath());
            Files.deleteIfExists(root.toPath());
            Files.deleteIfExists(cache.toPath());
        }
        System.out.println("ReaderRecoveryTest OK (slider, comic MIME, 10000 paths)");
    }
}
