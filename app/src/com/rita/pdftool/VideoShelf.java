package com.rita.pdftool;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** 同阅读书架：默认扫描共享存储，指定目录则只浏览获授权的目录树。 */
final class VideoShelf extends LinearLayout {
    private static final int LIBRARY = ShelfSwipeOrder.LIBRARY;
    private static final String[] LABELS = {"最近", "收藏", "视频库"};
    private static final String[] SORTS = {"名称", "时间", "格式", "大小"};
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private final MainActivity host;
    private final VideoHistory history;
    private final VideoFolderBlocks blocks;
    private final VideoFolderAdditions folderAdditions;
    private final TextView[] tabs = new TextView[LABELS.length];
    private final SwipePager pager;
    private final ShelfPage[] pages = new ShelfPage[ShelfSwipeOrder.PAGE_COUNT];
    private final VideoPrefs settings;
    private ShelfPage active;
    private VideoHistorySnapshot recent;
    private static final String TOP = "";

    private static final class Item {
        final Uri uri;
        final String name;
        final boolean directory;
        final long modified;
        boolean newlyAdded;
        VideoHistory.Entry watched;
        Uri parent;
        String directoryLabel;
        int videoCount;
        Uri coverUri;
        long coverModified;
        long bytes = -1;
        boolean sizeRequested;
        WeakReference<Row> sizeTarget;

        Item(Uri uri, String name, boolean directory, long modified) {
            this.uri = uri;
            this.name = name;
            this.directory = directory;
            this.modified = modified;
        }
    }

    VideoShelf(MainActivity host) {
        super(host);
        this.host = host;
        history = new VideoHistory(host);
        blocks = new VideoFolderBlocks(host);
        folderAdditions = new VideoFolderAdditions(host);
        settings = new VideoPrefs(host);
        recent = new VideoHistorySnapshot(history.entries());
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.pageBg(host));
        setFocusableInTouchMode(true);

        LibraryToolbar.addShelfTabs(this, LABELS, tabs, this::selectTab);

