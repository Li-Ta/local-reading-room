package com.rita.pdftool;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 主界面：PDF、漫画、小说、视频和更多设置。
 */
public class MainActivity extends BaseActivity {

    private static final AppUpdates updates = new AppUpdates();
    private SwipePager content;
    private LinearLayout navBar;
    private WorkspaceView workspace;
    private SmartLibrary activeCheck;

    void showSmartLibrary() {
        if (activeCheck != null) activeCheck.close();
        new SmartLibrary(this).start();
    }

    void checkingLibrary(SmartLibrary check) { activeCheck = check; }

    void libraryFilesChanged(int kinds) {
        if ((kinds & (1 << LibraryInventory.VIDEO)) != 0) {
            VideoShelf video = findPage(VideoShelf.class);
            if (video != null) video.rescan();
        }
        if ((kinds & (1 << Prefs.SCOPE_PDF)) != 0) {
            HomeView home = findPage(HomeView.class);
            if (home != null) home.refresh();
        }
        if ((kinds & (1 << Prefs.SCOPE_COMIC)) != 0) {
            ComicBase comic = findPage(ComicBase.class);
            if (comic != null) comic.refreshIfStale();
        }
        if ((kinds & (1 << Prefs.SCOPE_NOVEL)) != 0) {
            NovelBase novel = findPage(NovelBase.class);
            if (novel != null) novel.refreshIfStale();
        }
        if (workspace != null) workspace.refresh();
        refreshMorePane();
    }

    @Override protected void onDestroy() {
        if (activeCheck != null) activeCheck.close();
        super.onDestroy();
    }
    private int current = 0;

    /** 「已排除 / 撤销」提示条（1.12.7 新增，懒显示；见 {@link #showUndo}） */
    private View undoBar;
    /** 当前挂在提示条上的撤销动作；null 表示没显示 */
    private Runnable undoAction;
    /** 提示条自动消失的计时器（每次显示都重置） */
    private final Handler undoHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideUndoTask = () -> hideUndo();

    /** 根层「再按一次退出」的判定窗口（毫秒）。2 秒：够看清提示，又不至于让人干等 */
    private static final long EXIT_CONFIRM_MS = 2000L;
    /** 上一次在根层按返回的时刻（uptimeMillis）；0 = 没有待生效的退出 */
    private long lastRootBackAt = 0L;
    /** 「再按一次退出」的提示；连按复用一条，不让 Toast 叠罗汉 */
    private Toast exitHint;

    /** 系统文件选择器请求码 */
    public static final int REQ_PICK_PDF = 1001;
    /** API 23~29 的「读外部存储」运行时权限请求码 */
    public static final int REQ_STORAGE_PERM = 1002;
    /** 保存备份文件（系统「创建文档」） */
    public static final int REQ_BACKUP_SAVE = 1003;
    /** 读取备份文件（系统「打开文档」） */
    public static final int REQ_BACKUP_LOAD = 1004;

    private static final int PICK_NOVEL = 1005, PICK_COMIC = 1006, PICK_RELINK_ROOT = 1007;

    private static final int PICK_VIDEO = 1008, PICK_VIDEO_TREE = 1009, PICK_VIDEO_RELINK = 1032, PICK_VIDEO_RELINK_TREE = 1033;
    private static final int PICK_DEFAULT_NOVEL_FONT = 1034;
    private NovelStylePanel defaultNovelStyle;
    private boolean appearanceGlow;
    private String videoRelinkKey;

