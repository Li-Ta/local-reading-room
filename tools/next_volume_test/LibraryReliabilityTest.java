package com.rita.pdftool;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class LibraryReliabilityTest {
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        System.out.println("  ✓ " + name);
    }

    private static List<PdfGrouping.Group> rootFolders(List<File> books, File root) {
        return PdfGrouping.rootFolders(PdfGrouping.build(books, root), root);
    }

    private static void externalDeletion() throws Exception {
        Path directory = Files.createTempDirectory("rustpdf-resume-");
        try {
            String[] kinds = {"pdf", "comic", "novel"};
            String[] extensions = {".pdf", ".cbz", ".txt"};
            for (int i = 0; i < kinds.length; i++) {
                Path removed = directory.resolve("removed" + extensions[i]);
                Path kept = directory.resolve("kept" + extensions[i]);
                try {
                    List<File> snapshot = Arrays.asList(Files.createFile(removed).toFile(), Files.createFile(kept).toFile());
                    check(ScanCache.retainExisting(snapshot, kinds[i]) == snapshot, kinds[i] + " 无变化时沿用原索引");
                    Files.delete(removed);
                    List<File> refreshed = ScanCache.retainExisting(snapshot, kinds[i]);
                    check(refreshed.equals(Arrays.asList(kept.toFile())) && snapshot.size() == 2,
                            kinds[i] + " 删除后剔除失效项，原索引保持只读");
                    Files.delete(kept);
                    check(ScanCache.retainExisting(refreshed, kinds[i]).isEmpty(), kinds[i] + " 删到最后一项显示空书库");
                } finally {
                    Files.deleteIfExists(removed);
                    Files.deleteIfExists(kept);
                }
            }
        } finally {
            Files.deleteIfExists(directory);
        }
    }

    private static void shelfFolders() {
        File storage = new File("test-storage").getAbsoluteFile();
        File folder = new File(storage, "My Comics");
        File archive = new File(folder, "01.cbz");
        File imageBook = new File(folder, "02 — images");
        List<File> comics = Arrays.asList(archive, imageBook);
        List<PdfGrouping.Group> roots = rootFolders(comics, PdfGrouping.computeShelfLibRoot(comics, storage));
        check(roots.size() == 1 && roots.get(0).path.equals(folder.getAbsolutePath()),
                "所有漫画都在同一个目录时保留文件夹入口");
        check(roots.get(0).files.equals(comics) && PdfGrouping.foldersInside(roots.get(0)).isEmpty(),
                "点进文件夹可直接看到压缩包和图片漫画，不把图片漫画拆成普通目录");

        List<File> novels = Arrays.asList(new File(folder, "01.txt"), new File(folder, "02.epub"));
        roots = rootFolders(novels, PdfGrouping.computeShelfLibRoot(novels, storage));
        check(roots.size() == 1 && roots.get(0).path.equals(folder.getAbsolutePath()),
                "同一目录的小说也保留入口");

        List<File> loose = Arrays.asList(new File(storage, "01.cbz"), new File(storage, "02.cbz"));
        check(rootFolders(loose, PdfGrouping.computeShelfLibRoot(loose, storage)).isEmpty(),
                "存储根的散书仍直接显示，不添加多余一层");

        List<File> mixed = Arrays.asList(archive, new File(new File(folder, "Series"), "03.cbz"));
        check(folder.equals(PdfGrouping.computeShelfLibRoot(mixed, storage)),
                "本层有书也有子目录时保持原来的层级");
        List<File> pdfs = Arrays.asList(new File(folder, "01.pdf"), new File(folder, "02.pdf"));
        for (List<File> books : Arrays.asList(comics, novels, pdfs)) {
            File root = PdfGrouping.scanDisplayRoot(books, "", storage);
            check(root.equals(storage) && rootFolders(books, root).size() == 1,
                    "全局扫描只有一个目录时也保留它：" + books.get(0).getName());
            File limited = PdfGrouping.scanDisplayRoot(books, folder.getAbsolutePath(), storage);
            check(limited.equals(folder) && rootFolders(books, limited).isEmpty(),
                    "指定目录就是浏览根，直属文件直接展示：" + books.get(0).getName());
        }
    }

    private static void novelSort() {
        File epub2 = new File("Book.2.EPUB");
        File epub10 = new File("Book.10.epub");
        File txt1 = new File("Book.1.TXT");
        File txt8 = new File("Book.8.txt");
        List<File> files = Arrays.asList(txt8, epub10, txt1, epub2);
        List<File> byName = Arrays.asList(txt1, epub2, txt8, epub10);
        List<File> byFormat = Arrays.asList(epub2, epub10, txt1, txt8);
        List<File> sorted = new ArrayList<>(files);
        sorted.sort(NovelSort.comparator(Prefs.NOVEL_SORT_NAME));
        check(sorted.equals(byName), "小说原有名称排序仍使用自然序");
        sorted.sort(NovelSort.comparator(Prefs.NOVEL_SORT_FORMAT));
        check(sorted.equals(byFormat), "EPUB / TXT 不分扩展名大小写分组，组内按书名自然序");
        File older = new File("A.txt") { @Override public long lastModified() { return 100L; } };
        File newer = new File("Z.epub") { @Override public long lastModified() { return 200L; } };
        check(NovelSort.comparator(Prefs.NOVEL_SORT_TIME).compare(older, newer) > 0,
                "小说原有修改时间排序仍是从新到旧");
        check(Prefs.normalizeNovelSort(0) == Prefs.NOVEL_SORT_NAME && Prefs.normalizeNovelSort(1) == Prefs.NOVEL_SORT_TIME
                        && Prefs.normalizeNovelSort(2) == Prefs.NOVEL_SORT_FORMAT && Prefs.normalizeNovelSort(3) == Prefs.NOVEL_SORT_NAME
                        && Prefs.normalizeNovelSort(-1) == Prefs.NOVEL_SORT_NAME,
                "排序偏好保留旧编号，格式可持久化，异常编号回退名称");
        LibrarySearch search = new LibrarySearch();
        check(search.find(files, Prefs.NOVEL_SORT_NAME, files, books -> books.sort(NovelSort.comparator(Prefs.NOVEL_SORT_NAME)),
                "book.").equals(byName), "小说书库按名称排序的搜索结果");
        check(search.find(files, Prefs.NOVEL_SORT_FORMAT, files, books -> books.sort(NovelSort.comparator(Prefs.NOVEL_SORT_FORMAT)),
                "book.").equals(byFormat), "同一快照切换格式排序后，搜索结果立即重排");
    }

    private static void videoFolderBlocks() throws Exception {
        Path root = Files.createTempDirectory("video-exclude").toRealPath();
        Path blocked = Files.createDirectory(root.resolve("Clips"));
        Path child = Files.createDirectory(blocked.resolve("Nested"));
        Path sibling = Files.createDirectory(root.resolve("Clips2"));
        Path hidden = Files.createFile(child.resolve("Hidden.mp4"));
        Path visible = Files.createFile(sibling.resolve("Visible.mp4"));
        try {
            java.util.Map<String, String> entries = java.util.Collections.singletonMap("path:" + blocked.toString().replace(File.separatorChar, '/'), "Clips");
            check(VideoFolderBlocks.blocksPath(blocked.toString().replace(File.separatorChar, '/'), entries) && VideoFolderBlocks.blocksPath(child.toString().replace(File.separatorChar, '/'), entries)
                    && !VideoFolderBlocks.blocksPath(sibling.toString().replace(File.separatorChar, '/'), entries), "视频屏蔽不匹配同名前缀的兄弟目录");
            List<File> files = Util.scanFiles(Arrays.asList(root.toFile()), name -> VideoFormats.accepts(name, null), new Util.ScanProgress() {
                @Override public void onProgress(int files, int dirs, String dir) { }
                @Override public boolean cancelled() { return false; }
                @Override public boolean skipDirectory(File dir) { return VideoFolderBlocks.blocksPath(dir.getAbsolutePath().replace(File.separatorChar, '/'), entries); }
            });
            check(files.equals(Arrays.asList(visible.toFile())) && Files.exists(hidden), "视频扫描跳过整个屏蔽目录，不删除文件");
        } finally {
            Files.deleteIfExists(hidden);
            Files.deleteIfExists(visible);
            Files.deleteIfExists(child);
            Files.deleteIfExists(blocked);
            Files.deleteIfExists(sibling);
            Files.deleteIfExists(root);
        }
    }

    private static void videoRecent() {
        VideoHistory.Entry justOpened = new VideoHistory.Entry(null, "Started.mp4", 0, 20000, false);
        VideoHistory.Entry finished = new VideoHistory.Entry(null, "Finished.mp4", 0, 20000, true);
        VideoHistory.Entry rewatch = new VideoHistory.Entry(null, "Rewatch.mp4", 3000, 20000, true);
        VideoHistory.Entry watching = new VideoHistory.Entry(null, "Watching.mp4", 4000, 20000, false);
        List<VideoHistory.Entry> entries = Arrays.asList(justOpened, finished, rewatch, watching);
        VideoHistorySnapshot recent = new VideoHistorySnapshot(entries);
        check(Arrays.equals(recent.counts, new int[]{3, 1, 4}), "视频统计区分未看完和看完，且与筛选无关");
        check(VideoHistorySnapshot.matches(justOpened, ShelfSwipeOrder.READING)
                        && !VideoHistorySnapshot.matches(finished, ShelfSwipeOrder.READING)
                        && VideoHistorySnapshot.matches(rewatch, ShelfSwipeOrder.READING)
                        && entries.stream().allMatch(e -> VideoHistorySnapshot.matches(e, ShelfSwipeOrder.RECENT_ALL)),
                "视频筛选不按零进度推断完成，且旧重播记录按在看处理");
        check(recent.resume == rewatch && recent.entries.equals(entries),
                "继续观看跳过无进度和看完的记录，不修改最近顺序");
        VideoHistorySnapshot empty = new VideoHistorySnapshot(java.util.Collections.emptyList());
        check(Arrays.equals(empty.counts, new int[]{0, 0, 0}) && empty.resume == null, "空的视频历史没有续播目标");
    }

    private static void videoFormats() {
        for (String ext : Arrays.asList("MP4", "MKV", "WebM", "MOV", "AVI", "FLV", "WMV", "TS", "RMVB")) {
            check(VideoFormats.accepts("sample." + ext, "application/octet-stream"),
                    "不依赖 MIME 也能识别视频：" + ext);
        }
        check(VideoFormats.accepts("无后缀视频", "video/mp4"), "支持提供者明确标记的视频");
        check(!VideoFormats.accepts("novel.txt", "text/plain"), "书库不显示普通文本");
        check(VideoFormats.isPlaylist("video.M3U8") && !VideoFormats.accepts("video.M3U8", "video/mp4"),
                "不把播放列表作为本地视频");
    }

    private static void videoScanScope() throws Exception {
        Path root = Files.createTempDirectory("rustpdf-scan-").toRealPath();
        List<Path> cleanup = new ArrayList<>();
        cleanup.add(root);
        try {
            Path chosen = Files.createDirectory(root.resolve("Chosen")); cleanup.add(chosen);
            Path deep = chosen;
            for (int i = 0; i < 8; i++) {
                deep = Files.createDirectory(deep.resolve("level" + i)); cleanup.add(deep);
            }
            Path inside = Files.createFile(deep.resolve("inside.MKV")); cleanup.add(inside);
            Path outside = Files.createFile(root.resolve("outside.RMVB")); cleanup.add(outside);
            cleanup.add(Files.createFile(chosen.resolve("not-video.txt")));
            cleanup.add(Files.createFile(chosen.resolve(".hidden.mp4")));
            java.util.function.Predicate<String> matches = name -> VideoFormats.accepts(name, null);
            List<File> all = Util.scanFiles(Arrays.asList(root.toFile()), matches, null);
            check(all.size() == 2 && all.contains(inside.toFile()) && all.contains(outside.toFile()),
                    "全局视频扫描发现深层与根目录视频，不收隐藏文件和文本");
            List<File> limited = Util.scanFiles(Arrays.asList(chosen.toFile()), matches, null);
            check(limited.equals(Arrays.asList(inside.toFile())), "指定目录递归扫描，但不收录目录之外的文件");
        } finally {
            for (int i = cleanup.size() - 1; i >= 0; i--) Files.deleteIfExists(cleanup.get(i));
        }
    }

    private static void homeResumeHidden() {
        List<HomeResumePins.Hidden> hidden = Arrays.asList(
                new HomeResumePins.Hidden(Prefs.SCOPE_PDF, "/books/a.pdf", null, 1000L),
                new HomeResumePins.Hidden(Prefs.SCOPE_NOVEL, "/books/b.txt", null, 2000L));
        check(HomeResumePins.isHidden(hidden, Prefs.SCOPE_PDF, "/books/a.pdf", null, 1000L),
                "首页隐藏项在未重新打开时保持隐藏");
        check(HomeResumePins.isHidden(hidden, Prefs.SCOPE_PDF, "/books/a.pdf", null, -1L),
                "无打开时间戳的旧记录在隐藏后保持隐藏");
        check(!HomeResumePins.isHidden(hidden, Prefs.SCOPE_PDF, "/books/a.pdf", null, 1001L),
                "隐藏后再次打开会重新显示在首页接着看");
        check(!HomeResumePins.isHidden(hidden, Prefs.SCOPE_COMIC, "/books/a.pdf", null, 500L),
                "不同板块不误隐藏同路径记录");
        check(!HomeResumePins.isHidden(hidden, Prefs.SCOPE_PDF, "/books/other.pdf", null, 500L),
                "未隐藏的其他记录正常显示");
    }

    private static void videoSeekSettle() {
        check(!VideoSeek.settled(60000, 120000, 60500, 100, 1300),
                "2×倍速刚拖动尚未跳转时不回弹到旧位置");
        check(!VideoSeek.settled(60000, 120000, 61200, 700, 1300),
                "2×倍速旧位置推进超过1秒但仍远离目标时不误判落地");
        check(!VideoSeek.settled(60000, 50000, 61200, 700, 1300),
                "向回拖动时旧位置继续前进不误判落地");
        check(VideoSeek.settled(60000, 120000, 117000, 160, 1300),
                "快寻落到目标前3秒关键帧后立即解除锁定");
        check(VideoSeek.settled(60000, 70000, 68000, 160, 1300),
                "快进10秒落到目标附近关键帧立即解除锁定");
        check(VideoSeek.settled(60000, 61000, 60600, 160, 1300),
                "进入目标误差窗后立即解除锁定");
        check(VideoSeek.settled(60000, 61000, 60000, 1300, 1300),
                "超时兜底确保进度条不会永久停滞");
        check(VideoSeek.pollDelayMs(true, true) == VideoSeek.SEEK_POLL_MS
                        && VideoSeek.pollDelayMs(true, false) == VideoSeek.NORMAL_POLL_MS,
                "寻帧期间加快采样节奏并在落地后恢复常规轮询");
        check(VideoCompletion.reachedEnd(5000, 3900, 2f),
                "2×倍速短视频在片尾采样容差内正常判定播完");
        check(!VideoCompletion.reachedEnd(60000, 20000, 2f),
                "2×倍速播放中途截断仍判定未播完");
        check(VideoCompletion.reachedEnd(60000, 58300, 3f),
                "3×倍速长视频片尾采样容差内正常判定播完");
    }

    public static void main(String[] args) throws Exception {
        shelfFolders();
        externalDeletion();
        videoScanScope();
        videoFormats();
        videoRecent();
        videoFolderBlocks();
        novelSort();
        homeResumeHidden();
        videoSeekSettle();
        Prefs.NovelPosition first = new Prefs.NovelPosition(0, 3, 500, 1f, true);
        Prefs.NovelPosition last = new Prefs.NovelPosition(2, 3, 120, 1f, true);
        check(first.percent() == 33 && !first.finished, "首章末尾不算全书读完");
        check(last.percent() == 100 && last.finished, "末章末尾才是 100%");
        check(new Prefs.NovelPosition(2, 3, 0, 0.999f, false).percent() == 99,
                "未读完不显示 100%");
        check(Prefs.NovelPosition.decode(2, null).percent() == -1, "旧记录章数未知，不猜百分比");
        Prefs.NovelPosition decoded = Prefs.NovelPosition.decode(2, last.encode());
        check(decoded.chapter == 2 && decoded.character == 120 && decoded.finished, "读写完整章节位置");
        Prefs.NovelPosition image = new Prefs.NovelPosition(0, 1, 0, .5f, false, 3);
        check(Prefs.NovelPosition.decode(0, image.encode()).illustration == 3, "插图锚点可持久化");
        check(Prefs.NovelPosition.decode(0, "1,12,0.5,false").illustration == -1,
                "历史四字段存档仍可读");
        check(Prefs.NovelPosition.decode(0, "1,12,0.5,false,broken").character == 12,
                "损坏的插图序号不丢失正文锚点");
        Prefs.NovelPosition earlier = new Prefs.NovelPosition(0, 1, 0, .25f, false, 1);
        check(BackupFormat.isFurther(new BackupFormat.BackupProgress("/images.epub", null, 0, 0, image, false),
                null, earlier), "同一字符位置后面的插图可以推进备份进度");
        check(!BackupFormat.isFurther(new BackupFormat.BackupProgress("/images.epub", null, 0, 0, earlier, false),
                null, image), "旧插图位置不能让阅读进度倒退");
        Prefs.Progress local = new Prefs.Progress(7, 10, 0.8f);
        Prefs.Progress remote = new Prefs.Progress(0, 10, 0.1f);
        BackupFormat.BackupProgress entry = new BackupFormat.BackupProgress("/novel.txt", remote, 2, 4, last, true);
        check(BackupFormat.isFurther(entry, local, first), "章靠后时不被更小章内屏号误判");
        check(!BackupFormat.isFurther(entry, remote, last), "同一 v2 备份重复导入不推进");
        check(!BackupFormat.isFurther(new BackupFormat.BackupProgress("/novel.txt", local, 2, 4), remote, last),
                "没有章节的 v1 记录不覆盖已知章节");
        BackupFormat.Backup backup = new BackupFormat.Backup();
        backup.recent.add("/pdf.pdf"); backup.comicRecent.add("/comic.cbz"); backup.novelRecent.add("/novel.txt");
        backup.progresses.add(entry);
        String json = BackupFormat.toJson(backup, "本地阅览室");
        check(json.contains("\"comicRecent\": [\"/comic.cbz\"]") && json.contains("\"novelRecent\": [\"/novel.txt\"]")
                && json.contains("\"chapter\": 2") && json.contains("\"character\": 120") && json.contains("\"finished\": true"),
                "备份带三类书架与小说章内锚点");

        Path directory = Files.createTempDirectory("rustpdf-image-delete-");
        Path good = Files.createFile(directory.resolve("1.jpg"));
        Path bad = Files.createFile(directory.resolve("2.jpg"));
        Path unrelated = Files.createFile(directory.resolve("notes.txt"));
        try {
            File failure = new File(bad.toString()) { @Override public boolean delete() { return false; } };
            check(!ImageFolder.deleteOriginals(directory.toFile(), Arrays.asList(good.toFile(), failure)),
                    "有原图删不掉时整项不得报告成功");
            check(!Files.exists(good) && Files.exists(bad) && Files.exists(unrelated)
                    && Files.isDirectory(directory) && ImageFolder.totalImages(directory.toFile()) == 1,
                    "仅删除确认过的图片，保留失败项及目录、非图片");
        } finally {
            Files.deleteIfExists(good);
            Files.deleteIfExists(bad);
            Files.deleteIfExists(unrelated);
            Files.delete(directory);
        }

        Path root = Files.createTempDirectory("rustpdf-relink-");
        Path a = Files.createDirectory(root.resolve("a"));
        Path b = Files.createDirectory(root.resolve("b"));
        Path one = Files.createFile(a.resolve("Book.txt"));
        Path two = Files.createFile(b.resolve("book.txt"));
        Path wrong = Files.createDirectory(root.resolve("Book.txt"));
        try {
            String old = "/missing/Book.txt";
            BackupFormat.Backup moved = new BackupFormat.Backup();
            moved.novelFavorites.add(old);
            moved.novelRecent.add(old);
            moved.novelRecent.add(one.toString());
            check(BookRelink.missing(moved).equals(java.util.Collections.singletonList(old)),
                    "重新关联只列出丢失的路径，同一条记录不重复显示");
            java.util.Map<String, List<File>> choices = BookRelink.collect(root.toFile(), BookRelink.missing(moved));
            check(choices.get(old).size() == 2, "同名文件全部列为候选，不把同名目录误作书籍");
            java.util.Map<String, List<File>> refreshed = BookRelink.fromScan(
                    java.util.Arrays.asList(old, old, one.toString(), "/missing/Other.txt"),
                    java.util.Arrays.asList(two.toFile(), wrong.toFile()));
            check(refreshed.size() == 1 && refreshed.get(old).equals(java.util.Collections.singletonList(two.toFile())),
                    "刷新只建议扫描范围内的同名可读文件，不重复或替换仍存在的记录");
            check(!BookRelink.fits("/missing/Other.txt", one.toFile()), "不同文件名不建议替换");
            check(BookRelink.fitsPicked("/missing/Other.txt", one.toFile(), Prefs.SCOPE_NOVEL),
                    "显式重新定位允许同一种格式改名");
            check(!BookRelink.fitsPicked("/missing/Other.epub", one.toFile(), Prefs.SCOPE_NOVEL)
                    && !BookRelink.fitsPicked("/missing/Other.pdf", one.toFile(), Prefs.SCOPE_PDF)
                    && !BookRelink.fitsPicked("/missing/Other.txt", wrong.toFile(), Prefs.SCOPE_NOVEL),
                    "拒绝把进度关联到不同格式或目录");
        } finally {
            Files.deleteIfExists(one); Files.deleteIfExists(two); Files.deleteIfExists(wrong);
            Files.deleteIfExists(a); Files.deleteIfExists(b); Files.deleteIfExists(root);
        }

        List<File> many = new ArrayList<>();
        for (int i = 19999; i >= 0; i--) many.add(new File(String.format(java.util.Locale.ROOT, "Book%05d.pdf", i)));
        File folder = new File(directory.toFile(), "Stories");
        check(LibrarySearch.isWithin(new File(new File(folder, "nested"), "a.txt"), folder.getAbsolutePath())
                        && !LibrarySearch.isWithin(new File(new File(directory.toFile(), "Stories2"), "b.txt"), folder.getAbsolutePath()),
                "文件夹内搜索含子目录但不串到同名前缀的兄弟目录");
        LibrarySearch search = new LibrarySearch();
        AtomicInteger sorts = new AtomicInteger();
        java.util.function.Consumer<List<File>> sort = files -> {
            sorts.incrementAndGet();
            files.sort(java.util.Comparator.comparing(File::getName));
        };
        long start = System.nanoTime();
        check(search.find(many, 0, many, sort, "bOoK000").size() == 100, "2 万本书大小写无关搜索");
        for (int i = 0; i < 50; i++) search.find(many, 0, many, sort, "book" + i);
        check(sorts.get() == 1, "连续查询仅排序一次");
        System.out.printf(java.util.Locale.ROOT, "  索引和 51 次查询共 %.1f ms（PC）%n", (System.nanoTime()-start)/1e6);
        List<File> refresh = new ArrayList<>(many);
        refresh.add(new File("Fresh.pdf"));
        check(search.find(refresh, 0, refresh, sort, "fresh").size() == 1 && sorts.get() == 2,
                "刷新替换快照后，现有关键词能看到新条目");
    }
}