        pager = new SwipePager(host);
        int initial = ShelfSwipeOrder.pageForTab(0, settings.recentFilter());
        pager.setAdapter(this::createPage, ShelfSwipeOrder.PAGE_COUNT, initial);
        pager.setOnPageChanged(this::onPageChanged);
        pager.setShelfPages(this::preparePage, "在看", "看完");
        addView(pager, new LayoutParams(-1, 0, 1f));
        onPageChanged(initial);
        pager.refreshShelfChrome();
    }

    private TextView action(String title, Runnable action) {
        TextView v = Ui.text(host, title, 13, Palette.accent(host));
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setPadding(dp(5), 0, dp(5), 0);
        v.setBackground(Ui.touch(host, android.graphics.Color.TRANSPARENT, Palette.press(host), 10));
        PageMotion.click(v, view -> action.run());
        v.setFocusable(true);
        return v;
    }

    private View createPage(int index) {
        ShelfPage view = new ShelfPage(index);
        pages[index] = view;
        return view;
    }

    private void selectTab(int tab) {
        pager.setCurrentItem(ShelfSwipeOrder.pageForTab(tab, settings.recentFilter()), true);
    }

    private void preparePage(int index) {
        ShelfPage view = pages[index];
        if (ShelfSwipeOrder.isFavorites(index)) view.bindHistory();
    }

    private void onPageChanged(int index) {
        finishEditing();
        active = pages[index];
        if (ShelfSwipeOrder.isRecent(index)) settings.setRecentFilter(index);
        int tab = ShelfSwipeOrder.tab(index);
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(i == tab);
            Ui.pill(host, tabs[i], i == tab);
        }
        if (index == LIBRARY) {
            if (!active.libraryLoaded) active.loadLibrary();
            else active.render();
        }
    }

    void refreshWorkspaceShelf() {
        finishEditing();
        if (active.index != LIBRARY) { refreshHistory(); return; }
        if (active.loading) return;
        if (!VideoHistory.isDocument(history.tree()) && !Util.hasAllFiles(host)) {
            if (!Util.requestScanPermission(host)) host.toast("请在系统设置中授予文件访问权限");
            return;
        }
        host.toast("正在刷新视频库…");
        rescan(true);
    }

    void rescan() { rescan(false); }

    private void rescan(boolean findMoved) {
        VideoThumbnails.retry();
        ShelfPage library = pages[LIBRARY];
        if (library != null) {
            library.invalidateLibrary();
            if (library != null && active == library) library.loadLibrary(findMoved);
        }
        refreshHistory();
    }

    void reloadFolderBlocks() {
        ShelfPage library = pages[LIBRARY];
        if (library == null) return;
        library.invalidateLibrary();
        if (active == library) library.loadLibrary();
    }

    void showNewFolder() {
        ShelfPage library = pages[LIBRARY];
        if (library != null) {
            library.path.clear();
            library.autoEnteredRoot = false;
            library.clearSearchState();
            library.invalidateLibrary();
        }
        if (library != null && active == library) library.loadLibrary();
        else pager.setCurrentItem(LIBRARY, true);
    }

    void finishEditing() {
        ShelfPage library = pages[LIBRARY];
        if (library != null && library.toolbar != null) library.toolbar.finishEditing();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        for (ShelfPage view : pages) {
            if (view != null) view.request++;
        }
    }

    boolean onBack() {
        return active != null && active.index == LIBRARY && active.back();
    }

    void refresh() {
        refreshHistory();
        if (active.index == LIBRARY && !active.loading && !active.searchLoading) active.refreshLibraryOnReturn();
    }

    private void refreshHistory() {
        recent = new VideoHistorySnapshot(history.entries());
        for (ShelfPage view : pages) if (view != null && view.index != LIBRARY) view.bindHistory();
        pager.refreshShelfChrome();
    }

    private void toggleLayout() {
        settings.setGrid(!settings.grid());
        for (ShelfPage view : pages) if (view != null) view.render();
    }

    private final class ShelfPage extends LinearLayout implements RecentShelfChrome.Source {
        private final int index;
        private final TextView count, sort, layout, empty, emptyAction, headerTitle;
        private final LinearLayout emptyBox;
        private final LibraryToolbar toolbar;
        private final ShelfFolderBar folderBar;
        private final LinearLayout header;
        private final VideoResumeCard resumeCard;
        private String searchQuery = "";
        private boolean searchLoading, searchPartial;
        private Uri returnFolder;
        private Map<String, String> excluded = java.util.Collections.emptyMap();
        private List<Item> allVideos;
        private final ListView list;
        private final GridView grid;
        private final List<Item> contents = new ArrayList<>(), shown = new ArrayList<>(), path = new ArrayList<>();
        private final Rows listRows = new Rows(false), gridRows = new Rows(true);
        private volatile int request;
        private boolean libraryLoaded, loading, readError, needsGlobalPermission, autoEnteredRoot;
        private Map<String, List<Item>> globalFolders;

        ShelfPage(int index) {
            super(host);
            this.index = index;
            setOrientation(VERTICAL);
            setBackgroundColor(Palette.pageBg(host));
            if (index == LIBRARY) {
                count = Ui.text(host, "视频库", 14, Palette.textSub(host));
                sort = Ui.text(host, "", 14, Palette.primary(host));
                LibraryToolbar.bindSort(sort, SORTS, settings::sort, mode -> {
                    settings.setSort(mode);
                    render();
                });
                layout = Ui.text(host, "", 18, Palette.primary(host));
                LibraryToolbar.updateLayoutButton(layout, settings.grid());
                PageMotion.click(layout, v -> VideoShelf.this.toggleLayout());
                TextView choose = Ui.text(host, "选目录", 13, Palette.primary(host));
                choose.setContentDescription("选择视频文件夹");
                PageMotion.click(choose, v -> host.manageVideoFolder());
                toolbar = new LibraryToolbar(host, this, count, sort, layout, choose, this::onSearchQuery);
                toolbar.setSearchHint("搜索视频");
                addView(toolbar, LibraryToolbar.rowParams(host));
                folderBar = new ShelfFolderBar(host, this::back);
                addView(folderBar, new LayoutParams(-1, -2));

                header = null;
                headerTitle = null;
                resumeCard = null;
            } else {
                count = sort = null;
                toolbar = null;
                folderBar = null;
                header = new LinearLayout(host);
                header.setGravity(Gravity.CENTER_VERTICAL);
                headerTitle = Ui.text(host, "", 14, Palette.textSub(host));
                headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
                headerTitle.setSingleLine(true);
                header.addView(headerTitle, new LayoutParams(0, -2, 1f));
                resumeCard = ShelfSwipeOrder.isRecent(index) ? new VideoResumeCard(host, settings) : null;
                if (resumeCard != null) {
                    LayoutParams card = new LayoutParams(0, -1, 1f);
                    card.setMarginEnd(dp(4));
                    header.addView(resumeCard, card);
                }
                layout = action("", VideoShelf.this::toggleLayout);
                header.addView(layout, new LayoutParams(dp(48), -1));
                if (resumeCard != null) {
                    setPadding(0, RecentShelfChrome.heightPx(host), 0, 0);
                } else {
                    LayoutParams bar = new LayoutParams(-1, dp(48));
                    bar.setMargins(dp(16), dp(4), dp(16), 0);
                    addView(header, bar);
                }
            }

            FrameLayout body = new FrameLayout(host);
            list = new ListView(host);
            list.setDivider(new ColorDrawable(android.graphics.Color.TRANSPARENT));
            list.setDividerHeight(dp(10));
            list.setSelector(new ColorDrawable(0));
            list.setAdapter(listRows);
            list.setPadding(dp(20), dp(8), dp(20), dp(index == LIBRARY ? 10 : 22) + Glass.navInsetPx(host));
            grid = new GridView(host);
            if (index == LIBRARY) {
                grid.setNumColumns(2);
                grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
                grid.setHorizontalSpacing(dp(12));
                grid.setVerticalSpacing(dp(14));
                grid.setPadding(dp(16), dp(8), dp(16), dp(14) + Glass.navInsetPx(host));
            } else {
                grid.setNumColumns(GridView.AUTO_FIT);
                grid.setColumnWidth(dp(106));
                grid.setHorizontalSpacing(dp(8));
                grid.setVerticalSpacing(dp(8));
                grid.setPadding(dp(20), dp(8), dp(20), dp(22) + Glass.navInsetPx(host));
            }
            grid.setSelector(new ColorDrawable(0));
            grid.setAdapter(gridRows);
            for (AbsListView view : new AbsListView[]{list, grid}) {
                view.setClipToPadding(false);
                VideoThumbnails.attachScrollPause(view);
                view.setOnItemClickListener((parent, row, position, id) -> open(shown.get(position)));
                view.setOnItemLongClickListener((parent, row, position, id) -> manage(shown.get(position)));
                body.addView(view, new FrameLayout.LayoutParams(-1, -1));
            }
            emptyBox = new LinearLayout(host);
            emptyBox.setOrientation(VERTICAL);
            emptyBox.setGravity(Gravity.CENTER);
            emptyBox.setPadding(dp(24), dp(14), dp(24), dp(72));
            empty = Ui.text(host, "", 14.5f, Palette.textSub(host));
            empty.setGravity(Gravity.CENTER);
            empty.setLineSpacing(dp(4), 1f);
            emptyBox.addView(empty, new LayoutParams(-2, -2));
            emptyAction = Ui.text(host, "", 14f, Palette.onPrimary(host));
            emptyAction.setTypeface(Typeface.DEFAULT_BOLD);
            emptyAction.setGravity(Gravity.CENTER);
            emptyAction.setPadding(dp(22), dp(11), dp(22), dp(11));
            emptyAction.setMinHeight(dp(44));
            emptyAction.setBackground(Ui.touch(host, Palette.primary(host), Palette.press(host), 22));
            emptyAction.setVisibility(GONE);
            LayoutParams actionLp = new LayoutParams(-2, -2);
            actionLp.topMargin = dp(18);
            emptyBox.addView(emptyAction, actionLp);
            body.addView(emptyBox, new FrameLayout.LayoutParams(-1, -1));
            addView(body, new LayoutParams(-1, 0, 1));
            if (toolbar != null) {
                empty.setText("正在读取文件夹…");
                list.setVisibility(GONE);
                grid.setVisibility(GONE);
            } else bindHistory();
        }

        private void onSearchQuery(String q) {
            if (q.equals(searchQuery)) return;
            searchQuery = q;
            updateSearch();
        }

        private void clearSearchState() {
            searchQuery = "";
            if (toolbar != null && toolbar.hasInput()) toolbar.clearSearch();
        }

        @Override public View recentHeader() { return header; }
        @Override public int[] recentCounts() { return recent.counts; }

        void bindHistory() {
            boolean favorite = ShelfSwipeOrder.isFavorites(index);
            contents.clear();
            for (VideoHistory.Entry entry : favorite ? history.favorites() : recent.entries) {
                if (!favorite && !VideoHistorySnapshot.matches(entry, index)) continue;
                Item item = new Item(entry.uri, entry.title, false, 0);
                // Saving new progress already updates the favorite; no need to reread history for every row.
                item.watched = entry;
                item.parent = entry.parent;
                contents.add(item);
            }
            headerTitle.setText(favorite ? "收藏 " + contents.size() + " 部" : "最近 " + recent.entries.size() + " 条");
            if (resumeCard != null) {
                boolean hasResume = contents.size() > 1 && resumeCard.bind(recent.resume);
                if (!hasResume) resumeCard.setVisibility(GONE);
                headerTitle.setVisibility(hasResume ? GONE : VISIBLE);
            }
            render();
        }

        void invalidateLibrary() {
            VideoThumbnails.invalidateFolderCovers();
            ++request;
            globalFolders = null;
            allVideos = null;
            searchLoading = searchPartial = false;
            libraryLoaded = loading = false;
            contents.clear();
            render();
        }

        void loadLibrary() { loadLibrary(false); }

        void refreshLibraryOnReturn() {
            loadLibrary();
            Map<String, List<Item>> snapshot = globalFolders;
            if (snapshot == null || VideoHistory.isDocument(history.tree())) return;
            int token = request;
            IO.execute(() -> {
                for (List<Item> entries : snapshot.values()) {
                    for (Item entry : entries) {
                        if (token != request) return;
                        File file = new File(entry.uri.getPath());
                        if (entry.directory ? file.isDirectory() : file.isFile()) continue;
                        host.runOnUiThread(() -> {
                            if (token != request || snapshot != globalFolders || host.isDestroyed()) return;
                            VideoThumbnails.invalidateFolderCovers();
                            globalFolders = null;
                            loadLibrary();
                        });
                        return;
                    }
                }
            });
        }

        private void loadLibrary(boolean findMoved) {
            int token = ++request;
            libraryLoaded = true;
            contents.clear();
            readError = needsGlobalPermission = loading = searchLoading = searchPartial = false;
            allVideos = null;
            Map<String, String> excluded = this.excluded = blocks.entries();
            Uri tree = history.tree();
            if (!VideoHistory.isDocument(tree)) { refreshGlobal(token, excluded, findMoved); return; }
            Uri rootDocument = VideoDirectory.root(tree);
            if (VideoFolderBlocks.blocks(rootDocument, excluded)) {
                path.clear();
                render();
                return;
            }
            // A blocked ancestor can never leave the browser parked inside its subtree.
            for (int i = 0; i < path.size(); i++) {
                if (VideoFolderBlocks.blocks(path.get(i).uri, excluded)) {
                    path.subList(i, path.size()).clear();
                    break;
                }
            }
            Item folder = path.isEmpty() ? null : path.get(path.size() - 1);
            Uri parent = folder == null ? rootDocument : folder.uri;
            String directory = folder == null ? "" : folder.name;
            boolean addedFolder = folder != null && folder.newlyAdded;
            searchLoading = false;
            loading = true;
            render();
            List<VideoHistory.Entry> saved = findMoved ? savedVideos() : java.util.Collections.emptyList();
            IO.execute(() -> {
                List<Item> result = new ArrayList<>();
                boolean failed = false;
                try {
                    VideoFolderAdditions.Scan scan = folderAdditions.beginScan();
                    result = readTreeFolder(parent, directory, addedFolder, excluded, token, scan);
                    if (token != request) return;
                    scan.save();
                } catch (java.io.IOException | RuntimeException e) { failed = true; }
                final List<Item> loaded = result;
                final boolean error = failed;
                host.runOnUiThread(() -> {
                    if (token != request || host.isDestroyed()) return;
                    loading = false;
                    readError = error;
                    contents.addAll(loaded);
                    updateSearch();
                });
                if (!saved.isEmpty() && token == request) {
                    Map<String, VideoHistory.Entry> missing = missingVideos(saved, token);
                    if (!missing.isEmpty() && token == request) {
                        TreeIndex index = scanTree(rootDocument, "", false, excluded, token);
                        offerMovedVideos(missing, index.files, token);
                    }
                }
            });
        }

        private List<Item> readTreeFolder(Uri parent, String label, boolean addedFolder,
                                          Map<String, String> excluded, int token, VideoFolderAdditions.Scan scan)
                throws java.io.IOException {
            List<VideoDirectory.Child> children = VideoDirectory.children(host, parent, excluded, () -> token != request);
            if (token != request) return java.util.Collections.emptyList();
            Set<String> added = scan.record(parent, children, addedFolder);
            long baseline = Prefs.getSeenAt();
            boolean directAccess = Util.hasAllFiles(host);
            List<Item> result = new ArrayList<>(children.size());
            for (VideoDirectory.Child child : children) {
                Item item = new Item(child.uri, child.name, child.folder, child.modified);
                item.bytes = child.bytes;
                item.parent = parent;
                item.directoryLabel = label;
                item.newlyAdded = added.contains(child.uri.toString()) || (!child.folder && child.modified > baseline);
                if (!child.folder && !item.newlyAdded) {
                    String localPath = directAccess ? LocalDocuments.path(child.uri, false) : null;
                    item.newlyAdded = localPath != null && FileStatCache.refresh(new File(localPath)).changedAfter(baseline);
                }
                result.add(item);
            }
            return result;
        }

        private boolean fullSearch() { return !searchQuery.isEmpty(); }

        private void updateSearch() {
            if (fullSearch() && !loading && !searchLoading && !readError && allVideos == null) {
                if (globalFolders != null) {
                    allVideos = new ArrayList<>();
                    String directory = path.isEmpty() ? null : path.get(path.size() - 1).uri.getPath();
                    for (Map.Entry<String, List<Item>> folder : globalFolders.entrySet()) {
                        String key = folder.getKey();
                        if (directory != null && !key.equals(directory) && !key.startsWith(directory + File.separator)) continue;
                        for (Item item : folder.getValue()) if (!item.directory) allVideos.add(item);
                    }
                } else if (VideoHistory.isDocument(history.tree())) {
                    Item current = path.isEmpty() ? null : path.get(path.size() - 1);
                    loadTreeIndex(current == null ? VideoDirectory.root(history.tree()) : current.uri,
                            current == null ? "" : current.name, current != null && current.newlyAdded);
                }
            }
            render();
        }

        private final class TreeIndex {
            final List<Item> files;
            final boolean incomplete;
            TreeIndex(List<Item> files, boolean incomplete) { this.files = files; this.incomplete = incomplete; }
        }

        private TreeIndex scanTree(Uri directory, String label, boolean addedFolder,
                                   Map<String, String> excluded, int token) {
            List<Item> files = new ArrayList<>();
            java.util.ArrayDeque<Item> queue = new java.util.ArrayDeque<>();
            java.util.Set<Uri> visited = new java.util.HashSet<>();
            VideoFolderAdditions.Scan scan = folderAdditions.beginScan();
            Item first = new Item(directory, "", true, 0);
            first.directoryLabel = label;
            first.newlyAdded = addedFolder;
            queue.add(first);
            int folders = 0;
            boolean partial = false;
            while (!queue.isEmpty() && files.size() < 20000 && folders < 20000 && token == request) {
                Item dir = queue.removeFirst();
                if (!visited.add(dir.uri)) continue;
                folders++;
                try {
                    for (Item entry : readTreeFolder(dir.uri, dir.directoryLabel, dir.newlyAdded, excluded, token, scan)) {
                        if (entry.directory) {
                            entry.directoryLabel = dir.directoryLabel.isEmpty() ? entry.name : dir.directoryLabel + "/" + entry.name;
                            if (queue.size() < 20000) queue.addLast(entry); else partial = true;
                        } else {
                            if (files.size() >= 20000) { partial = true; break; }
                            files.add(entry);
                        }
                    }
                } catch (java.io.IOException | RuntimeException ignored) { partial = true; }
            }
            if (token == request) scan.save();
            boolean incomplete = partial || !queue.isEmpty();
            return new TreeIndex(files, incomplete);
        }

        private void loadTreeIndex(Uri directory, String label, boolean addedFolder) {
            searchLoading = true;
            int token = request;
            Map<String, String> excluded = blocks.entries();
            IO.execute(() -> {
                TreeIndex index = scanTree(directory, label, addedFolder, excluded, token);
                host.runOnUiThread(() -> {
                    if (token != request || host.isDestroyed()) return;
                    allVideos = index.files;
                    searchPartial = index.incomplete;
                    searchLoading = false;
                    render();
                });
            });
        }

        private List<VideoHistory.Entry> savedVideos() {
            List<VideoHistory.Entry> saved = history.entries();
            saved.addAll(history.favorites());
            return saved;
        }

        private Map<String, VideoHistory.Entry> missingVideos(List<VideoHistory.Entry> saved, int token) {
            Map<String, VideoHistory.Entry> missing = new LinkedHashMap<>();
            Map<String, Boolean> checked = new java.util.HashMap<>();
            Context app = host.getApplicationContext();
            boolean localAccess = Util.hasAllFiles(app);
            for (VideoHistory.Entry entry : saved) {
                if (token != request) break;
                String key = VideoFolderBlocks.key(entry.uri);
                if (checked.containsKey(key)) continue;
                checked.put(key, Boolean.TRUE);
                if (VideoHistory.isUnavailable(app, entry.uri, localAccess)) missing.put(key, entry);
            }
            return missing;
        }

        private void offerMovedVideos(Map<String, VideoHistory.Entry> missing, List<Item> files, int token) {
            if (missing.isEmpty() || request != token) return;
            Map<String, List<Item>> byName = new java.util.HashMap<>();
            for (Item item : files) byName.computeIfAbsent(item.name.toLowerCase(Locale.ROOT), ignored -> new ArrayList<>()).add(item);
            Map<VideoHistory.Entry, List<Item>> matches = new LinkedHashMap<>();
            for (VideoHistory.Entry old : missing.values()) {
                List<Item> options = byName.get(old.title.toLowerCase(Locale.ROOT));
                if (options != null) {
                    List<Item> valid = new ArrayList<>();
                    for (Item item : options) if (!VideoHistory.same(old.uri, item.uri)) valid.add(item);
                    if (!valid.isEmpty()) matches.put(old, valid);
                }
            }
            if (!matches.isEmpty()) host.runOnUiThread(() -> {
                if (token == request && host.showingShelf(MainActivity.VIDEO_TAB)) showMovedVideos(matches);
            });
        }

        private void showMovedVideos(Map<VideoHistory.Entry, List<Item>> matches) {
            List<VideoHistory.Entry> old = new ArrayList<>(matches.keySet());
            String[] labels = old.stream().map(entry -> entry.title + " · " + matches.get(entry).size() + " 个同名候选")
                    .toArray(String[]::new);
            AppDialogs.builder(host).setTitle("发现可能移动的视频")
                    .setItems(labels, (dialog, which) -> chooseMovedVideo(old.get(which), matches.get(old.get(which))))
                    .setNegativeButton("稍后", null).show();
        }

        private void chooseMovedVideo(VideoHistory.Entry old, List<Item> choices) {
            String[] labels = choices.stream().map(item -> item.name + "\n" + VideoDirectory.pathLabel(item.directoryLabel)).toArray(String[]::new);
            AppDialogs.builder(host).setTitle("确认原视频的新位置")
                    .setItems(labels, (dialog, which) -> {
                        Item item = choices.get(which);
                        AppDialogs.builder(host).setTitle("确认关联视频？")
                                .setMessage(labels[which] + "\n\n同名不一定是同一个视频，请确认。关联后保留进度与收藏。")
                                .setPositiveButton("确认关联", (d, w) -> {
                                    if (history.move(old.uri, item.uri, item.name, item.parent)) {
                                        refreshHistory();
                                        host.toast("已接回视频进度和收藏，可在最近继续观看");
                                    } else host.toast("未能更新视频位置，请重新刷新或手动定位");
                                }).setNegativeButton("取消", null).show();
                    }).setNegativeButton("取消", null).show();
        }

        private void refreshGlobal(int token, Map<String, String> excluded, boolean findMoved) {
            if (!Util.hasAllFiles(host)) {
                globalFolders = null;
                allVideos = null;
                path.clear();
                needsGlobalPermission = true;
                render();
                return;
            }
            if (globalFolders != null) { showGlobalFolder(); return; }
            loading = true;
            render();
            android.content.Context app = host.getApplicationContext();
            List<VideoHistory.Entry> saved = findMoved ? savedVideos() : java.util.Collections.emptyList();
            IO.execute(() -> {
                if (token != request) return;
                Map<String, List<Item>> result = new LinkedHashMap<>();
                boolean failed = false;
                try {
                    List<File> roots = Util.sharedStorageRoots(app);
                    List<File> files = Util.scanFiles(roots, name -> VideoFormats.accepts(name, null), new Util.ScanProgress() {
                        @Override public void onProgress(int files, int dirs, String dir) { }
                        @Override public boolean cancelled() { return token != request; }
                        @Override public boolean skipDirectory(File folder) {
                            return VideoFolderBlocks.blocksPath(folder.getAbsolutePath(), excluded);
                        }
                    });
                    if (token != request) return;
                    Map<String, Item> dirItems = new java.util.HashMap<>();
                    java.util.Set<String> volumes = new java.util.HashSet<>();
                    for (File root : roots) volumes.add(root.getAbsolutePath());
                    for (File file : files) {
                        if (token != request) return;
                        File parent = file.getParentFile();
                        if (parent == null) continue;
                        String key = folderKey(parent, roots.get(0));
                        Item videoEntry = videoFile(file);
                        result.computeIfAbsent(key, ignored -> new ArrayList<>()).add(videoEntry);
                        for (File dir = parent; dir != null && !folderKey(dir, roots.get(0)).isEmpty(); dir = dir.getParentFile()) {
                            String id = folderKey(dir, roots.get(0));
                            boolean volume = volumes.contains(id);
                            File above = dir.getParentFile();
                            String parentKey = volume || above == null ? TOP : folderKey(above, roots.get(0));
                            Item folderItem = dirItems.get(id);
                            if (folderItem == null) {
                                boolean topLevel = TOP.equals(parentKey);
                                folderItem = new Item(Uri.fromFile(dir), PdfGrouping.shortName(id, topLevel), true, 0);
                                dirItems.put(id, folderItem);
                                result.computeIfAbsent(parentKey, ignored -> new ArrayList<>()).add(folderItem);
                            }
                            if (folderItem.coverUri == null) {
                                folderItem.coverUri = videoEntry.uri;
                                folderItem.coverModified = videoEntry.modified;
                            }
                            folderItem.videoCount++;
                            if (volume) break;
                        }
                    }
                } catch (RuntimeException e) { failed = true; }
                final boolean error = failed;
                host.runOnUiThread(() -> {
                    if (token != request || host.isDestroyed()) return;
                    loading = false;
                    readError = error;
                    if (error) render();
                    else { globalFolders = result; showGlobalFolder(); }
                });
                if (!error && !saved.isEmpty() && token == request) {
                    Map<String, VideoHistory.Entry> missing = missingVideos(saved, token);
                    if (!missing.isEmpty()) {
                        List<Item> files = new ArrayList<>();
                        for (List<Item> items : result.values()) for (Item item : items) if (!item.directory) files.add(item);
                        offerMovedVideos(missing, files, token);
                    }
                }
            });
        }

        private Item videoFile(File file) {
            FileStatCache.Stat stat = FileStatCache.refresh(file);
            Item item = new Item(Uri.fromFile(file), file.getName(), false, stat.lastModified);
            item.bytes = stat.length;
            item.newlyAdded = stat.changedAfter(Prefs.getSeenAt());
            item.parent = VideoDirectory.parentOf(item.uri);
            item.directoryLabel = file.getParent();
            return item;
        }

        private String folderKey(File folder, File primary) {
            return folder.equals(primary) ? TOP : folder.getAbsolutePath();
        }

        private void showGlobalFolder() {
            while (!path.isEmpty() && !globalFolders.containsKey(path.get(path.size() - 1).uri.getPath()))
                path.remove(path.size() - 1);
            if (path.isEmpty() && !autoEnteredRoot) {
                autoEnteredRoot = true;
                String curKey = TOP;
                while (true) {
                    List<Item> level = globalFolders.get(curKey);
                    if (level != null && level.size() == 1 && level.get(0).directory) {
                        Item only = level.get(0);
                        path.add(only);
                        curKey = only.uri.getPath();
                    } else break;
                }
            }
            String key = path.isEmpty() ? TOP : path.get(path.size() - 1).uri.getPath();
            List<Item> entries = globalFolders.get(key);
            if (entries != null) contents.addAll(entries);
            updateSearch();
        }

        private void render() {
            shown.clear();
            String query = index == LIBRARY ? searchQuery.toLowerCase(Locale.ROOT) : "";
            boolean across = index == LIBRARY && fullSearch();
            List<Item> base = across ? (allVideos == null ? java.util.Collections.emptyList() : allVideos) : contents;
            for (Item item : base) if (item.name.toLowerCase(Locale.ROOT).contains(query)) shown.add(item);
            int sortMode = settings.sort();
            if (index == LIBRARY) shown.sort((a, b) -> {
                if (a.directory != b.directory) return a.directory ? -1 : 1;
                int bySort = a.directory ? 0 : sortMode == 1 ? Long.compare(b.modified, a.modified)
                        : sortMode == 2 ? VideoFormats.extension(a.name).compareTo(VideoFormats.extension(b.name))
                        : sortMode == 3 ? Long.compare(b.bytes, a.bytes) : 0;
                return bySort != 0 ? bySort : Util.naturalCompare(a.name, b.name);
            });
            if (folderBar != null) {
                StringBuilder breadcrumb = new StringBuilder("视频库");
                for (Item directory : path) breadcrumb.append(" / ").append(directory.name);
                folderBar.show(path.isEmpty() ? null : breadcrumb.toString());
                if (across) {
                    count.setText((searchPartial ? "部分结果 · " : "找到 ") + shown.size() + " 部");
                } else if (globalFolders != null) {
                    int videos = 0;
                    for (Item item : shown) videos += item.directory ? item.videoCount : 1;
                    count.setText("视频库 " + videos + " 部");
                } else {
                    count.setText("视频库 " + shown.size() + " 项");
                }
            }
            if (sort != null) sort.setText("排序：" + SORTS[sortMode]);
            boolean gridMode = settings.grid();
            LibraryToolbar.updateLayoutButton(layout, gridMode);
            if (index != LIBRARY) layout.setVisibility(shown.isEmpty() ? GONE : VISIBLE);
            list.setVisibility(!shown.isEmpty() && !gridMode ? VISIBLE : GONE);
            grid.setVisibility(!shown.isEmpty() && gridMode ? VISIBLE : GONE);
            boolean hasBlocks = index == LIBRARY && !blocks.entries().isEmpty();
            empty.setText(ShelfSwipeOrder.isRecent(index) ? recent.emptyMessage(index) : ShelfSwipeOrder.isFavorites(index)
                    ? "还没有收藏的视频\n播放时点星标即可收藏" : loading ? "正在读取文件夹…"
                    : readError ? "无法读取目录\n点右上角刷新，或重新选择视频文件夹"
                    : needsGlobalPermission ? "需要存储权限才能扫描本机视频\n也可以点「选目录」只读取一个文件夹"
                    : across && searchLoading ? "正在搜索视频…"
                    : across && searchPartial && !query.isEmpty() ? "未找到匹配视频（部分目录未能读取）"
                    : !query.isEmpty() ? "没有匹配的视频"
                    : hasBlocks ? "没有可显示的视频\n可在「更多 → 书库与扫描 → 视频屏蔽文件夹」恢复"
                    : path.isEmpty() && !VideoHistory.isDocument(history.tree()) ? "共享存储中没有找到视频"
                    : "此文件夹没有发现视频");
            if (shown.isEmpty()) {
                if (needsGlobalPermission) {
                    emptyAction.setText("去授权");
                    emptyAction.setOnClickListener(v -> {
                        if (!Util.requestScanPermission(host)) host.toast("请在系统设置中授予文件访问权限");
                    });
                    emptyAction.setVisibility(VISIBLE);
                } else if (ShelfSwipeOrder.isFavorites(index)
                        || (ShelfSwipeOrder.isRecent(index) && recent.entries.isEmpty())) {
                    emptyAction.setText("去视频库");
                    emptyAction.setOnClickListener(v -> selectTab(2));
                    emptyAction.setVisibility(VISIBLE);
                } else if (readError) {
                    emptyAction.setText("选择目录");
                    emptyAction.setOnClickListener(v -> host.manageVideoFolder());
                    emptyAction.setVisibility(VISIBLE);
                } else {
                    emptyAction.setVisibility(GONE);
                }
            } else {
                emptyAction.setVisibility(GONE);
            }
            emptyBox.setVisibility(shown.isEmpty() ? VISIBLE : GONE);
            listRows.notifyDataSetChanged();
            gridRows.notifyDataSetChanged();
            if (!loading && returnFolder != null) {
                for (int i = 0; i < shown.size(); i++) if (returnFolder.equals(shown.get(i).uri)) {
                    (gridMode ? grid : list).setSelectionFromTop(i, 0);
                    break;
                }
                returnFolder = null;
            }
        }

        private boolean back() {
            if (!path.isEmpty()) {
                finishEditing();
                returnFolder = path.remove(path.size() - 1).uri;
                clearSearchState();
                loadLibrary();
                return true;
            }
            if (toolbar == null || !toolbar.hasInput()) return false;
            toolbar.clearSearch();
            return true;
        }

        private void open(Item item) {
            finishEditing();
            if (item.directory) {
                returnFolder = null;
                path.add(item);
                clearSearchState();
                loadLibrary();
                list.setSelection(0);
                grid.setSelection(0);
            } else VideoActivity.open(host, item.uri, item.parent);
        }

        private boolean manage(Item item) {
            if (item.directory) {
                AppDialogs.builder(host).setTitle(item.name)
                        .setItems(new String[]{"屏蔽此文件夹"}, (dialog, action) -> {
                            String key = VideoFolderBlocks.key(item.uri);
                            if (blocks.entries().containsKey(key)) return;
                            blocks.add(key, item.name);
                            host.videoFolderBlocksChanged();
                            host.showUndo("已屏蔽「" + item.name + "」", () -> {
                                blocks.remove(key);
                                host.videoFolderBlocksChanged();
                            });
                        }).setNegativeButton("取消", null).show();
                return true;
            }
            boolean starred = history.isFavorite(item.uri);
            String favorite = starred ? "取消收藏" : "加入收藏";
            List<String> options = new ArrayList<>();
            options.add(favorite);
            options.add("文件信息");
            if (ShelfSwipeOrder.isRecent(index)) options.add("移出最近");
            VideoHistory.Entry watched = history.find(item.uri);
            if (watched != null && watched.finished) options.add("标为在看");
            AppDialogs.builder(host).setTitle(item.name).setItems(options.toArray(new String[0]), (dialog, index) -> {
                if (index == 1) {
                    int duration = item.watched == null ? 0 : item.watched.duration;
                    VideoFileInfo.show(host, item.uri, item.name, duration > 0 ? "时长：" + VideoHistory.time(duration) : "", d -> { });
                    return;
                }
                String selected = options.get(index);
                if ("标为在看".equals(selected)) {
                    if (history.clearCompletion(item.uri)) host.toast("已标为在看");
                } else if ("移出最近".equals(selected)) history.remove(item.uri);
                else {
                    VideoHistory.Entry entry = history.find(item.uri);
                    if (entry == null || !entry.uri.equals(item.uri)) entry = new VideoHistory.Entry(item.uri, item.name,
                            entry == null ? 0 : entry.position, entry == null ? 0 : entry.duration,
                            entry != null && entry.finished, item.parent);
                    if (!history.toggleFavorite(entry)) host.toast("无法保存该视频的访问权限");
                }
                refreshHistory();
            }).show();
            return true;
        }

        private final class Rows extends BaseAdapter {
            final boolean tile;
            Rows(boolean tile) { this.tile = tile; }
            @Override public int getCount() { return shown.size(); }
            @Override public Item getItem(int pos) { return shown.get(pos); }
            @Override public long getItemId(int pos) { return pos; }
            @Override public int getViewTypeCount() { return tile ? 1 : 2; }
            @Override public int getItemViewType(int pos) { return wide(getItem(pos)) ? 1 : 0; }
            private boolean wide(Item item) { return index != LIBRARY && !tile && !item.directory && settings.thumbnails(); }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                Item item = getItem(pos);
                boolean isLibraryRow = index == LIBRARY && !tile;
                Row row = convert instanceof Row ? (Row) convert : new Row(tile, wide(item), isLibraryRow, index == LIBRARY);
                row.bind(item, excluded, index == LIBRARY && fullSearch());
                return row;
            }
        }

    }

    private final class Row extends LinearLayout {
        final TextView cover, name, subtitle, location, duration, format, chevron;
        final TextView newBadge;
        final ImageView thumbnail, folderGlyph, folderBadge;
        final PageMotion.Progress progress;
        final boolean libraryRow;
        final boolean libraryPage;
        Item bound;
        Row(boolean tile, boolean wide, boolean libraryRow, boolean libraryPage) {
            super(host);
            this.libraryRow = libraryRow;
            this.libraryPage = libraryPage;
            boolean portrait = tile || wide;
            setOrientation(portrait ? VERTICAL : HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            if (libraryRow) {
                setPadding(dp(13), dp(10), dp(13), dp(10));
                Ui.shelfCard(this, false, 16);
                setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            } else if (tile && libraryPage) {
                setPadding(dp(8), dp(8), dp(8), dp(10));
                Ui.shelfCard(this, false, 12);
                setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            } else {
                if (!wide) setPadding(dp(10), dp(8), dp(10), dp(8));
                Ui.shelfCard(this, false, 18);
                setLayoutParams(new AbsListView.LayoutParams(-1, tile ? dp(151) : -2));
                setMinimumHeight(dp(70));
            }
            FrameLayout preview = wide ? new WidePreview(host) : new FrameLayout(host);
            UiPreset preset = Palette.preset(host);
            boolean dark = Palette.dark(host);
            android.graphics.drawable.GradientDrawable backdrop = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    new int[]{preset.coverStart(dark), preset.coverEnd(dark)});
            backdrop.setCornerRadius(wide ? 0 : dp(libraryRow ? 8 : 9));
            preview.setBackground(backdrop);
            preview.setClipToOutline(true);
            preview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            cover = Ui.text(host, "", libraryRow ? 10 : 11, 0xfffdfcf3);
            cover.setGravity(Gravity.CENTER);
            preview.addView(cover, new FrameLayout.LayoutParams(-1, -1));
            folderGlyph = Ui.icon(host, R.drawable.ic_folder, 0xdcfdfcf3, libraryRow ? 22 : 26, libraryRow ? 40 : 48);
            folderGlyph.setVisibility(GONE);
            preview.addView(folderGlyph, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            thumbnail = new ImageView(host);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
            folderBadge = Ui.icon(host, R.drawable.ic_folder, 0xfffdfcf3, 13, 22);
            folderBadge.setBackground(Ui.rect(0x9e1b231d, dp(6)));
            folderBadge.setVisibility(GONE);
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.BOTTOM | Gravity.START);
            badgeLp.setMargins(dp(4), dp(4), dp(4), dp(4));
            preview.addView(folderBadge, badgeLp);
            if (libraryPage) {
                newBadge = Ui.newBadge(host);
                newBadge.setId(R.id.badge_new);
                FrameLayout.LayoutParams newLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
                newLp.setMargins(dp(4), dp(4), dp(4), dp(4));
                preview.addView(newBadge, newLp);
            } else newBadge = null;
            if (wide) {
                preview.addView(new ControlPulse(host, 0xfff5f2e2, 42, 21, 3200),
                        new FrameLayout.LayoutParams(dp(66), dp(66), Gravity.CENTER));
                ImageView play = Ui.icon(host, R.drawable.ic_play, 0xfffdfcf3, 21, 42);
                play.setBackground(Ui.rect(0x9220261f, dp(21)));
                preview.addView(play, new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER));
                format = previewBadge(preview, Gravity.TOP | Gravity.START);
                duration = previewBadge(preview, Gravity.BOTTOM | Gravity.END);
                PageMotion.coverHover(preview, 7f);
            } else { duration = null; format = null; }
            LayoutParams previewLp = new LayoutParams(
                    portrait ? -1 : dp(libraryRow ? 56 : 78),
                    wide ? -2 : tile ? dp(libraryPage ? 92 : 66) : dp(libraryRow ? 44 : 46));
            if (libraryRow) previewLp.setMarginEnd(dp(12));
            addView(preview, previewLp);
            LinearLayout texts = new LinearLayout(host);
            texts.setOrientation(VERTICAL);
            texts.setPaddingRelative(wide ? dp(13) : (tile || libraryRow) ? 0 : dp(10), portrait ? dp(9) : 0,
                    wide ? dp(13) : 0, wide ? dp(13) : 0);
            name = Ui.title(host, "", libraryRow ? 14f : (tile && libraryPage ? 13f : 14.5f));
            if (!libraryRow) name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setMaxLines(2);
            name.setEllipsize(libraryRow ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
            texts.addView(name);
            subtitle = Ui.text(host, "", libraryRow ? 11f : (tile && libraryPage ? 11f : 12f), Palette.textSub(host));
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(libraryRow ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
            subtitle.setPadding(0, dp(4), 0, 0);
            texts.addView(subtitle);
            location = Ui.text(host, "", 10.5f, Palette.textSub(host));
            location.setSingleLine(true);
            location.setEllipsize(TextUtils.TruncateAt.START);
            texts.addView(location);
            progress = wide ? new PageMotion.Progress(host, Palette.surface(host), Palette.primary(host), false) : null;
            if (progress != null) {
                LayoutParams bar = new LayoutParams(-1, dp(5));
                bar.topMargin = dp(9);
                texts.addView(progress, bar);
            }
            addView(texts, portrait ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
            if (libraryRow) {
                chevron = Ui.text(host, "›", 20, Palette.textSub(host));
                chevron.setPadding(dp(8), 0, 0, 0);
                chevron.setVisibility(GONE);
                chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(chevron);
            } else {
                chevron = null;
            }
        }

        private TextView previewBadge(FrameLayout holder, int gravity) {
            TextView badge = Ui.text(host, "", 11f, 0xfff2efdf);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setPadding(dp(7), dp(4), dp(7), dp(4));
            badge.setBackground(Ui.rect(0xb622291f, dp(6)));
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(-2, -2, gravity);
            corner.setMargins(dp(10), dp(9), dp(10), dp(9));
            holder.addView(badge, corner);
            return badge;
        }
        void bind(Item item, Map<String, String> excluded, boolean searching) {
            String type = item.directory ? "文件夹" : VideoFormats.extension(item.name).toUpperCase(Locale.ROOT);
            if (type.isEmpty()) type = "视频";
            cover.setText(item.directory || format != null ? "" : type);
            folderGlyph.setVisibility(item.directory ? VISIBLE : GONE);
            folderBadge.setVisibility(item.directory ? VISIBLE : GONE);
            if (format != null) format.setText(type);
            if (item.directory && item.coverUri != null) {
                VideoThumbnails.bind(thumbnail, item.coverUri, item.coverModified, settings.thumbnails());
            } else if (item.directory) {
                VideoThumbnails.bindFolder(thumbnail, item.uri, excluded, settings.thumbnails());
            } else {
                VideoThumbnails.bind(thumbnail, item.uri, item.modified, settings.thumbnails());
            }
            if (chevron != null) chevron.setVisibility(item.directory ? VISIBLE : GONE);
            name.setText(item.name);
            if (newBadge != null) {
                boolean showNew = !item.directory && item.newlyAdded && history.openedAt(item.uri) == 0
                        && VideoHistory.lookup(recent.entries, item.uri) == null;
                Ui.bindNewBadge(newBadge, showNew);
            }
            bound = item;
            bindSubtitle(item, type, searching);
            if (item.watched != null && item.bytes < 0) loadSize(item, type);
        }

        private void loadSize(Item item, String type) {
            item.sizeTarget = new WeakReference<>(this);
            if (item.sizeRequested) return;
            item.sizeRequested = true;
            Context app = host.getApplicationContext();
            FileMetadata.loadSize(() -> VideoFileInfo.size(app, item.uri), bytes -> {
                item.bytes = bytes;
                Row row = item.sizeTarget.get();
                item.sizeTarget = null;
                if (row != null && row.bound == item && !row.isHostDestroyed()) row.bindSubtitle(item, type, false);
            });
        }

        private boolean isHostDestroyed() { return host.isDestroyed(); }

        private void bindSubtitle(Item item, String type, boolean searching) {
            if (type.isEmpty()) type = "视频";
            String info;
            if (item.directory) {
                info = item.videoCount > 0 ? item.videoCount + " 个视频" : "文件夹";
            } else {
                info = item.bytes < 0 ? type : Util.size(item.bytes) + " · " + type;
                if (libraryPage && !searching && item.directoryLabel != null && !item.directoryLabel.isEmpty()) {
                    String folderName = PdfGrouping.shortName(item.directoryLabel, false);
                    if (!folderName.isEmpty()) info += " · " + folderName;
                }
            }
            VideoHistory.Entry seen = item.watched;
            if (seen != null) {
                if (seen.finished) info += " · 已看完";
                if (seen.position > 0) info += " · 续播 " + VideoHistory.time(seen.position);
                if (seen.duration > 0) info += (seen.position > 0 ? " / " : " · ") + VideoHistory.time(seen.duration);
            }
            subtitle.setText(info);
            if (progress != null) {
                boolean knownDuration = seen != null && seen.duration > 0;
                duration.setVisibility(knownDuration ? VISIBLE : GONE);
                if (knownDuration) duration.setText(VideoHistory.time(seen.duration));
                int percent = seen == null ? -1 : VideoCompletion.percent(seen.position, seen.duration, seen.finished);
                progress.setVisibility(percent >= 0 ? VISIBLE : GONE);
                progress.setFraction(Math.max(0, percent) / 100f);
            }
            String folder = item.directoryLabel == null ? "" : VideoDirectory.pathLabel(item.directoryLabel);
            boolean showPath = searching && !folder.isEmpty();
            location.setVisibility(showPath ? VISIBLE : GONE);
            if (showPath) location.setText(folder);
            setContentDescription(item.name + "，" + Util.speakable(info)
                    + (item.directory ? "，文件夹" : "") + (showPath ? "，" + folder : "")
                    + (newBadge != null && newBadge.getVisibility() == VISIBLE ? "，新" : ""));
        }
    }

    private static final class WidePreview extends FrameLayout {
        WidePreview(Context context) { super(context); }

        @Override protected void onMeasure(int width, int height) {
            int pixels = MeasureSpec.getSize(width);
            int cardHeight = Math.min(Ui.dp(getContext(), 260), Math.round(pixels * 8.6f / 16f));
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(cardHeight, MeasureSpec.EXACTLY));
        }
    }

    private int dp(float n) { return Ui.dp(host, n); }
    int workspaceTab() { return ShelfSwipeOrder.tab(pager.getCurrentItem()); }
    void selectWorkspaceTab(int tab) { selectTab(tab); }

}
