package com.rita.pdftool;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Real EPUB containers, not a copy of the production parser. */
public final class EpubRegressionTest {
    private static int passed, failed;
    private static void check(boolean value, String label) {
        System.out.println((value ? "PASS " : "FAIL ") + label);
        if (value) passed++; else failed++;
    }
    private static Map<String, String> book(String eq, String first) {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles><rootfile full-path" + eq
                + "\"OPS/book.opf\"/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><metadata>"
                + "<dc:title>Regression</dc:title></metadata><manifest>"
                + "<item id" + eq + "\"one\" href" + eq + "\"" + first + "\" media-type=\"application/xhtml+xml\"/>"
                + "<item id=\"two\" href=\"two.xhtml\" media-type=\"application/xhtml+xml\"/>"
                + "<item id=\"font\" href=\"font.ttf\" media-type=\"font/ttf\"/>"
                + "</manifest><spine><itemref idref" + eq + "\"one\"/><itemref idref=\"two\"/></spine></package>");
        entries.put("OPS/" + first.replace("&amp;", "&"), "<html><body><p>First chapter.</p></body></html>");
        entries.put("OPS/two.xhtml", "<html><body><p>Second chapter.</p></body></html>");
        entries.put("OPS/font.ttf", "unused font bytes");
        return entries;
    }
    private static void encryption(Map<String,String> entries, String algorithm, String resource) {
        entries.put("META-INF/encryption.xml", "<encryption xmlns:enc=\"http://www.w3.org/2001/04/xmlenc#\">"
                + "<enc:EncryptedData><enc:EncryptionMethod Algorithm=\"" + algorithm + "\"/>"
                + "<enc:CipherData><enc:CipherReference URI=\"" + resource + "\"/>"
                + "</enc:CipherData></enc:EncryptedData></encryption>");
    }
    private static void run(File dir, String label, Map<String,String> entries, boolean shouldOpen) throws Exception {
        File file = new File(dir, label + ".epub");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("mimetype")); zip.write("application/epub+zip".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            for (Map.Entry<String,String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
        }
        NovelSource source = null;
        try {
            source = NovelSource.open(file, dir);
            check(shouldOpen && source.chapterCount() == 2 && source.text(0).contains("First chapter"), label);
            if (label.startsWith("nav-") || label.startsWith("ncx-")) {
                check("Named first".equals(source.title(0)) && "Named second".equals(source.title(1)), label + " titles");
            }
        } catch (IOException e) {
            check(!shouldOpen, label + " (" + e.getMessage() + ")");
        } finally { if (source != null) source.close(); }
    }
    public static void main(String[] args) throws Exception {
        File dir = args.length == 0 ? Files.createTempDirectory("epub-regression-").toFile()
                : new File(args[0], "epub-regression-" + UUID.randomUUID());
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create test directory");
        try {
            run(dir,"control",book("=","one.xhtml"),true);
            run(dir,"attribute-spaces",book("  =  ","one.xhtml"),true);
            run(dir,"attribute-tabs-newlines",book("\t\n=\n\t","one.xhtml"),true);
            run(dir,"path-with-space",book("=","chapter one.xhtml"),true);
            run(dir,"path-with-entity",book("=","one&amp;two.xhtml"),true);
            for (String href : new String[]{"A+B%20C.xhtml", "A%2BB%20C.xhtml"}) {
                Map<String,String> paths = book("=", href);
                paths.put("OPS/A+B C.xhtml", paths.remove("OPS/" + href));
                paths.put("OPS/A B C.xhtml", "<html><body>Wrong chapter.</body></html>");
                run(dir, "plus-and-space-" + passed, paths, true);
            }
            Map<String,String> b = book("=","one.xhtml");
            b.put("OPS/book.opf", b.get("OPS/book.opf").replace("<package ","<package xmlns:p=\"http://www.idpf.org/2007/opf\" ")
                    .replace("<manifest", "<p:manifest").replace("</manifest", "</p:manifest")
                    .replace("<spine", "<p:spine").replace("</spine", "</p:spine")
                    .replace("<item", "<p:item"));
            run(dir,"namespace-prefix",b,true);
            b=book("=","one.xhtml");
            b.put("OPS/book.opf", b.get("OPS/book.opf").replace("</manifest>",
                    "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/></manifest>"));
            b.put("OPS/nav.xhtml", "<!DOCTYPE html SYSTEM \"https://example.invalid/no-network.dtd\"><html><body><nav><a href  =  \"one.xhtml\"><span>Named first</span></a>"
                    + "<a href=\"two.xhtml\">Named second</a></nav></body></html>");
            run(dir,"nav-whitespace-inline-text",b,true);
            b=book("=","one.xhtml");
            b.put("OPS/book.opf", b.get("OPS/book.opf").replace("</manifest>",
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/></manifest>"));
            b.put("OPS/toc.ncx", "<ncx><navMap><navPoint><navLabel><text>Named first</text></navLabel><content src=\"one.xhtml\"/>"
                    + "<navPoint><navLabel><text>Named second</text></navLabel><content src  =  \"two.xhtml\"/></navPoint></navPoint></navMap></ncx>");
            run(dir,"ncx-nested-navigation",b,true);
            b=book("=","one.xhtml");
            b.put("OPS/book.opf", b.get("OPS/book.opf").replace("<metadata>","<metadata><!-- <item id=\"bad\"/> -->"));
            run(dir,"comments-not-elements",b,true);
            for (String algo : new String[]{"http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC"}) {
                b=book("=","one.xhtml"); encryption(b,algo,"OPS/font.ttf"); run(dir,"font-"+passed,b,true);
            }
            b=book("=","one.xhtml"); encryption(b,"http://www.w3.org/2001/04/xmlenc#aes128-cbc","OPS/one.xhtml"); run(dir,"encrypted-content",b,false);
            b=book("=","one.xhtml"); encryption(b,"http://www.idpf.org/2008/embedding","OPS/one.xhtml"); run(dir,"obfuscation-not-a-font",b,false);
            b=book("=","one.xhtml"); b.remove("OPS/two.xhtml"); run(dir,"missing-body",b,false);
            b=book("=","one.xhtml"); b.put("OPS/book.opf",b.get("OPS/book.opf").replace("idref=\"two\"","idref=\"absent\"")); run(dir,"missing-idref",b,false);
            b=book("=","one.xhtml"); b.put("OPS/book.opf","<!DOCTYPE package [<!ENTITY path SYSTEM \"file:///not-readable\">]>"+b.get("OPS/book.opf").replace("one.xhtml","&path;")); run(dir,"external-entity-rejected",b,false);
        } finally { File[] files=dir.listFiles(); if(files!=null) for(File f:files) f.delete(); dir.delete(); }
        System.out.println("EPUB regression passed="+passed+" failed="+failed);
        if(failed>0) throw new AssertionError("EPUB regressions: "+failed);
    }
}
