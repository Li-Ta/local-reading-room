package com.rita.pdftool;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class ReaderExtrasTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("PASS " + what);
    }

    public static void main(String[] args) throws Exception {
        String sample = "第一章 林間小路\n第二行，小鳥飛過。";
        Path file = Files.createTempFile("reader-encoding-", ".txt");
        try {
            for (TxtNovelSource.Encoding e : TxtNovelSource.Encoding.values()) {
                Charset cs = e.charset == null ? StandardCharsets.UTF_8 : Charset.forName(e.charset);
                Files.write(file, sample.getBytes(cs));
                check(sample.equals(TxtNovelSource.preview(file.toFile(), e)), "preview " + e.name());
                NovelSource opened = NovelSource.open(file.toFile(), file.getParent().toFile(), e);
                try {
                    check(opened.text(0).contains("小鳥飛過"), "open " + e.name());
                } finally { opened.close(); }
            }
            String emoji = "𠮷";
            byte[] raw = ("\uFEFF" + emoji).getBytes(StandardCharsets.UTF_16LE);
            check(emoji.equals(TxtNovelSource.decode(raw, raw.length, TxtNovelSource.Encoding.LE, true)), "UTF-16LE BOM");
            raw = ("測" + emoji).getBytes(StandardCharsets.UTF_8);
            check("測".equals(TxtNovelSource.decode(raw, raw.length - 1, TxtNovelSource.Encoding.UTF8, false)), "sample tail not malformed");
            try {
                TxtNovelSource.decode(raw, raw.length - 1, TxtNovelSource.Encoding.UTF8, true);
                throw new AssertionError("malformed full input accepted");
            } catch (java.io.IOException expected) { check(true, "wrong encoding fails"); }
            check(TxtNovelSource.Encoding.fromKey("UTF8") == TxtNovelSource.Encoding.UTF8, "stored known encoding");
            check(TxtNovelSource.Encoding.fromKey("invalid") == TxtNovelSource.Encoding.AUTO, "unknown override falls back to auto");
        } finally { Files.deleteIfExists(file); }
    }
}
