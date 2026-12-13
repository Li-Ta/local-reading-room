package com.rita.pdftool;

import android.content.SharedPreferences;
import java.lang.reflect.*;
import java.util.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** Exercise production export/merge with in-memory preferences (no Android runtime). */
public final class BackupRoundTripTest {
    private static SharedPreferences memory() {
        Map<String,Object> data = new HashMap<>();
        return (SharedPreferences)Proxy.newProxyInstance(BackupRoundTripTest.class.getClassLoader(), new Class[]{SharedPreferences.class}, (p,m,a) -> {
            String n=m.getName();
            if (n.equals("edit")) {
                Map<String, Object> changes = new HashMap<>();
                return Proxy.newProxyInstance(BackupRoundTripTest.class.getClassLoader(),
                        new Class[]{SharedPreferences.Editor.class}, (editor, method, args) -> {
                    String op = method.getName();
                    if (op.startsWith("put")) changes.put((String) args[0], args[1]);
                    else if (op.equals("remove")) changes.put((String) args[0], null);
                    else if (op.equals("apply") || op.equals("commit")) {
                        changes.forEach((key, value) -> {
                            if (value == null) data.remove(key);
                            else data.put(key, value);
                        });
                        changes.clear();
                        return op.equals("commit") ? Boolean.TRUE : null;
                    } else throw new AssertionError(op);
                    return editor;
                });
            }
            if(n.equals("getAll"))return new HashMap<>(data);
            if(n.equals("contains"))return data.containsKey(a[0]);
            if(n.startsWith("get"))return data.containsKey(a[0])?data.get(a[0]):a[1];
            return null;
        });
    }
    private static SharedPreferences fresh() throws Exception {
        Field field = Prefs.class.getDeclaredField("sp");
        field.setAccessible(true);
        SharedPreferences data = memory();
        field.set(null, data);
        return data;
    }
    private static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);System.out.println("PASS "+label);}
    public static void main(String[] args) throws Exception {
        fresh();
        String[] paths={"/audit/history.pdf","/audit/progress.pdf","/audit/book.txt"};
        for(String path:paths){Prefs.setProgress(path,2,10,0.5f);Prefs.addReadSeconds(path,42);Prefs.setOpenTime(path,123);Prefs.markRead(path);}
        Prefs.removeProgress(paths[0]);
        BackupFormat.Backup backup=Prefs.exportBackup();check(backup.progresses.size()==3,"source export includes history-only record");
        fresh();
        int generation = Prefs.progressVersion();
        Prefs.MergeResult preview = Prefs.previewBackup(backup);
        check(preview.progressUpdated == 2 && Prefs.progressVersion() == generation
                && Prefs.exportBackup().progresses.isEmpty(), "preview predicts changes without writing records");
        Prefs.mergeBackup(backup);
        BackupFormat.Backup restored=Prefs.exportBackup();check(restored.progresses.size()==3,"all imported paths are exportable again");
        check(Prefs.getReadSeconds(paths[0])==42&&Prefs.getOpenTime(paths[0])==123&&Prefs.isRead(paths[0]),"history metadata preserved");
        check(Prefs.getProgress(paths[0])==null,"history-only record does not invent progress");
        Prefs.mergeBackup(backup);check(Prefs.exportBackup().progresses.size()==3,"import is idempotent");
        check(Prefs.previewBackup(backup).progressKept == 2, "preview counts existing progress kept");
        clearReadingHistory();
        completeIndex();
        restoreOldPaths();
        duplicateRecords();
        privateCopies();
        batchActions();
        comicSizes();
    }

    private static void clearReadingHistory() throws Exception {
        fresh();
        String pdf = "/audit/clear.pdf", comic = "/audit/clear.cbz", novel = "/audit/clear.txt";
        Prefs.setRecentRaw(Prefs.joinPathList(Collections.singletonList(pdf)));
        Prefs.setComicRecentRaw(Prefs.joinPathList(Collections.singletonList(comic)));
        Prefs.setNovelRecentRaw(Prefs.joinPathList(Collections.singletonList(novel)));
        for (String path : new String[]{pdf, comic, novel}) Prefs.setProgress(path, 3, 10, 0.5f);
        Prefs.setNovelPosition(novel, Prefs.getProgress(novel), new Prefs.NovelPosition(0, 1, 100, .8f, true));
        Prefs.toggleFav(Prefs.FAV_SCOPE_COMIC, comic);
        Prefs.clearAllProgress();
        check(Prefs.getRecentRaw().isEmpty() && Prefs.getComicRecentRaw().isEmpty()
                && Prefs.getNovelRecentRaw().isEmpty(), "clearing reading history removes all three recent lists");
        for (String path : new String[]{pdf, comic, novel}) check(Prefs.getProgress(path) == null, "clears progress for " + path);
        check(Prefs.getNovelPosition(novel) == null, "clears novel completion");
        check(Prefs.isFav(Prefs.FAV_SCOPE_COMIC, comic), "clearing reading history preserves favorites");
    }

    private static void completeIndex() throws Exception {
        fresh();
        for (int i = 1; i <= 501; i++) {
            String path = "/books/" + i + ".pdf";
            Prefs.setProgress(path, 12, 100, 0f);
            Prefs.addReadSeconds(path, 37);
            if (i >= 499) check(Prefs.exportBackup().progresses.size() == i, "index at " + i);
        }
        Prefs.markRead("/books/opened.pdf");
        BackupFormat.Backup backup = Prefs.exportBackup();
        check(backup.progresses.size() == 502, "a read marker alone also indexes the path");
        fresh();
        Prefs.mergeBackup(backup);
        check(Prefs.exportBackup().progresses.size() == 502 && Prefs.getReadSeconds("/books/1.pdf") == 37,
                "import does not evict older paths");
        Prefs.clearAllProgress();
        check(Prefs.getProgressIndexRaw().isEmpty(), "clearing history clears the complete index");
        check(BackupFormat.checkedCount(5001) == 5001, "a list over 5000 entries remains supported");
        try {
            BackupFormat.checkedCount(50001);
            throw new AssertionError("oversize list accepted");
        } catch (IllegalArgumentException expected) { }
    }

    private static void restoreOldPaths() throws Exception {
        SharedPreferences data = fresh();
        Path root = Files.createTempDirectory("old-index");
        Path existing = Files.createFile(root.resolve("existing.pdf"));
        String old = existing.toString();
        String missing = root.resolve("deleted.pdf").toString();
        String offline = root.resolve("unmounted/offline.pdf").toString();
        String pin = root.resolve("pin.pdf").toString();
        try {
            // 模拟从旧版 500 条索引中被挤出的键。
            data.edit().putString("pg2_" + Prefs.keyOf(old), "12,100,0")
                    .putLong("rt_" + Prefs.keyOf(old), 37).putString("pgidx", Prefs.joinPathList(
                            Arrays.asList(missing, offline, pin))).apply();
            for (String path : Arrays.asList(missing, offline, pin))
                data.edit().putString("pg2_" + Prefs.keyOf(path), "6,20,0").apply();
            check(Prefs.exportBackup().unresolvedRecords == 1, "unresolved legacy paths are disclosed once per book");
            Prefs.pruneOrphanDocKeys(Collections.singletonList(pin));
            check(Prefs.getProgress(old).page == 12 && Prefs.getReadSeconds(old) == 37,
                    "unknown path is never treated as proof of deletion");
            check(Prefs.getProgress(missing) == null && Prefs.getProgress(offline) != null
                    && Prefs.getProgress(pin) != null, "only confirmed missing books are pruned");
            Prefs.recoverLibraryPaths(Collections.singletonList(existing.toFile()));
            BackupFormat.Backup recovered = Prefs.exportBackup();
            check(recovered.unresolvedRecords == 0 && recovered.progresses.stream().anyMatch(
                    p -> p.path.equals(old) && p.progress.page == 12), "scan recovers old records by exact path");
            check(Prefs.pruneOrphanDocKeys(Collections.singletonList(pin)) == 0 && Prefs.getProgress(old) != null,
                    "known existing book survives cleanup");
        } finally { Files.deleteIfExists(existing); Files.deleteIfExists(root); }
    }

    private static void duplicateRecords() throws Exception {
        for (boolean reverse : new boolean[]{false, true}) {
            fresh();
            String path = "/books/repeated.pdf";
            BackupFormat.Backup backup = new BackupFormat.Backup();
            backup.progresses.add(new BackupFormat.BackupProgress(path, new Prefs.Progress(80, 100), 700, 10));
            backup.progresses.add(new BackupFormat.BackupProgress(path, new Prefs.Progress(20, 100), 800, 5, null, true));
            if (reverse) Collections.reverse(backup.progresses);
            check(Prefs.previewBackup(backup).progressUpdated == 1 && Prefs.getProgress(path) == null,
                    "duplicate paths counted once without preview writes");
            check(Prefs.mergeBackup(backup).progressUpdated == 1 && Prefs.getProgress(path).page == 80
                    && Prefs.getOpenTime(path) == 10 && Prefs.getReadSeconds(path) == 800 && Prefs.isRead(path),
                    "preserve furthest progress and independent metadata in either order");
        }
    }

    private static void privateCopies() throws Exception {
        fresh();
        String name = "doc_1234567890abcdef.pdf";
        String path = "/storage/emulated/0/Books/" + name;
        check(!Prefs.isTransientPath(path) && Prefs.isTransientPath("/data/user/0/com.rita.pdftool/cache/" + name)
                && Prefs.isTransientPath("/data/data/com.rita.pdftool/cache/" + name),
                "only a matching private cache directory identifies a temporary copy");
        Prefs.toggleFav(0, path);
        Prefs.setProgress(path, 1, 2);
        BackupFormat.Backup b = Prefs.exportBackup();
        check(b.pdfFavorites.contains(path) && b.progresses.size() == 1, "external same-name original stays in backups");
    }

    private static void batchActions() throws Exception {
        fresh();
        Path root = Files.createTempDirectory("batch-actions");
        Path pdf = Files.createFile(root.resolve("1.pdf"));
        Path other = Files.createFile(root.resolve("2.txt"));
        Path folder = Files.createDirectory(root.resolve("3.pdf"));
        try {
            Prefs.markPdfsFinished(Collections.singletonList(pdf.toFile()));
            check(Prefs.isRead(pdf.toString()) && Prefs.getProgress(pdf.toString()).finished(),
                    "marking a series as read clears the new badge");
            Prefs.setProgress(other.toString(), 4, 20);
            List<String> paths = Arrays.asList(pdf.toString(), other.toString(), folder.toString());
            Set<String> gone = Util.deleteSelectedBooks(paths, Prefs.SCOPE_PDF);
            Prefs.clearDeletedProgress(Prefs.SCOPE_PDF, gone);
            check(gone.equals(Collections.singleton(pdf.toString())) && !Files.exists(pdf)
                    && Files.exists(other) && Files.isDirectory(folder) && Prefs.getProgress(pdf.toString()) == null
                    && Prefs.getProgress(other.toString()).page == 4, "only removed PDF files lose progress");
            Prefs.setNovelRecentRaw(Prefs.joinPathList(Collections.singletonList(other.toString())));
            gone = Util.deleteSelectedBooks(paths, Prefs.SCOPE_NOVEL);
            Prefs.clearDeletedProgress(Prefs.SCOPE_NOVEL, gone);
            check(gone.equals(Collections.singleton(other.toString())) && Prefs.getNovelRecentRaw().isEmpty()
                    && Prefs.getProgress(other.toString()) == null && Files.isDirectory(folder),
                    "novel deletion keeps folders and updates recent history");
        } finally {
            Files.deleteIfExists(pdf); Files.deleteIfExists(other); Files.deleteIfExists(folder); Files.deleteIfExists(root);
        }
    }

    private static void comicSizes() throws Exception {
        Path root = Files.createTempDirectory("comic-sizes");
        Path small = Files.createDirectory(root.resolve("A"));
        Path large = Files.createDirectory(root.resolve("B"));
        Path archive = Files.write(root.resolve("C.cbz"), new byte[20]);
        List<Path> created = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                created.add(Files.write(small.resolve(i + ".jpg"), new byte[10]));
                created.add(Files.write(large.resolve(i + ".jpg"), new byte[20]));
            }
            created.add(Files.write(small.resolve("ignored.txt"), new byte[500]));
            List<File> books = new ArrayList<>(Arrays.asList(small.toFile(), archive.toFile(), large.toFile()));
            Util.sortComics(books, 1);
            check(books.equals(Arrays.asList(large.toFile(), small.toFile(), archive.toFile())),
                    "comic size ordering uses direct image bytes");
            check(small.toFile().equals(Util.siblingBook(large.toString(), true, Prefs.SCOPE_COMIC, 1, f -> true)),
                    "next volume follows the same size ordering");
            Files.write(created.get(0), new byte[1000]);
            ImageFolder.totalImages(small.toFile());
            Util.sortComics(books, 1);
            check(books.get(0).equals(small.toFile()), "refreshing image metadata invalidates the old total");
        } finally {
            for (Path path : created) Files.deleteIfExists(path);
            Files.deleteIfExists(small); Files.deleteIfExists(large); Files.deleteIfExists(archive); Files.deleteIfExists(root);
        }
    }
}