    void pickVideo() {
        // https://developer.android.com/training/data-storage/shared/documents-files#open-file
        // 部分文件管理器把 AVI、RM 等标成通用二进制，不能只筛 video/*。
        launchPicker(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true), PICK_VIDEO);
    }

    void pickVideoFolder() {
        launchPicker(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true), PICK_VIDEO_TREE);
    }

    void manageVideoFolder() {
        VideoHistory history = new VideoHistory(this);
        if (!VideoHistory.isDocument(history.tree())) { pickVideoFolder(); return; }
        AppDialogs.builder(this).setTitle("视频库目录")
                .setItems(new String[]{"更换目录", "恢复全局扫描"}, (dialog, which) -> {
                    if (which == 0) pickVideoFolder();
                    else AppDialogs.builder(this).setTitle("恢复视频全局扫描？")
                            .setMessage("取消关联后，授权即可扫描共享存储。不删除文件，也不清除最近和收藏。")
                            .setNegativeButton("返回", null)
                            .setPositiveButton("恢复全局扫描", (d, w) -> {
                                history.clearTree();
                                videoFolderChanged();
                            }).show();
                }).show();
    }

    void showVideoRelink() {
        new Thread(() -> {
            VideoBackup backup = new VideoBackup(getApplicationContext());
            java.util.Map<String, VideoBackup.Record> pending = backup.pending();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) presentVideoRelink(backup, pending);
            });
        }, "video-pending").start();
    }

    private void presentVideoRelink(VideoBackup backup, java.util.Map<String, VideoBackup.Record> pending) {
        if (pending.isEmpty()) {
            AppDialogs.builder(this).setTitle("重新关联视频").setMessage("没有待关联的视频记录。换机后请先导入备份。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        String[] keys = pending.keySet().toArray(new String[0]);
        String[] names = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            VideoBackup.Record record = pending.get(keys[i]);
            names[i] = record.title + " · " + (record.finished ? "已看完" : VideoHistory.time(record.position))
                    + (record.favorite ? " · 收藏" : "");
        }
        AppDialogs.builder(this).setTitle("重新关联视频").setItems(names, (d, i) -> {
            VideoBackup.Record record = pending.get(keys[i]);
            AppDialogs.builder(this).setTitle(record.title).setMessage("请选择新手机上的同一个视频。\n\n旧位置：" + record.hint)
                    .setPositiveButton("选择视频", (confirm, which) -> {
                        videoRelinkKey = keys[i];
                        launchPicker(VideoBackup.pickVideo(), PICK_VIDEO_RELINK);
                    }).setNeutralButton("移除待关联记录", (confirm, which) -> {
                        new Thread(() -> {
                            try {
                                backup.forget(keys[i]);
                                runOnUiThread(() -> {
                                    if (isFinishing() || isDestroyed()) return;
                                    refreshMorePane();
                                    showVideoRelink();
                                });
                            } catch (org.json.JSONException | RuntimeException e) {
                                videoPickerError("未能移除记录");
                            }
                        }, "video-forget").start();
                    }).setNegativeButton("取消", null).show();
        }).setNegativeButton("关闭", null).setNeutralButton("扫描目录", (d, w) -> {
            // https://developer.android.com/training/data-storage/shared/documents-files#grant-access-directory
            launchPicker(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true), PICK_VIDEO_RELINK_TREE);
        }).show();
    }

    void onVideoBackupLinked() {
        videoHistoryChanged();
        refreshMorePane();
    }

    void videoHistoryChanged() {
        VideoShelf shelf = findPage(VideoShelf.class);
        if (shelf != null) shelf.refresh();
        if (workspace != null) workspace.refresh();
    }

    private void videoPickerError(String message) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) toast(message);
        });
    }

    // A provider can block on both DISPLAY_NAME and MIME type, even for a local document.
    private void handlePickedVideo(Uri uri, String key) {
        new Thread(() -> {
            try {
                android.content.Context app = getApplicationContext();
                String name = LocalDocuments.displayName(app, uri);
                if (!VideoBackup.isVideo(app, uri, name)) {
                    videoPickerError("请选择本地视频文件");
                    return;
                }
                if (key == null) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) VideoActivity.open(this, uri);
                    });
                    return;
                }
                VideoBackup backup = new VideoBackup(app);
                VideoBackup.Record record = backup.pending().get(key);
                if (record == null) { videoPickerError("待关联记录已变更"); return; }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    AppDialogs.builder(this).setTitle("确认关联视频")
                            .setMessage(record.title + "\n→ " + name + "\n\n只恢复记录，不移动或修改文件。")
                            .setPositiveButton("确认关联", (d, which) -> linkVideo(backup, key, uri, name))
                            .setNegativeButton("取消", null).show();
                });
            } catch (RuntimeException failure) { videoPickerError("无法读取视频信息，请重新选择"); }
        }, "video-inspect").start();
    }

    private void linkVideo(VideoBackup backup, String key, Uri uri, String name) {
        new Thread(() -> {
            try {
                if (!backup.link(key, uri, VideoDirectory.parentOf(uri), name)) {
                    videoPickerError("未能关联，请检查访问权限或最近记录容量，原记录仍保留");
                    return;
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    onVideoBackupLinked();
                    toast("已恢复视频记录");
                    showVideoRelink();
                });
            } catch (org.json.JSONException | RuntimeException e) { videoPickerError("未能保存关联"); }
        }, "video-link").start();
    }

    void videoFolderBlocksChanged() {
        VideoShelf shelf = findPage(VideoShelf.class);
        if (shelf != null) shelf.reloadFolderBlocks();
        refreshMorePane();
    }

    private void videoFolderChanged() {
        VideoShelf shelf = findPage(VideoShelf.class);
        if (shelf != null) shelf.showNewFolder();
        refreshMorePane();
    }

    void pickShelfFile(int shelf) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        // Some providers label EPUB and comic containers as generic binary documents.
        i.setType(shelf == 0 ? "application/pdf" : "*/*");
        launchPicker(i, shelf == 2 ? PICK_NOVEL : shelf == 1 ? PICK_COMIC : REQ_PICK_PDF);
    }

    void chooseLocalFile() {
        AppDialogs.builder(this).setTitle("打开本地文件")
                .setItems(new String[]{"PDF", "漫画", "小说", "视频"}, (dialog, which) -> {
                    if (which == 3) pickVideo();
                    else pickShelfFile(which);
                }).setNegativeButton("取消", null).show();
    }

    void showDefaultNovelStyle(Runnable refresh) {
        if (defaultNovelStyle != null) return;
        defaultNovelStyle = new NovelStylePanel(this, null, null, () -> launchPicker(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*"), PICK_DEFAULT_NOVEL_FONT), () -> {
            defaultNovelStyle = null;
            refresh.run();
        });
        defaultNovelStyle.show();
    }

    void pickRelinkRoot() {
        if (!Util.hasAllFiles(this)) { Util.requestScanPermission(this); return; }
        launchPicker(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_RELINK_ROOT);
    }

    private static final int PICK_MOVED_BOOK = 1030, PICK_MOVED_PARENT = 1031;
    private String movedBook;
    private int movedScope;

    boolean showingShelf(int shelf) {
        return !isFinishing() && !isDestroyed() && hasWindowFocus() && current == shelf && (workspace == null || workspace.showingLegacy());
    }

    void offerMovedBooks(int scope, java.util.List<java.io.File> scanned) {
        if (current != scope) return;
        String recent = scope == Prefs.SCOPE_PDF ? Prefs.getRecentRaw()
                : scope == Prefs.SCOPE_COMIC ? Prefs.getComicRecentRaw() : Prefs.getNovelRecentRaw();
        java.util.List<String> saved = new java.util.ArrayList<>(Prefs.getFavList(scope));
        saved.addAll(Prefs.splitPathList(recent));
        saved.removeIf(Prefs::isTransientPath);
        new Thread(() -> {
            java.util.Map<String, java.util.List<java.io.File>> candidates = BookRelink.fromScan(saved, scanned);
            if (!candidates.isEmpty()) runOnUiThread(() -> {
                if (showingShelf(scope)) BookRelinkDialog.showSuggestions(this, candidates);
            });
        }, "book-move-check").start();
    }

    void offerRelocate(String path, int scope) {
        boolean folderComic = scope == Prefs.SCOPE_COMIC && !Util.isComicContainerName(path);
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(this).setTitle("文件已移动或找不到")
                .setMessage(Util.displayName(path) + "\n\n请选择同一本书的新位置。原有进度和收藏会接过去，不会修改文件。")
                .setNegativeButton("取消", null)
                .setPositiveButton(folderComic ? "选漫画文件夹" : "选所在文件夹",
                        (d, w) -> pickMovedBook(path, scope, true, folderComic));
        if (!folderComic) dialog.setNeutralButton("选书籍文件", (d, w) -> pickMovedBook(path, scope, false, false));
        dialog.show();
    }

    private void pickMovedBook(String path, int scope, boolean folder, boolean folderComic) {
        movedBook = path;
        movedScope = scope;
        Intent pick = folder ? new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        launchPicker(pick.putExtra(Intent.EXTRA_LOCAL_ONLY, true), folder && !folderComic ? PICK_MOVED_PARENT : PICK_MOVED_BOOK);
    }

    private void confirmRelocate(String old, int scope, Uri uri) {
        boolean tree = scope == Prefs.SCOPE_COMIC && !Util.isComicContainerName(old);
        String path = LocalDocuments.path(uri, tree);
        if (path == null) {
            // Some OEM pickers return an opaque content URI. Never guess its filesystem path.
            if (!tree) AppDialogs.builder(this).setTitle("无法取得文件的新路径")
                    .setMessage("可改为选择书籍所在的本地文件夹，再从其中挑选文件。")
                    .setNegativeButton("取消", null).setPositiveButton("选所在文件夹", (d, w) -> {
                        movedBook = old;
                        movedScope = scope;
                        launchPicker(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_MOVED_PARENT);
                    }).show();
            else toast("请选择可直接读取的本地漫画文件夹");
            return;
        }
        confirmRelocatePath(old, scope, new java.io.File(path));
    }

    private void chooseMovedFileIn(String old, int scope, Uri uri) {
        String path = LocalDocuments.path(uri, true);
        if (path == null) { toast("请选择手机本地目录"); return; }
        new Thread(() -> {
            java.io.File[] files;
            try {
                files = new java.io.File(path).listFiles(f -> !f.getName().startsWith(".")
                        && BookRelink.fitsPicked(old, f, scope));
            } catch (RuntimeException error) { files = null; }
            if (files != null) java.util.Arrays.sort(files, (a, b) -> {
                boolean exactA = a.getName().equalsIgnoreCase(Util.displayName(old));
                boolean exactB = b.getName().equalsIgnoreCase(Util.displayName(old));
                return exactA != exactB ? (exactA ? -1 : 1) : Util.naturalCompare(a.getName(), b.getName());
            });
            java.io.File[] choices = files;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (choices == null || choices.length == 0) {
                    toast("该文件夹下没有同类文件，请选择书籍所在的那一层目录");
                    return;
                }
                String[] labels = new String[choices.length];
                for (int i = 0; i < labels.length; i++) labels[i] = choices[i].getName();
                AppDialogs.builder(this).setTitle("选择同一本书")
                        .setItems(labels, (d, w) -> confirmRelocatePath(old, scope, choices[w]))
                        .setNegativeButton("取消", null).show();
            });
        }, "relink-folder").start();
    }

    private void confirmRelocatePath(String old, int scope, java.io.File file) {
        if (!BookRelink.fitsPicked(old, file, scope)) {
            toast("请选同类、可直接读取的本地书籍");
            return;
        }
        String path = file.getAbsolutePath();
        AppDialogs.builder(this).setTitle("确认是同一本书？")
                .setMessage("旧位置：\n" + old + "\n\n新位置：\n" + path
                        + "\n\n保留新位置已有的较远进度，不修改原文件。")
                .setNegativeButton("取消", null).setPositiveButton("确认关联", (d,w) -> {
                    if (!relinkBook(old, file, scope)) {
                        toast("原路径已恢复或新位置不可用，没有修改记录");
                        return;
                    }
                    toast("已接回进度与收藏");
                    if (scope == Prefs.SCOPE_NOVEL) openNovel(path); else openPdf(path);
                }).show();
    }

    boolean relinkBook(String old, java.io.File file, int scope) {
        if (!Prefs.relinkBook(old, file, scope)) return false;
        new HomeResumePins(this).moveBook(old, Util.canonicalPath(file.getAbsolutePath()));
        return true;
    }

    private static final int PICK_SCAN_ROOT = 1020;

    void chooseScanRoot(int scope, String title) {
        String current = Prefs.scanRoot(scope);
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(this).setTitle(title + "扫描目录")
                .setMessage("当前：" + (current.isEmpty() ? "全局扫描（共享存储；" + Util.scanScopeLabel() + "）" : current)
                        + "\n\n指定后只扫描所选目录及其子目录。不移动文件，也不改变最近、收藏或进度。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择目录", (d, w) -> launchPicker(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_SCAN_ROOT + scope));
        if (!current.isEmpty()) dialog.setNeutralButton("恢复默认", (d, w) -> applyScanRoot(scope, ""));
        dialog.show();
    }

    void invalidateScanRoot(int scope) {
        ScanCache.invalidateRoot(this, scope);
        if (scope == Prefs.SCOPE_PDF) HomeView.clearCache();
        else if (scope == Prefs.SCOPE_COMIC) ComicView.dropRootCache();
        else NovelView.dropRootCache();
    }

    private void applyScanRoot(int scope, String path) {
        if (path.equals(Prefs.scanRoot(scope))) return;
        Prefs.setScanRoot(scope, path);
        invalidateScanRoot(scope);
        toast(path.isEmpty() ? "已恢复默认扫描范围" : "已设置扫描目录");
        recreate();
    }

    private void launchPicker(Intent intent, int request) {
        try { startActivityForResult(intent, request); }
        catch (android.content.ActivityNotFoundException e) { toast("系统文件选择器不可用"); }
    }

    private void openShelfDocument(Uri uri, int shelf) {
        toast("正在打开…");
        new Thread(() -> {
            String name = LocalDocuments.displayName(this, uri);
            String mime = null;
            try { mime = getContentResolver().getType(uri); } catch (RuntimeException ignored) { }
            String local = LocalDocuments.path(uri, false);
            String kind = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
            boolean allowed = shelf == 0 ? Util.isPdfName(kind) || "application/pdf".equals(mime)
                    : shelf == 1 ? Util.isComicContainerName(kind) || LocalDocuments.comicMime(mime)
                    : Util.isNovelName(kind) || "application/epub+zip".equals(mime) || "text/plain".equals(mime);
            String direct = local != null && new java.io.File(local).isFile() && new java.io.File(local).canRead()
                    ? local : null;
            String type = shelf == 2 ? (kind.endsWith(".epub") || "application/epub+zip".equals(mime)
                    ? "application/epub+zip" : "text/plain") : "application/pdf";
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!allowed) { toast(shelf == 1 ? "请选择漫画压缩包" : shelf == 2 ? "请选择 TXT 或 EPUB" : "请选择 PDF 文件"); return; }
                if (direct != null) {
                    if (shelf == 2) openNovel(direct);
                    else openPdf(direct);
                    return;
                }
                Intent intent = new Intent(this, shelf == 2 ? NovelActivity.class : PdfActivity.class);
                intent.setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (shelf == 1) intent.putExtra("pickedComic", true);
                startActivity(intent);
            });
        }, "shelf-document").start();
    }

    /** 保存当前栏目（recreate 后能回到原处，而不是弹回第一栏「PDF」） */
    private static final String STATE_TAB = "current_tab";

    static final int VIDEO_TAB = 3;
    private static final String[] TAB_TITLE = {"PDF", "漫画", "小说", "视频", "更多"};
    /**
     * 底栏图标。
     *
     * <p>⚠️ 与 {@link #TAB_TITLE} **必须同长同序**：{@code buildNavBar} 按
     * {@code TAB_TITLE.length} 循环取 {@code TAB_ICON[i]}，两边错位会
     * 数组越界或图标配错标签。加页签时两行一起改。
     */
    // 1.24.19：第一栏从「首页」改名「PDF」之后，图标也换成文档形
    // （原来是房子 ic_home —— 房子不再对应「PDF」这件事，留着就是图文不符）。
    private static final int[] TAB_ICON = {R.drawable.ic_doc, R.drawable.ic_comic,
            R.drawable.ic_novel, R.drawable.ic_video, R.drawable.ic_more};

    /** 「更多」恒等于最后一页：{@link #createPage} 与 {@link #switchTo} 都靠它 */
    private static int moreTab() { return TAB_TITLE.length - 1; }

    private static final java.util.concurrent.atomic.AtomicBoolean CACHE_PURGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) videoRelinkKey = b.getString("video_relink_key");
        if (b != null) { movedBook = b.getString("moved_book"); movedScope = b.getInt("moved_scope"); }
        Debug.init(this);
        ThumbLoader.attach(this);      // 让缩略图能落盘（冷启动不再全部重渲染）
        // 每进程只清一次历史遗留的临时副本，避免 recreate() 并发竞态
        if (CACHE_PURGED.compareAndSet(false, true)) {
            new Thread(() -> Util.purgeStaleCacheCopies(getApplicationContext()),
                    "cache-purge").start();
        }
        requestLegacyStoragePermission();
        setContentView(R.layout.activity_main);
        View root = findViewById(R.id.root);
        if (root != null) root.setBackgroundColor(Palette.pageBg(this));
        applyTranslucentStatusBar(root);
        content = findViewById(R.id.content);
        navBar = findViewById(R.id.nav_bar);
        if (navBar != null) navBar.setVisibility(View.GONE);
        setupContentPager();
        ensureUndoBar();
        positionUndoBar();
        int tab = (b != null) ? b.getInt(STATE_TAB, 0) : current;
        switchTo(tab, false);
        if (b != null && tab == moreTab()) {
            MoreView more = findPage(MoreView.class);
            if (more != null) more.restoreNavigation(b);
        }
        workspace = new WorkspaceView(this, content, b);
        ((FrameLayout) root).addView(workspace, 0, new FrameLayout.LayoutParams(-1, -1));
        getWindow().setNavigationBarColor(Palette.navigation(this));
        if (b != null && b.getBoolean("appearance_glow")) {
            workspace.postOnAnimation(() -> PageMotion.themeGlow(workspace));
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        ThumbLoader.trimMemory(level);
        VideoThumbnails.trimMemory(level);
    }

    void recreateAppearance() {
        appearanceGlow = true;
        recreate();
    }

    boolean settingsDetailOpen() {
        MoreView more = findPage(MoreView.class);
        return more != null && more.isDetailPage();
    }

    void settingsChromeChanged(boolean detail) {
        if (workspace != null) workspace.settingsChrome(detail);
    }

    void onWorkspaceNavigated() { clearExitConfirm(); }

    void showLegacyTab(int tab) {
        switchTo(tab, false, false);
    }

    int workspaceShelfTab(int kind) {
        if (kind < 0 || kind > 3 || content == null) return 2;
        View page = content.getPageAt(kind);
        if (page instanceof HomeView) return ((HomeView) page).workspaceTab();
        if (page instanceof ComicPager) return ((ComicPager) page).workspaceTab();
        if (page instanceof NovelPager) return ((NovelPager) page).workspaceTab();
        if (page instanceof VideoShelf) return ((VideoShelf) page).workspaceTab();
        return 2;
    }

    void selectShelfPage(int kind, int tab) {
        content.post(() -> {
            View page = content.getPageAt(kind);
            if (page instanceof HomeView) ((HomeView) page).selectWorkspaceTab(tab);
            if (page instanceof ComicPager) ((ComicPager) page).selectWorkspaceTab(tab);
            if (page instanceof NovelPager) ((NovelPager) page).selectWorkspaceTab(tab);
            if (page instanceof VideoShelf) ((VideoShelf) page).selectWorkspaceTab(tab);
        });
    }

    void postOpenLibrarySettings() {
        content.post(() -> { MoreView more = findPage(MoreView.class); if (more != null) more.showLibrarySettings(); });
    }

    // ============================================================
    //  「已排除 / 撤销」提示条（1.12.7）
    // ============================================================

    /**
     * 显示一条带「撤销」按钮的提示（目前只有「排除目录」在用）。
     *
     * <p>解决的是那个单向门：长按文件夹「扫描时排除此目录」，整棵目录从首页消失，
     * 原来只闪一句 toast「已排除」，想反悔得去「更多 → 本地文件 → 排除目录」翻——
     * 而那时候首页已经看不到那个文件夹了，用户根本想不到去设置里找。
     *
     * <p>⚠️ 这是个**单槽位**提示：新的会把旧的顶掉（连撤销动作一起），
     * 不排队。理由：它服务的是「刚刚那一下操作」，过几秒再来一条，
     * 用户也记不清哪个撤销对应哪次。
     */
    public void showUndo(String message, Runnable onUndo) {
        if (isFinishing() || isDestroyed()) return;
        View bar = ensureUndoBar();
        if (bar == null) return;
        TextView msg = bar.findViewById(R.id.undo_msg);
        if (msg != null) msg.setText(message);
        // ⚠️ 保底：调用方如果传了空动作，这条 bar 就是一条没有出口的死提示。
        // 这里补成「收起」，至少点了会消失。
        undoAction = (onUndo != null) ? onUndo : this::hideUndo;
        undoHandler.removeCallbacks(hideUndoTask);
        if (bar.getVisibility() != View.VISIBLE) {
            // 1.12.7 实测记录：真机上 uiautomator 抓到过「bar 已 VISIBLE、
            // 文案缓冲区却是空」的中间态，且 5 秒后不会自己收 ——
            // 说明有一帧做了一半。用「立即提交一次文字 + 再排一次收尾」把
            // 状态机钉死：visible / text / hide 三件事都在同一个调用里定完。
            bar.setVisibility(View.VISIBLE);
            bar.setAlpha(0f);
            bar.animate().cancel();
            bar.animate().alpha(1f).setDuration(Glass.DUR_APPEAR_MS).start();
            bar.requestLayout();
        }
        positionUndoBar();
        // 5 秒：够看清一句话并做出决定，又不至于一直挂着挡导航
        undoHandler.postDelayed(hideUndoTask, 5000);
    }

    /** 收起提示条（也用于「撤销」按完后立即消失） */
    public void hideUndo() {
        undoHandler.removeCallbacks(hideUndoTask);
        undoAction = null;
        if (undoBar != null) undoBar.setVisibility(View.GONE);
    }

    private View ensureUndoBar() {
        if (undoBar == null) {
            undoBar = findViewById(R.id.undo_bar);
            if (undoBar == null) return null;
            boolean liquid = Palette.isLiquid(this);
            undoBar.setBackground(AppDialogs.frost(this, Palette.dark(this), liquid ? 22 : 0));
            TextView message = undoBar.findViewById(R.id.undo_msg);
            if (message != null) message.setTextColor(Palette.textMain(this));
            if (liquid) {
                undoBar.setElevation(dp(8));
                undoBar.setClipToOutline(true);
            }
            // ⚠️ 1.12.7 修：点击只挂在「撤销」这两个字上，不挂整条。
            // 原来 setOnClickListener 挂在条上，找的 id 还是 <include> 的外壳，
            // 结果整条点了都没反应 —— 用户看到的就是「那个『撤销』一直挂在
            // 底下、点也不消失」（真机实测）。
            TextView act = undoBar.findViewById(R.id.undo_action);
            if (act != null) {
                act.setTextColor(Palette.accent(this));
                act.setOnClickListener(v -> {
                    Runnable todo = undoAction;
                    hideUndo();
                    // 先收再执行：撤销动作里可能重新扫描/刷新列表，
                    // 那条提示留着会和「已恢复」的新提示撞在一起
                    if (todo != null) todo.run();
                });
            }
        }
        return undoBar;
    }

    /** The undo strip and scrollable pages use the same reservation as the actual bar. */
    private void positionUndoBar() {
        if (undoBar == null || !(undoBar.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) undoBar.getLayoutParams();
        boolean liquid = Palette.isLiquid(this);
        int below = liquid ? Glass.navInsetPx(this) + dp(26) : Glass.navInsetPx(this);
        int side = liquid ? dp(16) : 0;
        if (lp.bottomMargin != below || lp.leftMargin != side || lp.rightMargin != side) {
            lp.bottomMargin = below;
            lp.leftMargin = side;
            lp.rightMargin = side;
            undoBar.setLayoutParams(lp);
        }
    }

    /**
     * 主界面状态栏也改成「透明 + 内容铺到它底下」（1.11.3）。
     *
     * <p><b>为什么必须改：</b>这就是「进入阅读模式和退出后再次进入，
     * 状态栏透明度不一致」最直接的来源。
     * <ul>
     *   <li>阅读器：{@code applyEdgeToEdge()} 把窗口铺满整屏、状态栏涂成
     *       {@link android.graphics.Color#TRANSPARENT}，那一条归顶栏玻璃自己画 →
     *       看上去是半透明的磨砂条，能看到下面的漫画；</li>
     *   <li>主界面（= 退出阅读模式后回到的地方）：一直沿用
     *       {@code AppTheme} 里的 {@code android:statusBarColor=@color/primary}，
     *       是一条**完全不透明的暖橙实色**（#C4844A）。</li>
     * </ul>
     * 两种外观来回切换，用户感知到的就是「状态栏透明度忽明忽暗」。
     *
     * <p><b>改法：</b>状态栏透明 + 根布局铺到状态栏底下（{@code fitsSystemWindows}
     * 已经在 XML 里关掉了：那张根 FrameLayout 上的 {@code fitsSystemWindows="true"}
     * 只负责把内容让开状态栏，这里要的就是别让开）。内容要让开状态栏那条，
     * 靠给内容区补上边距实现 —— 见 {@link #padContentForStatusBar(View)}。
     *
     * <p>图标颜色按当前主题走：浅色主题用深色图标（深灰压在浅色底上），
     * 深色主题用浅色图标。用 {@code setSystemBarsAppearance} 而不是
     * {@code SYSTEM_UI_FLAG_LIGHT_STATUS_BAR}（后者 API 23 起才有，
     * 且与 edge-to-edge 的新接口混用容易互相覆盖）。
     */
    private void applyTranslucentStatusBar(View root) {
        android.view.Window win = getWindow();
        // 内容延伸进状态栏区域（与阅读器同一套口径）
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            win.setDecorFitsSystemWindows(false);
        } else {
            win.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
        win.setStatusBarColor(android.graphics.Color.TRANSPARENT);

        // 图标明暗：浅色主题 → 深色图标（LIGHT_STATUS_BARS 置位）
        boolean dark = isDarkNow();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            // api-guard: 30 —— 在 SDK_INT>=30 分支内，API 24 的设备走不到这里
            android.view.WindowInsetsController c = win.getInsetsController();
            if (c != null) {
                c.setSystemBarsAppearance(
                        dark ? 0 : android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
            }
        } else {
            int vis = win.getDecorView().getSystemUiVisibility();
            win.getDecorView().setSystemUiVisibility(
                    dark ? (vis & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                         : (vis | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
        }
        if (root != null) padContentForStatusBar(root);
    }

    /**
     * 把内容区整体下移一条状态栏高度。
     *
     * <p>状态栏变透明后，根布局会顶到屏幕最上面 —— 首页那排「最近 / 全部」
     * 就会被状态栏的图标和时间压住。这里给根布局补一条上内边距把它让开，
     * 视觉结果跟原来「状态栏占一条实色、内容在它下面」完全一致，
     * 区别只是**那条区域现在画的是页面自己的背景**，而不是主题里写死的橙色。
     *
     * <p>⚠️ 只补上边距、不动左右下：底部导航栏是浮层（{@code GlassPanel}），
     * 它自己已经按 {@code Glass.NAV_INSET_PX} 让开了手势条。
     */
    private void padContentForStatusBar(View root) {
        int sh = statusBarHeight();
        if (sh <= 0) return;
        // ⚠️ 用 padding 而不是 margin：root 是 match_parent 的 FrameLayout，
        // 改 margin 在 API 24 的旧机型上会遇到「FrameLayout 忽略 LayoutParams
        // 变更」的坑（改完不重新布局，状态栏下方出现一条底色）。
        root.setPadding(root.getPaddingLeft(), sh,
                root.getPaddingRight(), root.getPaddingBottom());
    }

    /** 系统状态栏高度（px）；取不到就退回 24dp */
    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            int h = getResources().getDimensionPixelSize(id);
            if (h > 0) return h;
        }
        return dp(24);
    }

    /**
     * Android 6~10（API 23~29）申请读外部存储的运行时权限。
     *
     * <p>⚠️ 原来全工程**零处** {@code requestPermissions}，而
     * {@link Util#hasAllFiles} 对 {@code SDK < R} 直接返回 true。
     * 于是 API 24~29 的机器上：App 认为自己有权限 → 扫描静默返回空
     * → 首页永远显示「没有找到 PDF 文件」，而授权引导页又不可达。
     *
     * <p>Android 11+ 不用这个，走 {@code MANAGE_EXTERNAL_STORAGE} 的
     * 设置页跳转（见 {@link Util#requestScanPermission}）。
     *
     * <p>注意：这里只负责「冷启动时提前问一次」，让用户少点一步。
     * 用户拒绝后仍可从首页空态的「去授权」按钮重新发起
     * （那条路径走 {@code Util.requestScanPermission}，与这里共用同一个请求码）。
     */
    private void requestLegacyStoragePermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) return;
        try {
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            requestPermissions(
                    new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQ_STORAGE_PERM);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_STORAGE_PERM) {
            // 授权结果会改变「能不能扫描」，重新加载当前页
            //
            // ⚠️ 1.13.2 改：这里原来写死 content.getChildAt(0)。
            // 1.13.0 起 content 是 SwipePager，一个页面滑过一遍就会常驻一个子 View，
            // 子 View 的下标跟「当前停在哪一页」没有稳定对应关系，getChildAt(0)
            // 拿到的可能不是当前页。改成 currentPage()，取的就是正在显示的那个 View。
            // （注：这一条是按 SwipePager 的子 View 组织方式推的，没有真机复现「刷错了页」
            //  的具体症状；改动方向是让取值跟「当前页」对齐，不依赖子 View 下标。）
            View v = currentPage();
            if (v instanceof HomeView) ((HomeView) v).refresh();
            // 漫画页的当前页就是一个 ComicBase（外壳），下面再 findPage 会拿到
            // 同一个对象 —— 别调两次，否则两个子页各收两遍（1.19.0 去重）。
            ComicBase cv = v instanceof ComicBase ? (ComicBase) v : findPage(ComicBase.class);
            if (cv != null) cv.onPermissionResult();
            // 小说页同理（1.23.0）：同一个去重口径，别调两次
            NovelBase nv = v instanceof NovelBase ? (NovelBase) v : findPage(NovelBase.class);
            if (nv != null) nv.onPermissionResult();
            if (v instanceof VideoShelf) ((VideoShelf) v).refresh();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (workspace != null) workspace.save(out);
        if (appearanceGlow) out.putBoolean("appearance_glow", true);
        out.putString("video_relink_key", videoRelinkKey);
        out.putInt(STATE_TAB, current);
        out.putString("moved_book", movedBook);
        out.putInt("moved_scope", movedScope);
        // https://developer.android.com/reference/android/app/Activity#onSaveInstanceState(android.os.Bundle)
        if (currentPage() instanceof MoreView) ((MoreView) currentPage()).saveNavigation(out);
    }

    // ================= 底部导航 =================

    private void buildNavBar() {
        FrameLayout.LayoutParams barLp = (FrameLayout.LayoutParams) navBar.getLayoutParams();
        int height = dp(Glass.NAV_BAR_DP);
        barLp.height = height;
        barLp.bottomMargin = dp(Glass.NAV_MARGIN_DP);
        navBar.setLayoutParams(barLp);
        navBar.setBackground(Ui.outline(this, Palette.cardBg(this), Palette.divider(this), 19));
        navBar.setPaddingRelative(dp(3), 0, dp(3), 0);
        navBar.setElevation(dp(3));
        navBar.setClipToOutline(true);
        // Reserve the entire bar so taps in the rounded margins don't reach the bookshelf underneath.
        navBar.setClickable(true);
        navBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        int[] selected = {android.R.attr.state_selected};
        int[] focused = {android.R.attr.state_focused};
        int[] selectedFocused = {android.R.attr.state_selected, android.R.attr.state_focused};
        int[] normal = {};
        int tint = Palette.tint(this);
        int active = Palette.dark(this) ? Palette.primary(this) : Palette.accent(this);
        int muted = Palette.textSub(this);
        ColorStateList ink = new ColorStateList(new int[][]{selected, normal}, new int[]{active, muted});
        // https://developer.android.com/guide/topics/ui/accessibility/apps#touch-targets
        // https://developer.android.com/reference/android/graphics/drawable/StateListDrawable#addState(int%5B%5D,android.graphics.drawable.Drawable)
        for (int i = 0; i < TAB_TITLE.length; i++) {
            final int index = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, height, 1f));
            StateListDrawable fill = new StateListDrawable();
            fill.addState(selectedFocused, Ui.outline(this, tint, active, 15));
            fill.addState(selected, Ui.rect(tint, dp(15)));
            fill.addState(focused, Ui.outline(this, Color.TRANSPARENT, active, 15));
            fill.addState(normal, Ui.rect(Color.TRANSPARENT, dp(15)));
            RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(Palette.press(this)),
                    fill, Ui.rect(Color.WHITE, dp(15)));
            item.setBackground(new InsetDrawable(ripple, dp(3), dp(4), dp(3), dp(4)));
            // The inset is visual only; keep the button's hit target and content centering intact.
            item.setPadding(0, 0, 0, 0);
            item.setContentDescription(TAB_TITLE[i]);
            item.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            item.setFocusable(true);
            item.setOnClickListener(v -> switchTo(index, false));

            ImageView icon = new ImageView(this);
            icon.setImageResource(TAB_ICON[i]);
            icon.setImageTintList(ink);
            icon.setDuplicateParentStateEnabled(true);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));

            TextView label = Ui.text(this, TAB_TITLE[i], 11.5f, muted);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setTextColor(ink);
            label.setDuplicateParentStateEnabled(true);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            labelLp.topMargin = dp(2);
            item.addView(label, labelLp);
            navBar.addView(item);
        }
        paintNavSelection(current);
    }

    /**
     * 内容区接上翻页容器（1.13.0）。
     *
     * <p>两页常驻、懒创建：{@link SwipePager} 只在需要时问 {@link #createPage} 要视图，
     * 要过之后就一直留着。所以「切回首页」不会重新 {@code new HomeView()}，
     * 列表滚动位置、扫描结果、多选状态全都还在原地。
     *
     * <p>只由底栏点击驱动（1.12.2 撤掉滑动后）：{@link #switchTo} 调
     * {@link SwipePager#setCurrentItem(int, boolean)} 平移到目标页。
     */
    private void setupContentPager() {
        if (content == null) return;
        content.setAdapter(this::createPage, TAB_TITLE.length, 0);
        content.setOnPageChanged(this::onPageSwitched);
        // 1.12.5：主界面两页（首页 / 更多）之间**彻底不允许**用手指横滑跨页。
        // 用户两次反馈「更多页能滑回首页」，所以这里不再靠方向判断绕，
        // 直接把外层容器的横滑翻页整个关掉（点底栏照样切页）。
        // 首页内部那个 SwipePager（最近/全部）是另一个实例，不受影响。
        content.setSwipeLocked(true);
    }

    /**
     * 页面工厂：按页号造一页（只会被调一次，之后由 SwipePager 缓存）。
     *
     * <p>⚠️ 顺序即底栏顺序，**「更多」必须是最后一页**。
     * 原来的写法是 `if(0) HomeView; if(1) ComicPager; else MoreView`，
     * 加小说页时若不改，第 2 页（小说）会掉进 else 变成「更多」，
     * 于是「更多」出现在中间、小说消失。这里改成显式判等 + 兜底，
     * 以后再插页签只要保证「更多」留在末尾就行。
     */
    private View createPage(int index) {
        if (index == 0) return new HomeView(this);
        if (index == 1) return new ComicPager(this);
        if (index == 2) return new NovelPager(this);
        if (index == VIDEO_TAB) return new VideoShelf(this);
        return new MoreView(this);
    }

    /**
     * 页码变化（点底栏、滑底栏、滑内容区都会走到这里）。
     *
     * <p>⚠️ 这里只管「状态同步」，绝不能再造页面 —— 页面归 SwipePager 管。
     * 以前这段逻辑和 switchTo 揉在一起，结果一路点击就把视图树重建了一遍。
     */
    private void onPageSwitched(int idx) {
        if (idx == current) {
            // 同一个索引重复回调（吸附结束时也会报一次）：只刷底栏，别做实事
            paintNavSelection(idx);
            return;
        }
        current = idx;
        paintNavSelection(idx);
    }

    /**
     * @param fromSwipe true = 由滑动手势触发；
     *                  false = 点底栏触发
     *
     * <p><b>1.13.0 起这里不再拆视图树。</b>以前是 {@code content.removeAllViews()}
     * 再 {@code new HomeView(this)}，于是有两个毛病：
     * <ol>
     *   <li><b>点已选中的格子也重建</b>——没有早退，点「首页」两次等于把首页
     *       连列表带扫描状态整个扔掉重来，用户看到的就是「单击了一下就重新加载」，</li>
     *   <li><b>滑动无法跟手</b>——页面是切换那一刻才 new 出来的，
     *       拖动过程中手指底下没有任何东西能跟着走。</li>
     * </ol>
     * 现在两页常驻在 {@link SwipePager} 里（懒创建、切换后不销毁），
     * 这里只负责「告诉容器去第几页」+ 更新底栏图标状态。
     */
    private void switchTo(int idx, boolean fromSwipe) {
        switchTo(idx, fromSwipe, true);
    }

    private void switchTo(int idx, boolean fromSwipe, boolean smooth) {
        // ⚠️ 早退必须在最前面：点已选中的格子什么都不该发生。
        // 放在 current 赋值之后就没意义了。
        if (idx == current) {
            paintNavSelection(idx);
            return;
        }
        // 换了栏目就等于换了上下文，上一次「再按一次退出」不再算数
        clearExitConfirm();
        View previous = currentPage();
        if (previous instanceof NovelPager) ((NovelPager) previous).finishSearchEditing();
        else if (previous instanceof ComicPager) ((ComicPager) previous).finishSearchEditing();
        else if (previous instanceof HomeView) ((HomeView) previous).finishSearchEditing();
        else if (previous instanceof VideoShelf) ((VideoShelf) previous).finishEditing();
        current = idx;
        paintNavSelection(idx);
        if (content != null) {
            content.setCurrentItem(idx, smooth);
        }
        // 切到「更多」时刷一次它自己的汇总（1.14.18）。
        //
        // 那一页是懒创建 + 常驻的，行上的文字只在**构造那一刻**写过一次，
        // 所以「首页侧排除掉一个目录」之后，更多页里的「N 个排除」
        // 还是旧值——用户会以为排除没生效（1.14.17 验收时我被这个骗过）。
        // 用 post 是因为这一页可能刚好在这次 setCurrentItem 里才被创建。
        //
        // ⚠️ 1.23.0 起「更多」不再是第 2 页（前面插了「小说」），
        // 所以这里必须问 moreTab()，不能写死 2。
        if (idx == moreTab() && content != null) content.post(this::refreshMorePane);
        if (idx == VIDEO_TAB && content != null) content.post(() -> {
            VideoShelf shelf = findPage(VideoShelf.class);
            if (current == VIDEO_TAB && shelf != null) shelf.refresh();
        });
        if (idx == 0 && content != null) {
            content.post(() -> {
                HomeView home = findPage(HomeView.class);
                if (home != null) home.refreshRecent();
            });
        }
        if (idx == 1 && content != null) {
            content.post(() -> {
                ComicBase cv = findPage(ComicBase.class);
                if (cv != null) cv.refreshIfStale();
            });
        }
        if (idx == 2 && content != null) {
            content.post(() -> {
                NovelBase nv = findPage(NovelBase.class);
                if (nv != null) nv.refreshIfStale();
            });
        }
    }

    /** 按类型找一页（页面由 SwipePager 懒创建、之后常驻，没有就返回 null） */
    private <T extends View> T findPage(Class<T> type) {
        if (content == null) return null;
        for (int i = 0; i < content.getChildCount(); i++) {
            View v = content.getChildAt(i);
            if (type.isInstance(v)) return type.cast(v);
        }
        return null;
    }

    /**
     * 让首页清缓存并立刻重扫一次（1.14.18）。
     *
     * <p>「排除目录 / 恢复排除」之后调用：光弹一句「重新扫描后生效」不够，
     * 列表得当场变，否则用户分不清是生效了还是没点中。
     */
    public void rescanHomeNow() {
        HomeView h = findPage(HomeView.class);
        if (h != null) h.rescanNow();
    }

    /**
     * 首页与漫画页一起重扫（1.21.7）。
     *
     * <p>为什么要单独一个方法：排除名单是**扫描层共用**的 —— 在「更多 →
     * 本地文件 → 排除目录」里恢复一个目录，首页和漫画页应该同时变回来。
     * 只调 {@link #rescanHomeNow()} 的话，漫画页要等下次切过去才刷新
     * （虽然 {@code refreshIfStale} 会兜底，但缓存 FRESH_MS 有 60 秒，
     * 用户当场看不到变化就会以为没生效）。
     *
     * <p>1.23.0 起小说页也在这条链上：它有自己的扫描缓存与排除名单，
     * 不同步重扫会出现「更多里恢复了目录，小说页还是空的」。
     */
    public void rescanLibraryNow() {
        rescanHomeNow();
        ComicBase cv = findPage(ComicBase.class);
        if (cv != null) cv.rescanNow();
        else ComicView.invalidateScan(getApplicationContext());
        NovelBase nv = findPage(NovelBase.class);
        if (nv != null) nv.rescanNow();
        else NovelView.invalidateScan(getApplicationContext());
    }

    void rescanAllShelves() {
        rescanLibraryNow();
        VideoShelf video = findPage(VideoShelf.class);
        if (video != null) video.rescan();
    }

    void refreshReadingRoom() {
        View screen = workspace != null && workspace.showingLegacy() ? currentPage() : null;
        if (screen instanceof HomeView) ((HomeView) screen).refreshWorkspaceShelf();
        else if (screen instanceof ComicPager) ((ComicPager) screen).refreshWorkspaceShelf();
        else if (screen instanceof NovelPager) ((NovelPager) screen).refreshWorkspaceShelf();
        else if (screen instanceof VideoShelf) {
            ((VideoShelf) screen).refreshWorkspaceShelf();
            return;
        } else {
            rescanAllShelves();
            if (workspace != null) workspace.refresh();
        }
        toast("正在刷新本地书库");
    }

    /** 刷新「更多」页里的汇总文字（排除目录数、缓存大小） */
    private void refreshMorePane() {
        MoreView m = findPage(MoreView.class);
        if (m != null) m.refreshFileSummary();
    }

    /**
     * 发起一次「系统文件选择/创建」并带上可能要写进文件的内容（1.13.1）。
     *
     * <p>导出备份要先序列化好内容，再让用户去挑保存位置；回到
     * {@link #onActivityResult} 时才写盘。中间这段空档里，内容只能挂在字段上。
     *
     * <p>已知限制：这只是普通字段，<b>进程真被杀掉就丢了</b>。真丢的表现是「选完位置
     * 没有动静」——不崩、不报错。之所以没做 onCreate 的持久化恢复，是因为备份内容
     * 本来就在本地存储里，用户重点一次「导出备份」是几秒钟的事，为它加一套
     * savedInstanceState 搬运不值得。这里把限制写清楚，免得后来人以为它稳。
     * @param payload 导出时的文件内容；导入传 null
     */
    public void requestBackup(int req, Intent intent, String payload) {
        pendingBackup = payload;
        startActivityForResult(intent, req);
    }

    /** 导出内容（只在「创建文档」那条链路上有值） */
    private String pendingBackup;

    /**
     * 把导出的文字写进用户选好的位置。
     *
     * <p>必须后台写：文件可能被选在网盘/外置卡上，一写就是几百毫秒到几秒，
     * 在主线程做就是又一个「选完就白屏一下」。
     */
    private void writeBackupTo(Uri uri, String text) {
        toast("正在写入…");
        new Thread(() -> {
            String message = BackupFormat.writeResult(() -> getContentResolver().openOutputStream(uri), text);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) toast(message);
            });
        }, "backup-write").start();
    }

    /** 读回用户选中的备份文件并交给 MoreView 解析合并 */
    private void readBackupFrom(Uri uri) {
        toast("正在读取…");
        new Thread(() -> {
            String text = null, err = null;
            try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) throw new java.io.IOException("无法打开所选文件");
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    // 备份是纯文本、几 KB 到几百 KB；超过 8MB 一定是选错文件了，
                    // 别把一整部漫画拖进内存。
                    if (total > 8 * 1024 * 1024) throw new java.io.IOException("文件太大，不是备份文件");
                    bo.write(buf, 0, n);
                }
                text = new String(bo.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            } catch (Throwable t) {
                err = t.getMessage();
            }
            final String body = text, e = err;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                MoreView page = findPage(MoreView.class);
                if (e != null || body == null) {
                    toast("导入失败：" + e);
                    return;
                }
                if (page != null) {
                    page.onBackupText(body);
                } else {
                    // 页面不是 MoreView 说明状态不一致，别硬转；用户重试一次即可
                    toast("导入失败：界面状态异常，请重试");
                }
            });
        }, "backup-read").start();
    }

    private void paintNavSelection(int idx) {
        for (int i = 0; i < navBar.getChildCount(); i++) navBar.getChildAt(i).setSelected(i == idx);
    }

    public void openPdf(String path) {
        Intent i = new Intent(this, PdfActivity.class);
        i.putExtra(PdfActivity.EXTRA_PATH, path);
        startActivity(i);
    }

    public void openNovel(String path) {
        Intent i = new Intent(this, NovelActivity.class);
        i.putExtra(NovelActivity.EXTRA_PATH, path);
        startActivity(i);
    }

    /**
     * 当前可见的那一页。
     *
     * <p>⚠️ 1.13.0 起不能用 {@code content.getChildAt(0)} 了：内容区是
     * {@link SwipePager}，它的子视图按「页号顺序」排，不按「哪个在前」排，
     * 而且第 0 个子视图可能是「更多」页（滑动时先创建的是相邻页）。
     * 必须问容器要 {@code getCurrentItem()}。
     */
    private View currentPage() {
        if (content == null) return null;
        int i = content.getCurrentItem();
        return content.getPageAt(i);
    }

    @Override
    protected void onPause() {
        updates.pause(this);
        super.onPause();
        // ⚠️ 1.12.7 修：这条提示只服务「刚刚那一下排除」，不该跟着用户
        // 走到别的页面或下次启动 —— 真机上是「还有个撤销一直在」，
        // 一直挂在屏幕底部。离开前台当场收掉。
        hideUndo();
        // 「再按一次退出」只在「人还停在书架根层」时才算数：
        // 进阅读器 / 按 Home 离开前台，上一次那一下就此作废。
        clearExitConfirm();
    }

    /** 从阅读器返回后刷新首页（最近记录可能新增了） */
    @Override
    protected void onResume() {
        super.onResume();
        if (activeCheck != null) activeCheck.onResume();
        updates.resume(this);
        if (workspace != null) workspace.refresh();
        // ⚠️ 1.12.7 修：离开再回来，导航栏高度可能变了（玻璃条会随测量高度变），
        // 提示条如果还挂着就跟着重新顶一次，别让它滑到导航栏底下去。
        if (undoBar != null && undoBar.getVisibility() == View.VISIBLE) positionUndoBar();
        if (workspace != null && !workspace.showingLegacy()) return;
        View v = currentPage();
        if (v instanceof HomeView) ((HomeView) v).refresh();
        // 漫画页从系统设置授权回来时也要重扫（1.16.0）
        if (v instanceof ComicBase) ((ComicBase) v).refreshIfStale();
        // 小说页同理（1.23.0）
        if (v instanceof NovelBase) ((NovelBase) v).refreshIfStale();
        if (v instanceof ComicPager) ((ComicPager) v).restoreAfterReading();
        if (v instanceof NovelPager) ((NovelPager) v).restoreAfterReading();
        if (v instanceof VideoShelf) ((VideoShelf) v).refresh();
    }

    void checkForUpdates() { updates.open(); }

    /**
     * 返回键：先在页面内部逐级回退（多选 → 文件夹上级 → 子页），
     * 退到根层才谈退出 App —— 而且必须连按两次。
     *
     * <p>⚠️ 2026-11-20 修：原来最后一行直接 {@code super.onBackPressed()}。
     * MainActivity 是任务的根 Activity，它一 finish 整条任务就没了，
     * 系统当场把桌面推回前台 —— 用户「想退一级、手快多按了一下」的代价
     * 是整个书架现场（浏览位置、筛选、滚动位置）一起丢掉。
     * 现在第一次只提示，2 秒内再按一次才真的退出。
     */
    @Override
    public void onBackPressed() {
        if (handlePageBack()) {
            // 页面内部消费了这次返回：上一次「再按一次」的待生效状态必须作废。
            // 否则「进文件夹 → 退回来 → 再按一下」会直接退出，等于少了一次确认。
            clearExitConfirm();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (lastRootBackAt != 0L && now - lastRootBackAt <= EXIT_CONFIRM_MS) {
            clearExitConfirm();
            super.onBackPressed();
            return;
        }
        lastRootBackAt = now;
        showExitHint();
    }

    /**
     * 页面内部的返回链（原来的整段判断，原样搬过来）。
     *
     * @return true = 这次返回已被页面消费，不该继续往「退出 App」那条路上走
     */
    private boolean handlePageBack() {
        if (workspace != null && !workspace.showingLegacy()) return workspace.onBack();
        View v = currentPage();
        if (v instanceof HomeView) {
            HomeView hv = (HomeView) v;
            if (hv.exitSelection()) return true;
            FolderBrowser fb = hv.currentBrowser();
            if (fb != null && fb.onBack()) return true;
        }
        if (v instanceof ComicBase && ((ComicBase) v).onBack()) return true;
        if (v instanceof NovelBase && ((NovelBase) v).onBack()) return true;
        if (v instanceof VideoShelf && ((VideoShelf) v).onBack()) return true;
        if (v instanceof MoreView && ((MoreView) v).onBack()) return true;
        return workspace != null && workspace.onBack();
    }

    /** 「再按一次退出」提示；连按时只留一条，旧的先取消 */
    private void showExitHint() {
        if (exitHint != null) exitHint.cancel();
        exitHint = Toast.makeText(this, "再按一次退出", Toast.LENGTH_SHORT);
        exitHint.show();
    }

    /** 作废「再按一次」的待生效状态（换页 / 离开前台 / 页面内退了一级） */
    private void clearExitConfirm() {
        lastRootBackAt = 0L;
        if (exitHint != null) {
            exitHint.cancel();
            exitHint = null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_DEFAULT_NOVEL_FONT) {
            if (defaultNovelStyle != null && res == RESULT_OK && data != null && data.getData() != null)
                defaultNovelStyle.importFont(data.getData());
            return;
        }
        if (req == PICK_VIDEO_RELINK_TREE) {
            if (res == RESULT_OK && data != null && data.getData() != null)
                VideoRelinkBatch.show(this, data.getData());
            return;
        }
        if (req == PICK_VIDEO_RELINK) {
            String key = videoRelinkKey;
            videoRelinkKey = null;
            if (key != null && res == RESULT_OK && data != null && data.getData() != null)
                handlePickedVideo(data.getData(), key);
            return;
        }
        if (req == PICK_MOVED_BOOK || req == PICK_MOVED_PARENT) {
            String old = movedBook;
            movedBook = null;
            if (old != null && res == RESULT_OK && data != null && data.getData() != null) {
                if (req == PICK_MOVED_PARENT) chooseMovedFileIn(old, movedScope, data.getData());
                else confirmRelocate(old, movedScope, data.getData());
            }
            return;
        }
        if (req == REQ_BACKUP_SAVE) {
            String payload = pendingBackup;
            pendingBackup = null;
            boolean ok = res == RESULT_OK && data != null && data.getData() != null;
            if (ok && payload != null) {
                writeBackupTo(data.getData(), payload);
            } else if (res == RESULT_OK) {
                // ⚠️ 1.13.2 补：用户点了「保存」、系统也返回了 RESULT_OK，但拿不到
                // 目标 URI（或者导出内容在半路丢了）时，原来这里是**静默 return** ——
                // 界面什么都不会弹，用户以为存好了，回头找不到文件。
                // 这条路径虽然窄（正常 SAF 都会给 data），但代价是「以为成功」，
                // 比报错难受得多，所以补一句提示。
                toast(payload == null ? "导出失败：内容已丢失，请重试" : "导出未完成：没有拿到保存位置");
            }
            return;
        }
        if (req == REQ_BACKUP_LOAD) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                readBackupFrom(data.getData());
            }
            return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req >= PICK_SCAN_ROOT && req <= PICK_SCAN_ROOT + Prefs.SCOPE_NOVEL) {
            String path = LocalDocuments.path(data.getData(), true);
            if (path == null || !new java.io.File(path).isDirectory() || !new java.io.File(path).canRead()) {
                toast("无法读取该目录，请选择可访问的手机本地文件夹");
            } else applyScanRoot(req - PICK_SCAN_ROOT, path);
            return;
        }
        if (req == PICK_VIDEO_TREE) {
            if (new VideoHistory(this).setTree(data.getData())) {
                videoFolderChanged();
            } else toast("无法保存文件夹权限，请选择手机里的文件夹");
            return;
        }
        if (req == PICK_VIDEO) handlePickedVideo(data.getData(), null);
        else if (req == PICK_RELINK_ROOT) BookRelinkDialog.show(this, data.getData());
        else if (req == REQ_PICK_PDF || req == PICK_COMIC || req == PICK_NOVEL)
            openShelfDocument(data.getData(), req == PICK_NOVEL ? 2 : req == PICK_COMIC ? 1 : 0);
    }
}
