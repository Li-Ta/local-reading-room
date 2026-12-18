package com.rita.pdftool;

import java.io.*;
import java.nio.file.Files;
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

    private static final class LocalCopy implements LibraryCheck.LocalFile {
        final File file;
        final Entry entry;
        boolean deny;
        LocalCopy(File dir, String name, byte[] data) throws IOException {
            file = new File(dir, name);
            Files.write(file.toPath(), data);
            entry = new Entry(file.getPath(), name, file.getPath(), 0, data.length, this);
        }
        public InputStream open() throws IOException { return new FileInputStream(file); }
        // Ignore timestamps to simulate replacements that metadata alone would miss.
        public boolean unchanged() { return file.isFile() && file.length() == entry.bytes; }
        public void deleteFile() throws IOException {
            if (deny) throw new SecurityException();
            Files.delete(file.toPath());
        }
    }

    private static void removal() throws IOException {
        File dir = Files.createTempDirectory("duplicate-copies").toFile();
        try {
            byte[] data = new byte[180000], different = data.clone();
            different[different.length - 1] = 7;
            LocalCopy a = new LocalCopy(dir, "book.pdf", data);
            LocalCopy b = new LocalCopy(dir, "book 副本.pdf", data);
            LocalCopy c = new LocalCopy(dir, "book (2).pdf", data);
            LocalCopy similar = new LocalCopy(dir, "book (3).pdf", different);
            Monitor monitor = new Monitor();
            Result result = new LibraryCheck(monitor).analyze(
                    Arrays.asList(a.entry, b.entry, c.entry, similar.entry), false);
            List<Entry> group = result.duplicates.get(0);
            expect(DuplicateRemoval.forFile(result, result.similar.get(0), similar.entry) == null,
                    "a similar name never authorizes removal");
            expect(DuplicateRemoval.forFile(result, result.similar.get(0), a.entry) == null,
                    "a mixed similar-name group cannot authorize an exact pair either");
            expect(DuplicateRemoval.forFile(result, Collections.singletonList(b.entry), b.entry) == null,
                    "no keeper");
            Entry doc = entry("doc", "readonly.pdf", new Source(data));
            Result documents = new LibraryCheck(monitor).analyze(Arrays.asList(a.entry, doc), false);
            expect(DuplicateRemoval.forFile(documents, documents.duplicates.get(0), doc) == null
                    && DuplicateRemoval.forFile(documents, documents.duplicates.get(0), a.entry) == null,
                    "do not delete via a read-only provider or count an alias as a local keeper");

            Files.write(b.file.toPath(), different);
            expect(DuplicateRemoval.forFile(result, group, b.entry).execute(monitor)
                    == DuplicateRemoval.Outcome.CHANGED, "changed tail on selected copy");
            Files.write(a.file.toPath(), different);
            expect(DuplicateRemoval.forFile(result, group, b.entry).execute(monitor)
                    == DuplicateRemoval.Outcome.CHANGED, "both still match each other but not the scan");
            Files.write(a.file.toPath(), data);
            Files.write(b.file.toPath(), data);
            b.deny = true;
            expect(DuplicateRemoval.forFile(result, group, b.entry).execute(monitor)
                    == DuplicateRemoval.Outcome.DENIED && b.file.exists(), "permission denied");
            b.deny = false;
            DuplicateRemoval cancelled = DuplicateRemoval.forFile(result, group, b.entry);
            expect(cancelled.cancel(), "cancel before commit");
            try { cancelled.execute(monitor); throw new AssertionError("cancelled deletion"); }
            catch (CancellationException expected) { expect(b.file.exists(), "cancel protects file"); }

            DuplicateRemoval request = DuplicateRemoval.forFile(result, group, b.entry);
            expect(request.keep == a.entry && request.execute(monitor) == DuplicateRemoval.Outcome.DELETED,
                    "confirmed keeper");
            expect(!b.file.exists() && a.file.isFile() && c.file.isFile() && similar.file.isFile(),
                    "only selected path was removed");
            result.forget(Collections.singleton(b.entry));
            expect(result.redundant == data.length && group.size() == 2
                    && !result.similar.get(0).contains(b.entry), "remaining copies and similar list");
            Files.delete(a.file.toPath());
            expect(DuplicateRemoval.forFile(result, group, c.entry).execute(monitor)
                    == DuplicateRemoval.Outcome.CHANGED && c.file.exists(), "never remove last copy");
            result.forget(Collections.singleton(a.entry));
            expect(result.duplicates.isEmpty() && result.redundant == 0 && result.digests.isEmpty()
                    && result.similar.get(0).contains(similar.entry), "dissolve singleton group");
        } finally {
            for (File file : Objects.requireNonNull(dir.listFiles())) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
    }

    private static void batch() throws IOException {
        File dir = Files.createTempDirectory("duplicate-batch").toFile();
        try {
            Monitor monitor = new Monitor();
            byte[] data = new byte[180000];
            LocalCopy a = new LocalCopy(dir, "Book.pdf", data);
            LocalCopy b = new LocalCopy(dir, "Book (1).pdf", data);
            LocalCopy c = new LocalCopy(dir, "Book (2).pdf", data);
            b.entry.favorite = true;
            b.entry.unread = c.entry.unread = true;
            data[data.length - 1] = 7;
            LocalCopy similar = new LocalCopy(dir, "Book (3).pdf", data);
            LocalCopy d = new LocalCopy(dir, "Movie.mp4", new byte[100]);
            LocalCopy e = new LocalCopy(dir, "Movie copy.mp4", new byte[100]);
            d.entry.unread = true;
            LocalCopy f = new LocalCopy(dir, "Story.txt", new byte[50]);
            LocalCopy g = new LocalCopy(dir, "Story 副本.txt", new byte[50]);
            LocalCopy h = new LocalCopy(dir, "Local.mp4", new byte[40]);
            Entry doc = entry("doc", "readonly.mp4", new Source(new byte[40]));
            Result result = new LibraryCheck(monitor).analyze(Arrays.asList(a.entry, b.entry, c.entry,
                    similar.entry, d.entry, e.entry, g.entry, f.entry, h.entry, doc), false);
            DuplicateBatch batch = new DuplicateBatch(result);
            expect(batch.groups.size() == 3 && batch.skipped == 1, "exclude read-only group");
            expect(batch.groups.get(0).keep == b.entry, "favorite outranks opened original");
            expect(batch.groups.get(1).keep == e.entry, "opened outranks shorter name");
            expect(batch.groups.get(2).keep == f.entry, "shorter name breaks ties");
            expect(batch.prepare().count() == 4, "all eligible groups selected by default");
            for (DuplicateBatch.Group group : batch.groups) group.selected = false;
            expect(batch.prepare().count() == 0, "deselect all");
            batch.groups.get(0).selected = batch.groups.get(1).selected = true;
            batch.groups.get(1).keep = d.entry;
            DuplicateBatch.Job job = batch.prepare();
            expect(job.count() == 3 && job.groupCount == 2 && job.bytes == 360100
                    && job.withRecords == 2, "preview counts selected groups, bytes and records");
            batch.groups.get(1).keep = e.entry;
            job.execute(monitor, () -> true);
            expect(job.done() == 3 && job.removed.size() == 3 && job.deletedBytes == job.bytes,
                    "delete only confirmed selection");
            expect(b.file.exists() && !a.file.exists() && !c.file.exists(), "one favorite left in group of three");
            expect(d.file.exists() && !e.file.exists(), "manual keeper frozen at confirmation");
            expect(similar.file.exists() && f.file.exists() && g.file.exists() && h.file.exists(),
                    "similar, skipped and read-only group untouched");
            result.forget(job.removed);
            expect(result.redundant == 90 && result.duplicates.size() == 2 && result.digests.size() == 4,
                    "aggregate refreshed once for whole batch");
            expect(result.similar.size() == 1 && result.similar.get(0).size() == 2
                    && result.similar.get(0).contains(similar.entry), "similar list reflects surviving paths");
        } finally {
            for (File file : Objects.requireNonNull(dir.listFiles())) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
    }

    private static void partialBatch() throws IOException {
        File dir = Files.createTempDirectory("partial-batch").toFile();
        try {
            Monitor monitor = new Monitor();
            byte[] data = new byte[200000];
            LocalCopy keep = new LocalCopy(dir, "a.pdf", data);
            LocalCopy first = new LocalCopy(dir, "b.pdf", data);
            LocalCopy next = new LocalCopy(dir, "c.pdf", data);
            LocalCopy last = new LocalCopy(dir, "d.pdf", data);
            LocalCopy other = new LocalCopy(dir, "e.pdf", data);
            Result scan = new LibraryCheck(monitor).analyze(Arrays.asList(keep.entry, first.entry,
                    next.entry, last.entry, other.entry), false);
            DuplicateBatch.Job job = new DuplicateBatch(scan).prepare();
            job.execute(new LibraryCheck.Monitor() {
                public boolean cancelled() { return false; }
                public void progress(String label, int done, int total) {
                    if (job.done() == 1) job.cancel();
                }
            }, () -> true);
            expect(job.done() == 1 && job.removed.contains(first.entry) && !first.file.exists(),
                    "stop preserves completed count");
            expect(next.file.exists() && last.file.exists() && other.file.exists() && keep.file.exists(),
                    "stop during recheck protects current and later copies");
            scan.forget(job.removed);
            expect(scan.duplicates.get(0).size() == 4 && scan.redundant == 3L * data.length,
                    "partial batch preserves group");
            DuplicateBatch.Job denied = new DuplicateBatch(scan).prepare();
            denied.execute(monitor, () -> false);
            expect(denied.denied == 3 && denied.removed.isEmpty(), "storage permission revoked");
            next.deny = true;
            data[data.length-1] = 42;
            Files.write(last.file.toPath(), data);
            DuplicateBatch.Job mixed = new DuplicateBatch(scan).prepare();
            mixed.execute(monitor, () -> true);
            expect(mixed.changed == 1 && mixed.denied == 1 && mixed.removed.size() == 1
                    && !other.file.exists() && next.file.exists() && last.file.exists(),
                    "changed tail and denial do not prevent safe deletions");
            scan.forget(mixed.removed);
            next.deny = false;
            DuplicateBatch.Job missing = new DuplicateBatch(scan).prepare();
            Files.delete(keep.file.toPath());
            missing.execute(monitor, () -> true);
            expect(missing.changed == 2 && missing.removed.isEmpty()
                    && next.file.exists() && last.file.exists(), "missing keeper stops the group");
        } finally {
            for (File file : Objects.requireNonNull(dir.listFiles())) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
    }

    private static void ordinaryFiles() throws IOException {
        File dir = Files.createTempDirectory("smart-file-selection").toFile();
        try {
            LocalCopy a = new LocalCopy(dir, "旅行.pdf", new byte[]{1, 2});
            LocalCopy b = new LocalCopy(dir, "旅行 (1).pdf", new byte[]{1, 3});
            LocalCopy large = new LocalCopy(dir, "large.mp4", new byte[11 * 1024 * 1024]);
            LocalCopy empty = new LocalCopy(dir, "empty.txt", new byte[0]);
            LocalCopy changed = new LocalCopy(dir, "renamed.epub", new byte[32]);
            LocalCopy blocked = new LocalCopy(dir, "blocked.cbz", new byte[30]);
            b.entry.favorite = true;
            b.entry.progress = "读至 35%";
            large.entry.unread = true;
            Entry folder = new Entry("folder", "folder", dir.getPath(), 1, 100, null);
            Entry document = entry("doc","readonly.mp4",new Source(new byte[8]));
            Result scan = new LibraryCheck(new Monitor()).analyze(Arrays.asList(a.entry,b.entry,
                    large.entry,empty.entry,changed.entry,blocked.entry,folder,document), false);
            expect(scan.duplicates.isEmpty() && scan.similar.size() == 1, "same name, different contents");
            expect(scan.issues.containsKey(empty.entry), "empty file can be manually reviewed");
            for (Entry invalid : Arrays.asList(folder, document)) {
                try {
                    new OriginalRemoval(Arrays.asList(a.entry, invalid));
                    throw new AssertionError("non-file in selection");
                } catch (IllegalArgumentException expected) {
                    expect(a.file.exists() && dir.isDirectory(), "reject folders and read-only sources");
                }
            }
            OriginalRemoval one = new OriginalRemoval(Collections.singleton(b.entry));
            expect(one.favorites == 1 && one.bytes == 2, "preview exactly one original");
            one.execute(() -> true, index -> {});
            scan.forget(one.removed);
            expect(a.file.exists() && !b.file.exists() && scan.similar.isEmpty(),
                    "manual removal from similar names touches only the chosen file");
            expect(b.entry.favorite && b.entry.progress.equals("读至 35%"), "selection leaves records alone");

            OriginalRemoval noAccess = new OriginalRemoval(Collections.singleton(large.entry));
            noAccess.execute(() -> false, index -> {});
            expect(noAccess.denied == 1 && large.file.exists(), "missing permission never reports success");
            List<Entry> selected = new ArrayList<>(Arrays.asList(large.entry, empty.entry, changed.entry, blocked.entry));
            OriginalRemoval many = new OriginalRemoval(selected);
            selected.clear();
            selected.add(a.entry);
            Files.write(changed.file.toPath(), new byte[8]);
            blocked.deny = true;
            many.execute(() -> true, index -> {});
            scan.forget(many.removed);
            expect(many.removed.size() == 2 && !large.file.exists() && !empty.file.exists()
                    && scan.issues.isEmpty(), "large and empty originals removed and issues refreshed");
            expect(many.changed == 1 && many.denied == 1 && many.pending() == 0 && a.file.exists()
                    && blocked.file.exists() && changed.file.exists(), "stale, denied and unselected files untouched");
            OriginalRemoval stop = new OriginalRemoval(Collections.singleton(a.entry));
            stop.execute(() -> true, index -> stop.stop());
            expect(stop.pending() == 1 && stop.removed.isEmpty() && a.file.exists(), "stop before delete");
        } finally {
            for (File file : Objects.requireNonNull(dir.listFiles())) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
    }

    private static void folders() {
        String root = "/storage/emulated/0";
        expect("primary:".equals(LocalDocuments.folderId(root+"/book.pdf", root)), "primary root");
        expect("primary:小说/一 #二".equals(LocalDocuments.folderId(root+"/小说/一 #二/test.txt", root)),
                "folder id preserves characters for URI encoding");
        expect("FA01-1234:Video".equals(LocalDocuments.folderId("/storage/FA01-1234/Video/a.mp4", root)),
                "removable storage");
        expect(LocalDocuments.folderId("/storage/emulated/01/other.pdf", root) == null,
                "reject lookalike volume");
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
    public static void main(String[] args) throws IOException {
        duplicates();
        removal();
        batch();
        partialBatch();
        ordinaryFiles();
        folders();
        search();
        System.out.println("LibraryCheckTest PASS: " + assertions);
    }
}
