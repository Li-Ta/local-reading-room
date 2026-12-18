package com.rita.pdftool;

import java.io.*;
import java.util.*;
import java.util.concurrent.CancellationException;

import com.rita.pdftool.LibraryCheck.Entry;
import com.rita.pdftool.LibraryCheck.Result;

public class LibraryCheckTest {
    private static int assertions;
    private static void expect(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }
    private static final class Monitor implements LibraryCheck.Monitor {
        int polls;
        int cancelAt = Integer.MAX_VALUE;
        public boolean cancelled() { return ++polls > cancelAt; }
        public void progress(String text, int done, int total) {}
    }
    private static final class Source implements LibraryCheck.Source {
        byte[] data;
        int checks, reads;
        boolean changed, revoked;
        Source(byte[] data) { this.data = data; }
        public boolean unchanged() { return ++checks == 1 || !changed; }
        public InputStream open() throws IOException {
            if (revoked) throw new SecurityException();
            return new ByteArrayInputStream(data) {
                @Override public int read(byte[] buf, int off, int length) {
                    int n = super.read(buf, off, Math.min(length, 4096));
                    if (n > 0) reads += n;
                    return n;
                }
            };
        }
    }
    private static Entry entry(String id, String name, Source source) {
        return new Entry(id, name, id + "/" + name, 0, source.data.length, source);
    }
    private static void duplicates() {
        LibraryCheck check = new LibraryCheck(new Monitor());
        int size = 200000;
        Source a = new Source(new byte[size]), b = new Source(new byte[size]);
        Source diff = new Source(new byte[size]), other = new Source(new byte[size]);
        diff.data[size-1] = 1;
        other.data[0] = 1;
        Source changing = new Source(new byte[size]), denied = new Source(new byte[size]);
        changing.changed = denied.revoked = true;
        Source unique = new Source(new byte[456]);
        List<Entry> files = Arrays.asList(entry("a","a.pdf",a), entry("b","renamed.pdf",b),
                entry("a","alias.pdf",a), entry("c","A (1).pdf",diff), entry("d","d.pdf",other),
                entry("e","e.pdf",changing), entry("f","f.pdf",denied), entry("g","g.pdf",unique),
                new Entry("folder","folder","/folder",1,size,null),
                new Entry("doc","doc","/doc",3,-1,other), entry("empty","empty.pdf",new Source(new byte[0])));
        Result r = check.analyze(files,false);
        expect(r.duplicates.size() == 1 && r.duplicates.get(0).size() == 2,"only two equal streams");
        expect(r.duplicates.get(0).get(0).identity.equals("a") && r.duplicates.get(0).get(1).identity.equals("b"),"rename and alias");
        expect(r.redundant == size,"single extra copy");
        expect(r.similar.size() == 1 && r.similar.get(0).contains(files.get(3)), "similar name only");
        expect(r.issues.size() == 3,"empty, changing, revoked");
        expect(r.skippedFolders == 1 && r.skippedSize == 1, "folder and unknown excluded");
        expect(unique.reads == 0 && other.reads == 8192,"avoid unique body and reject different prefix");
        expect(a.reads == size + 8192 && diff.reads == size + 8192, "read complete candidates");
        r = check.analyze(Arrays.asList(entry("1","A.pdf",a),entry("2","a 副本.pdf",b),
                entry("3","a (2).pdf",b)), false);
        expect(r.similar.isEmpty() && r.redundant == size * 2, "exact group not counted as similar");
        Source shortRead = new Source(new byte[90]);
        r = check.analyze(Arrays.asList(new Entry("1","1","1",1,91,shortRead),
                new Entry("2","2","2",1,91,shortRead)), false);
        expect(r.duplicates.isEmpty() && r.issues.size() == 2,"short reads");
        r = check.analyze(Arrays.asList(entry("1","a.pdf",new Source("%PDF-1.7".getBytes())),
                entry("2","b.epub",new Source("broken".getBytes()))),true);
        expect(r.issues.size() == 1,"file headers");
        Monitor stop = new Monitor();
        stop.cancelAt = 28;
        try { new LibraryCheck(stop).analyze(files,false); throw new AssertionError("must abort"); }
        catch (CancellationException expected) { expect(stop.polls == 29,"cancel during stream"); }
    }

    private static String key(Entry file) { return file.name + " " + file.path; }
    private static int baseline(List<Entry> rows, String query) {
        String term = query.toLowerCase(Locale.ROOT);
        int n = 0;
        for (Entry row : rows) if (key(row).toLowerCase(Locale.ROOT).contains(term)) n++;
        return n;
    }
    private static void search() {
        List<Entry> rows = new ArrayList<>();
        for (int i=0;i<10000;i++) rows.add(new Entry(""+i, "第"+i+"卷.EPUB",
                "/Books/Series" + (i % 40) + "/第" + i + "卷.EPUB", i%4, i, null));
        long start = System.nanoTime();
        ResourceSearch<Entry> index = new ResourceSearch<>(rows, LibraryCheckTest::key, item -> item.kind);
        long prep = System.nanoTime() - start;
        expect(index.find(" series21/ ", 1).size() == 250, "path, case, trim");
        expect(index.find("第832卷",3).isEmpty(),"filter by section");
        expect(index.find("第91卷",-1).get(0) == rows.get(91), "matched object");
        expect(index.find("",-1).equals(rows), "stable order");
        String[] queries = {"BOOKS/Series38/", "卷.EPUB", "第731", "未找到", "第1卷", "Series30/"};
        for (String q : queries) expect(baseline(rows,q) == index.find(q,-1).size(),"same as baseline");
        long[] normal = new long[7], cached = new long[7];
        for (int rep=0;rep<7;rep++) {
            int oldCount = 0, count = 0;
            long time = System.nanoTime();
            for (int i=0;i<30;i++) oldCount += baseline(rows,queries[i%6]);
            normal[rep] = System.nanoTime() - time;
            time = System.nanoTime();
            for (int i=0;i<30;i++) count += index.find(queries[i%6],-1).size();
            cached[rep] = System.nanoTime() - time;
            expect(count == oldCount,"bench count");
        }
        Arrays.sort(normal); Arrays.sort(cached);
        System.out.printf(Locale.ROOT,"10000 rows, 30 queries, 7 rounds; setup %.2f ms; median normalize %.2f ms, indexed %.2f ms%n",
                prep/1e6, normal[3]/1e6, cached[3]/1e6);
    }
    public static void main(String[] args) {
        duplicates();
        search();
        System.out.println("LibraryCheckTest PASS: " + assertions);
    }
}
