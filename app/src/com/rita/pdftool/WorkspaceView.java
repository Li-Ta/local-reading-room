package com.rita.pdftool;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.WindowInsets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Unified shell over the existing readers and library scanners; never rewrites book records. */
final class WorkspaceView extends LinearLayout {
    private final MainActivity host;
    private final VideoPrefs videoSettings;
    private final HomeResumePins resumePins;
    private final SwipePager legacy;
    private final FrameLayout body;
    private final FrameLayout backdropLayer;
    private final WorkspaceNav nav;
    private final LinearLayout breadcrumb;
    private final RoomAmbience ambience;
    private final boolean liquid;
    private final android.graphics.drawable.Drawable liquidBreadcrumbBg;
    private boolean breadcrumbElevated;
    private int lastLensL = -1, lastLensT = -1, lastLensR = -1, lastLensB = -1;
    private int navSafeBottom;
    private ScrollView scroll;
    private LinearLayout stack;
    private String destination = "home";
    private int format = -1, legacyType = -1, generation;
    private int savedScroll;
    private boolean detached, allRecent;
    private String query = "";
    private LinearLayout results;
    private List<Item> visibleItems = Collections.emptyList();
    private int visibleCount, restoredRows;
    private boolean loadingRecords, homeReported;
    private long refreshStarted;
    private Thread recordsThread;
    private SearchSnapshot lastSearch;

    private static final class SearchSnapshot {
        final ResourceSearch<Item> index;
        final long created;
        final int revision;
        final boolean partial, videos;

        SearchSnapshot(List<Item> ordered, int revision, boolean partial, boolean videos) {
            index = new ResourceSearch<>(ordered, WorkspaceView::searchText, item -> item.kind);
            created = android.os.SystemClock.uptimeMillis();
            this.revision = revision;
            this.partial = partial;
            this.videos = videos;
        }

        boolean reusable(int kind) {
            return (videos || (kind >= 0 && kind < 3)) && revision == ScanCache.revision()
                    && android.os.SystemClock.uptimeMillis() - created < ScanCache.FRESH_MS;
        }
    }

    private static String searchText(Item item) {
        return item.title + " " + (item.path == null ? Uri.decode(item.video.uri.toString()) : item.path);
    }
    private static final String PERF = "RustPDFPerf";
    private static final String[] FORMATS = {"PDF", "漫画", "小说", "视频"};
    private static final String[] NAV_ROUTES = {"home", "pdf", "manga", "novel", "video", "settings"};
    private static final int[] ICONS = {R.drawable.ic_media_pdf, R.drawable.ic_media_comic,
            R.drawable.ic_media_novel, R.drawable.ic_media_video};
    private static final class Item {
        String path, title, subtitle, resumeProgress; int kind; long opened;
        VideoHistory.Entry video;
        boolean active, nextEpisode, pinned, missing;
        int percent = -1;
    }

    WorkspaceView(MainActivity host, SwipePager legacy, Bundle saved) {
        super(host); this.host = host; this.legacy = legacy;
        videoSettings = new VideoPrefs(host);
        resumePins = new HomeResumePins(host);
        liquid = Palette.isLiquid(host);
        liquidBreadcrumbBg = liquid ? LiquidGlass.surface(host, LiquidGlass.Material.CLEAR, 0) : null;
        setOrientation(VERTICAL);
        if (liquid) setBackground(RoomAmbience.backdrop(host));
        else setBackgroundColor(Palette.pageBg(host));
        breadcrumb = new LinearLayout(host);
        breadcrumb.setGravity(Gravity.CENTER_VERTICAL);
        breadcrumb.setPaddingRelative(dp(20), dp(10), dp(18), dp(8));
        breadcrumb.setBackgroundColor(Palette.canvasBg(host));
        addView(breadcrumb, new LayoutParams(-1, -2));
        body = new FrameLayout(host); addView(body, new LayoutParams(-1, 0, 1));
        backdropLayer = new FrameLayout(host);
        body.addView(backdropLayer, new FrameLayout.LayoutParams(-1, -1));
        ambience = new RoomAmbience(host);
        backdropLayer.addView(ambience, new FrameLayout.LayoutParams(-1, -1));
        if (legacy.getParent() instanceof ViewGroup) ((ViewGroup) legacy.getParent()).removeView(legacy);
        backdropLayer.addView(legacy, new FrameLayout.LayoutParams(-1, -1));
        nav = new WorkspaceNav(host);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        if (liquid) {
            FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            int side = dp(14);
            np.setMargins(side, 0, side, dp(10));
            body.addView(nav, np);
            // 液态玻璃模式：底栏悬浮在内容层上方，API 33+ 为背后内容开启真实透镜折射
            nav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                syncLiquidBottomPadding();
                updateNavBackdropLens();
            });
            nav.setOnApplyWindowInsetsListener((v, insets) -> {
                int l = insets.getSystemWindowInsetLeft();
                int r = insets.getSystemWindowInsetRight();
                int b = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
                    android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.navigationBars()
                            | WindowInsets.Type.displayCutout());
                    l = safe.left;
                    r = safe.right;
                    b = safe.bottom;
                }
                navSafeBottom = b;
                int lm = l + side, rm = r + side, bm = b + dp(10);
                if (np.leftMargin != lm || np.rightMargin != rm || np.bottomMargin != bm) {
                    np.setMargins(lm, 0, rm, bm);
                    v.setLayoutParams(np);
                }
                syncLiquidBottomPadding();
                return insets;
            });
        } else {
            LayoutParams np = new LayoutParams(-1, -2);
            addView(nav, np);
            // The navigation bar has its own safe area. The six hit targets stay clear of system gestures.
            nav.setOnApplyWindowInsetsListener((v, insets) -> {
                int l = insets.getSystemWindowInsetLeft();
                int r = insets.getSystemWindowInsetRight();
                int b = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
                    android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.navigationBars()
                            | WindowInsets.Type.displayCutout());
                    l = safe.left;
                    r = safe.right;
                    b = safe.bottom;
                }
                if (np.leftMargin != l || np.rightMargin != r || np.bottomMargin != b) {
                    np.setMargins(l, 0, r, b);
                    v.setLayoutParams(np);
                }
                return insets;
            });
        }
        buildNav();
        if (saved != null) {
            destination = Palette.preset(host).normalizeRoute(saved.getString("workspace.destination", "home"));
            format = Math.max(-1, Math.min(3, saved.getInt("workspace.format", -1)));
            legacyType = Math.max(-1, Math.min(4, saved.getInt("workspace.legacy", -1)));
            int direct = shelfRoute(destination);
            if (direct >= 0) legacyType = direct;
            else if ("settings".equals(destination)) legacyType = 4;
            savedScroll = saved.getInt("workspace.scroll", 0);
            query = saved.getString("workspace.query", "");
            allRecent = saved.getBoolean("workspace.allRecent", false);
            restoredRows = saved.getInt("workspace.rows", 0);
        }
        render();
        if (saved != null && legacyType >= 0 && legacyType < 4)
            host.selectShelfPage(legacyType, saved.getInt("workspace.legacyTab", 2));
    }
    void save(Bundle out) {
        out.putString("workspace.destination", destination); out.putInt("workspace.format", format);
        out.putInt("workspace.legacy", legacyType); out.putInt("workspace.scroll", scroll == null ? savedScroll : scroll.getScrollY());
        out.putInt("workspace.rows", visibleCount);
        out.putString("workspace.query", query); out.putBoolean("workspace.allRecent", allRecent);
        out.putInt("workspace.legacyTab", host.workspaceShelfTab(legacyType));
    }
    boolean showingLegacy() { return legacyType >= 0; }
    void refresh() {
        lastSearch = null;
        if (!showingLegacy() && !loadingRecords) {
            if ("home".equals(destination)) refreshStarted = android.os.SystemClock.uptimeMillis();
            savedScroll = scroll == null ? 0 : scroll.getScrollY(); restoredRows = visibleCount; render();
        }
    }
    void enterSettings() { route("settings"); }

    void settingsChrome(boolean detail) {
        if (legacyType != 4) return;
        nav.setVisibility(detail ? GONE : VISIBLE);
        if (liquid) {
            syncLiquidBottomPadding();
            updateNavBackdropLens();
        }
    }

    private void syncLiquidBottomPadding() {
        if (!liquid) return;
        int clearance = navSafeBottom + Math.max(dp(88), nav.getHeight() + dp(18));
        // Each shelf already includes the standard navigation inset in its scroll padding.
        int inset = nav.getVisibility() == VISIBLE ? Math.max(0, clearance - Glass.navInsetPx(host)) : 0;
        if (legacy.getPaddingBottom() != inset) {
            legacy.setClipToPadding(false);
            legacy.setPadding(legacy.getPaddingLeft(), legacy.getPaddingTop(), legacy.getPaddingRight(), inset);
        }
        if (stack != null) {
            int target = clearance + dp(8);
            if (stack.getPaddingBottom() != target) {
                stack.setPaddingRelative(dp(20), dp(6), dp(20), target);
            }
        }
    }

    private void updateNavBackdropLens() {
        if (!liquid) return;
        if (nav.getVisibility() != VISIBLE || nav.getWidth() <= 0 || nav.getHeight() <= 0) {
            if (lastLensR > lastLensL) {
                lastLensL = lastLensT = lastLensR = lastLensB = -1;
                LiquidGlassShader.clearRenderEffect(backdropLayer);
            }
            return;
        }
        int l = nav.getLeft(), t = nav.getTop(), r = nav.getRight(), b = nav.getBottom();
        if (l == lastLensL && t == lastLensT && r == lastLensR && b == lastLensB) return;
        lastLensL = l; lastLensT = t; lastLensR = r; lastLensB = b;
        LiquidGlassShader.applyBackdropLens(backdropLayer, l, t, r, b, dp(28), dp(6), dp(1.2f), 0.55f);
    }
    void openLibrary(int kind) {
        host.onWorkspaceNavigated();
        savedScroll = scroll == null ? 0 : scroll.getScrollY();
        legacyType = kind; restoredRows = visibleCount;
        render(SelectionMotion.CATEGORY); host.selectShelfPage(kind, "favorites".equals(destination) ? 1 : 2);
    }
    boolean onBack() {
        if (showingLegacy()) {
            if (legacyType == 4 || shelfRoute(destination) >= 0) route("home");
            else { legacyType = -1; render(); }
            return true;
        }
        if (!query.isEmpty()) { query = ""; savedScroll = 0; render(); return true; }
        if (allRecent) { allRecent = false; savedScroll = 0; restoredRows = 0; render(); return true; }
        if (!"home".equals(destination) || format >= 0) { destination = "home"; format = -1; render(); return true; }
        return false;
    }
    private enum SelectionMotion { NONE, FORMAT, MODE, CATEGORY }

    private void route(String route) { route(route, SelectionMotion.NONE); }

    private void route(String route, SelectionMotion motion) {
        host.onWorkspaceNavigated();
        lastSearch = null;
        destination = route;
        legacyType = "settings".equals(route) ? 4 : shelfRoute(route);
        format = -1; query = ""; allRecent = false; savedScroll = 0; restoredRows = 0;
        render(motion);
    }

    private static int shelfRoute(String route) {
        for (int i = 0; i < FORMATS.length; i++) if (NAV_ROUTES[i + 1].equals(route)) return i;
        return -1;
    }
    private void render() { render(SelectionMotion.NONE); }

    private void render(SelectionMotion motion) {
        if (detached) return;
        final int token = ++generation;
        if (recordsThread != null) recordsThread.interrupt();
        loadingRecords = false;
        nav.setVisibility(VISIBLE);
        ambience.setVisibility((liquid || (!showingLegacy() && "home".equals(destination))) ? VISIBLE : GONE);
        paintNav(); breadcrumb.removeAllViews();
        if (scroll != null) { backdropLayer.removeView(scroll); scroll = null; }
        if (showingLegacy()) {
            legacy.setVisibility(VISIBLE);
            host.showLegacyTab(legacyType);
            if (legacyType == 4) {
                breadcrumb.setVisibility(GONE);
                settingsChrome(host.settingsDetailOpen());
            } else {
                boolean direct = shelfRoute(destination) >= 0;
                header(FORMATS[legacyType], legacyType == 3 ? "最近 · 收藏 · 视频库" : "最近 · 收藏 · 书库",
                        direct ? null : () -> { legacyType = -1; render(); });
            }
            if (liquid) {
                syncLiquidBottomPadding();
                updateNavBackdropLens();
            }
            PageMotion.enter(legacy, 0, 4, 0);
            return;
        }
        legacy.setVisibility(GONE);
        scroll = new ScrollView(host); scroll.setFillViewport(true); scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        stack = new LinearLayout(host); stack.setOrientation(VERTICAL);
        stack.setPaddingRelative(dp(20), dp(6), dp(20), liquid ? (navSafeBottom + dp(96)) : dp(24));
        scroll.addView(stack, new ScrollView.LayoutParams(-1, -2));
        backdropLayer.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        if (liquid) updateNavBackdropLens();
        breadcrumbElevated = false;
        if (liquid) {
            breadcrumb.setBackgroundColor(Palette.canvasBg(host));
            breadcrumb.setElevation(0);
        }
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            boolean raised = y > dp(10);
            if (liquid) {
                if (raised != breadcrumbElevated) {
                    breadcrumbElevated = raised;
                    breadcrumb.setBackground(raised ? liquidBreadcrumbBg : null);
                    if (!raised) breadcrumb.setBackgroundColor(Palette.canvasBg(host));
                    breadcrumb.setElevation(raised ? dp(4) : 0);
                }
            } else {
                breadcrumb.setElevation(raised ? dp(5) : 0);
            }
        });
        switch (destination) {
            case "favorites": header("收藏", "四个板块的收藏", () -> route("home")); break;
            case "files": header("文件入口", "浏览本地目录", () -> route("home")); break;
            case "library": header("已索引资源", "书库、收藏和打开记录", () -> route("home")); break;
            default: header(host.getString(R.string.app_name), allRecent ? "最近打开" : "接着看 · 首页", null);
        }
        if ("files".equals(destination)) {
            libraryModes(motion == SelectionMotion.MODE);
            categories(false, null);
            add(action("管理扫描目录与排除文件夹", () -> { enterSettings(); host.postOpenLibrarySettings(); }), 20);
            add(action("查看已索引资源与记录 →", () -> route("library")), 8);
            restoreScroll(); return;
        }
        if ("favorites".equals(destination) || "library".equals(destination)) libraryModes(motion == SelectionMotion.MODE);
        boolean homeOverview = "home".equals(destination) && !allRecent && query.isEmpty();
        if (!homeOverview) filters(motion == SelectionMotion.FORMAT);
        if ("library".equals(destination)) {
            add(Ui.text(host, "汇总已扫描书籍、收藏和打开记录。搜索时会同时查找已授权目录中的视频。", 12, Palette.textSub(host)), 10);
            add(action("浏览分类书库 / 扫描新文件 →", () -> route("files")), 4);
        }
        if (!homeOverview) add(action(query.isEmpty() ? "搜索名称或路径…" : "搜索：" + query + " · 修改", this::search), 6);
        boolean globalQuery = "library".equals(destination) && !query.isEmpty();
        if (!globalQuery) lastSearch = null;
        SearchSnapshot previous = lastSearch;
        if (globalQuery) add(action("刷新搜索结果", () -> { lastSearch = null; savedScroll = 0; render(); }), 0);
        TextView loading = Ui.text(host, globalQuery ? "正在搜索书库与已授权目录…" : "正在读取本机记录…", 13, Palette.textSub(host));
        add(loading, 16);
        String route = destination; int kind = format; final String searchQuery = query;
        final boolean showResume = "home".equals(route) && !allRecent && searchQuery.isEmpty();
        loadingRecords = true;
        recordsThread = new Thread(() -> {
            List<Item> loadedItems = new ArrayList<>();
            List<Item> loadedResume = Collections.emptyList();
            String[] loadedPlateHints = null;
            SearchSnapshot snapshot = null;
            boolean incomplete = false;
            try {
                if (globalQuery) {
                    snapshot = previous != null && previous.reusable(kind) ? previous : searchSnapshot(kind);
                    loadedItems = snapshot.index.find(searchQuery, kind);
                    incomplete = snapshot.partial && (kind < 0 || kind == 3);
                } else {
                    loadedItems = "library".equals(route) ? readLibrary(kind, true) : readItems("favorites".equals(route), kind);
                    if (!searchQuery.isEmpty()) {
                        String term = searchQuery.toLowerCase(java.util.Locale.ROOT);
                        loadedItems.removeIf(item -> !searchText(item).toLowerCase(java.util.Locale.ROOT).contains(term));
                    }
                }
                if (Thread.currentThread().isInterrupted()) return;
                loadedResume = showResume ? chooseResumes(loadedItems, kind) : Collections.emptyList();
                loadedPlateHints = showResume ? buildPlateHints(loadedItems) : null;
            } catch (java.util.concurrent.CancellationException cancelled) {
                return;
            } catch (Throwable error) {
                incomplete = true;
                android.util.Log.w(PERF, "workspace_records_failed", error);
            }
            if (Thread.currentThread().isInterrupted()) return;
            final SearchSnapshot nextSearch = snapshot;
            final boolean partial = incomplete;
            final List<Item> items = loadedItems;
            final List<Item> resume = loadedResume;
            final String[] plateHints = loadedPlateHints;
            host.runOnUiThread(() -> {
                if (token != generation || detached || host.isFinishing() || host.isDestroyed()) return;
                loadingRecords = false; stack.removeView(loading);
                lastSearch = nextSearch;
                if (globalQuery && partial) add(Ui.text(host, "部分结果 · 请核对扫描权限、目录可用性或扫描上限",
                        13, Palette.textSub(host)), 10);
                if (showResume) {
                    if (!resume.isEmpty()) showResumeGroup(resume, true);
                    else if (!items.isEmpty()) {
                        titleRow("接着看", "打开文件", () -> host.chooseLocalFile());
                        addEmpty("首页已隐藏当前记录", "其他位置的记录仍完整保留，重新打开后会再次出现在这里。", false);
                    } else {
                        titleRow("接着看", "打开文件", () -> host.chooseLocalFile());
                        addEmpty("还没有打开记录", "打开本地文件，阅读或观看进度会出现在这里。", false);
                    }
                    titleRow("四个板块", "", null);
                    categories(true, plateHints);
                    homeShortcuts();
                }
                if (!resume.isEmpty()) items.removeIf(item -> containsResume(resume, item));
                boolean indexedResources = "library".equals(route);
                if (!showResume) {
                    section("favorites".equals(route) ? "我的收藏" : indexedResources ? "已索引资源" : "最近打开",
                            items.size(), indexedResources ? null : () -> route("library"));
                }
                results = new LinearLayout(host); results.setOrientation(VERTICAL); add(results, 0);
                visibleItems = items; visibleCount = 0;
                if (!homeOverview) appendRows(Math.max(40, Math.min(items.size(), restoredRows)));
                restoredRows = 0;
                if (items.isEmpty() && (!"home".equals(route) || !searchQuery.isEmpty()))
                    addEmpty(searchQuery.isEmpty() ? "这里还没有记录" : "没有匹配的资源", searchQuery.isEmpty()
                            ? "在分类书库扫描或打开本地文件；收藏与记录在四套预设中共用。" : "换个名称或路径关键词，也可以清空搜索。", false);
                if (homeOverview && !items.isEmpty()) add(action("查看全部最近记录", this::compactRecent), 12);
                restoreScroll();
                if (homeOverview) PageMotion.stagger(stack, 0);
                if ("home".equals(route)) reportHomeReady(token);
            });
        }, "workspace-records");
        recordsThread.start();
    }
    private void reportHomeReady(int token) {
        // Allow the bound home content to reach a frame before reporting fully drawn.
        // https://developer.android.com/reference/android/app/Activity#reportFullyDrawn()
        postOnAnimation(() -> post(() -> {
            if (token != generation || detached || host.isFinishing() || host.isDestroyed()) return;
            if (!homeReported) { homeReported = true; host.reportFullyDrawn(); }
            if (refreshStarted > 0) {
                android.util.Log.i(PERF, "home_refresh_ms=" + (android.os.SystemClock.uptimeMillis() - refreshStarted));
                refreshStarted = 0;
            }
        }));
    }

    private List<Item> chooseResumes(List<Item> items, int kind) {
        List<Item> selected = new ArrayList<>(HomeResumePins.LIMIT);
        for (HomeResumePins.Pin pin : resumePins.entries()) {
            if (kind >= 0 && pin.kind != kind) continue;
            Item item = pin.video == null ? bookItem(pin.kind, pin.path) : videoItem(pin.video);
            item.pinned = true;
            selected.add(item);
        }
        if (selected.size() == HomeResumePins.LIMIT) return selected;
        List<HomeResumePins.Hidden> hidden = resumePins.hiddenEntries();
        List<Item> visible = new ArrayList<>(items.size());
        for (Item item : items) {
            if (!HomeResumePins.isHidden(hidden, item.kind, item.path,
                    item.video == null ? null : item.video.uri, item.opened)) {
                visible.add(item);
            }
        }
        addResumeCandidate(selected, chooseResume(visible, hidden));
        for (Item item : visible) {
            if (selected.size() == HomeResumePins.LIMIT) break;
            if (canResume(item)) addResumeCandidate(selected, item);
        }
        return selected;
    }

    private static void addResumeCandidate(List<Item> selected, Item item) {
        if (item != null && !containsResume(selected, item)) selected.add(item);
    }

    private static boolean containsResume(List<Item> selected, Item item) {
        for (Item other : selected) {
            if (other.kind != item.kind) continue;
            if (item.video == null ? item.path.equals(other.path) : VideoHistory.same(item.video.uri, other.video.uri))
                return true;
        }
        return false;
    }

    private boolean canResume(Item item) {
        return item.active && !item.missing && (item.video == null || videoSettings.resume());
    }

    private Item chooseResume(List<Item> items, List<HomeResumePins.Hidden> hidden) {
        if (items.isEmpty()) return null;
        Item newest = items.get(0);
        if (newest.video != null && newest.video.finished) {
            Uri parent = newest.video.parent == null ? VideoDirectory.parentOf(newest.video.uri) : newest.video.parent;
            if (parent != null) try {
                final long deadline = android.os.SystemClock.uptimeMillis() + 1500L;
                VideoDirectory.Child next = VideoDirectory.neighbors(host, parent, newest.video.uri,
                        videoSettings.sort(),
                        () -> Thread.currentThread().isInterrupted()
                                || android.os.SystemClock.uptimeMillis() > deadline).next;
                if (next != null && !Thread.currentThread().isInterrupted()) {
                    VideoHistory videoHistory = new VideoHistory(host);
                    VideoHistory.Entry saved = videoHistory.find(next.uri);
                    long nextOpened = videoHistory.openedAt(next.uri);
                    if ((saved == null || !saved.finished)
                            && !HomeResumePins.isHidden(hidden, HomeResumePins.VIDEO, null, next.uri, nextOpened)) {
                        Item episode = videoItem(new VideoHistory.Entry(next.uri, next.name, saved == null ? 0 : saved.position,
                                saved == null ? 0 : saved.duration, false, parent));
                        episode.opened = nextOpened;
                        episode.nextEpisode = true;
                        return episode;
                    }
                }
            } catch (java.io.IOException | RuntimeException ignored) { }
        }
        for (Item item : items) if (canResume(item)) return item;
        for (Item item : items) if (!item.missing) return item;
        return null;
    }
    private void compactRecent() { allRecent = true; format = -1; savedScroll = 0; render(); }
    private void search() {
        EditText input = new EditText(host); input.setSingleLine(true); input.setText(query);
        input.setHint("输入名称或路径"); input.setTextColor(Palette.textMain(host)); input.setHintTextColor(Palette.textSub(host));
        input.setPadding(dp(20), dp(12), dp(20), dp(12)); input.setSelectAllOnFocus(true);
        AppDialogs.builder(host).setTitle("搜索当前列表").setView(input).setNegativeButton("取消", null)
                .setNeutralButton("清空", (d, w) -> { query = ""; savedScroll = 0; render(); })
                .setPositiveButton("搜索", (d, w) -> { query = input.getText().toString().trim(); savedScroll = 0; render(); }).show();
    }
    private void appendRows(int pageSize) {
        int end = Math.min(visibleItems.size(), visibleCount + pageSize);
        for (; visibleCount < end; visibleCount++) addRow(visibleItems.get(visibleCount));
        if (visibleCount < visibleItems.size() && pageSize > 1) {
            TextView more = action("加载更多（剩余 " + (visibleItems.size() - visibleCount) + "）", () -> {});
            more.setOnClickListener(v -> { results.removeView(more); appendRows(40); });
            results.addView(more, new LayoutParams(-1, dp(48)));
        }
    }
    private void restoreScroll() {
        final int y = savedScroll; savedScroll = 0; final ScrollView target = scroll;
        target.post(() -> { if (target == scroll) target.scrollTo(0, y); });
    }
    private void openGlobalSearch() {
        EditText input = new EditText(host); input.setSingleLine(true); input.setText(query);
        input.setHint("搜索书名、漫画、小说或视频");
        input.setTextColor(Palette.textMain(host)); input.setHintTextColor(Palette.textSub(host));
        input.setPadding(dp(20), dp(12), dp(20), dp(12)); input.setSelectAllOnFocus(true);
        AppDialogs.builder(host).setTitle("搜索全部书库").setView(input).setNegativeButton("取消", null)
                .setPositiveButton("搜索", (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (q.isEmpty()) return;
                    host.onWorkspaceNavigated();
                    destination = "library";
                    legacyType = -1;
                    format = -1;
                    allRecent = false;
                    query = q;
                    savedScroll = 0;
                    restoredRows = 0;
                    render();
                }).show();
    }

    private void header(String title, String subtitle, Runnable goBack) {
        breadcrumb.setVisibility(VISIBLE);
        breadcrumb.setElevation(0);
        if (goBack != null) headerButton(R.drawable.ic_back, "返回", goBack);
        LinearLayout titles = new LinearLayout(host);
        titles.setOrientation(VERTICAL);
        TextView heading = Ui.title(host, title, goBack == null ? 26 : 22);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(heading);
        TextView detail = Ui.text(host, subtitle, 12.5f, Palette.textSub(host));
        detail.setPadding(0, dp(4), 0, 0);
        titles.addView(detail);
        LayoutParams titleSpace = new LayoutParams(0, -2, 1);
        if (goBack != null) titleSpace.setMarginStart(dp(8));
        breadcrumb.addView(titles, titleSpace);
        if (goBack == null) {
            headerButton(R.drawable.ic_search, "搜索全部书库", this::openGlobalSearch);
            headerButton(R.drawable.ic_import, "打开本地文件", () -> {
                if (legacyType == 3) host.pickVideo();
                else if (legacyType >= 0 && legacyType < 3) host.pickShelfFile(legacyType);
                else host.chooseLocalFile();
            });
            headerButton(R.drawable.ic_refresh, "刷新书库", host::refreshReadingRoom);
        } else {
            headerButton(R.drawable.ic_search, "搜索全部书库", this::openGlobalSearch);
        }
    }

    private void headerButton(int icon, String label, Runnable action) {
        LayoutParams lp = new LayoutParams(dp(46), dp(46));
        lp.setMarginStart(dp(4));
        breadcrumb.addView(Ui.iconButton(host, icon, label, action), lp);
    }

    private void filters(boolean animateSelection) {
        HorizontalScrollView track = new HorizontalScrollView(host); track.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(host); track.addView(chips);
        for (int i = -1; i < 4; i++) {
            final int index = i;
            TextView chip = action(i < 0 ? "全部" : FORMATS[i], () -> {
                if (format == index) return;
                format = index; savedScroll = 0; render(SelectionMotion.FORMAT);
            });
            boolean selected = i == format;
            chip.setTextColor(selected ? Palette.onPrimary(host) : Palette.textSub(host));
            if (liquid) {
                chip.setBackground(LiquidGlass.interactiveSurface(host,
                        selected ? LiquidGlass.Material.TINTED : LiquidGlass.Material.FROSTED, 22, Palette.dark(host), 0));
                LiquidGlass.bindSpringPress(chip);
            } else {
                chip.setBackground(Ui.touch(host, selected ? Palette.primary(host) : Color.TRANSPARENT, Palette.press(host), 18));
            }
            LayoutParams lp = new LayoutParams(dp(62), dp(48)); lp.rightMargin = dp(5); chips.addView(chip, lp);
            if (selected && animateSelection) PageMotion.tapAfterLayout(chip, Palette.onPrimary(host));
        }
        add(track, 16);
    }
    private void libraryModes(boolean animateSelection) {
        LinearLayout tabs = new LinearLayout(host);
        if (liquid) {
            tabs.setBackground(LiquidGlass.surface(host, LiquidGlass.Material.FROSTED, 18));
            int pad = dp(4);
            tabs.setPadding(pad, pad, pad, pad);
        }
        String[] labels = {"全部", "收藏", "文件夹"}, routes = {"library", "favorites", "files"};
        for (int i = 0; i < labels.length; i++) {
            String target = routes[i];
            TextView t = action(labels[i], () -> route(target, SelectionMotion.MODE));
            boolean selected = destination.equals(target);
            if (selected) {
                t.setBackground(liquid
                        ? LiquidGlass.surface(host, LiquidGlass.Material.LENS, 14)
                        : Ui.rect(Palette.tint(host), dp(Palette.controlRadius(host))));
            }
            tabs.addView(t, new LayoutParams(0, dp(48), 1));
            if (selected && animateSelection) PageMotion.tapAfterLayout(t);
        }
        add(tabs, 14);
    }
    private String[] buildPlateHints(List<Item> recentItems) {
        int[] active = new int[4];
        int[] recentCount = new int[4];
        for (Item item : recentItems) {
            if (item.kind >= 0 && item.kind < 4) {
                recentCount[item.kind]++;
                if (item.active) active[item.kind]++;
            }
        }
        String[] cacheKinds = {"pdf", "comic", "novel"};
        String[] hints = new String[4];
        android.content.Context app = host.getApplicationContext();
        for (int scope = 0; scope < 3; scope++) {
            int indexed = 0;
            ScanCache.Snapshot snap = ScanCache.load(app, cacheKinds[scope], false);
            if (snap != null) {
                String root = Prefs.scanRoot(scope);
                String rootPrefix = root.isEmpty() ? "" : (root.endsWith("/") ? root : root + "/");
                for (File f : snap.files) {
                    String p = f.getAbsolutePath();
                    if (Prefs.isExcluded(p, scope)) continue;
                    if (!root.isEmpty() && !p.equals(root) && !p.startsWith(rootPrefix)) continue;
                    indexed++;
                }
            }
            if (indexed > 0 && active[scope] > 0) hints[scope] = indexed + " 本 · " + active[scope] + " 在读";
            else if (indexed > 0) hints[scope] = indexed + " 本书库";
            else if (recentCount[scope] > 0) hints[scope] = "最近 " + recentCount[scope] + " 本";
            else hints[scope] = "点此浏览书库";
        }
        if (active[3] > 0) hints[3] = active[3] + " 部在看";
        else if (recentCount[3] > 0) hints[3] = "最近 " + recentCount[3] + " 部";
        else hints[3] = "本地视频库";
        return hints;
    }

    private void categories(boolean useRecent, String[] liveHints) {
        String[] titles = {"PDF", "漫画", "小说", "视频"};
        String[] fallbackHints = {"文档书库", "压缩包与图集", "TXT / EPUB", "本地视频库"};
        String[] hints = liveHints != null && liveHints.length == 4 ? liveHints : fallbackHints;
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(host);
            for (int col = 0; col < 2; col++) {
                int kind = row * 2 + col;
                LinearLayout tile = new LinearLayout(host);
                tile.setOrientation(HORIZONTAL);
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setPadding(dp(12), dp(12), dp(12), dp(12));
                Ui.card(tile, 16);
                tile.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 16));
                PageMotion.click(tile, v -> {
                    if (useRecent) route(NAV_ROUTES[kind + 1], SelectionMotion.CATEGORY);
                    else openLibrary(kind);
                });
                PageMotion.coverHover(tile, 0f);
                tile.setFocusable(true);
                ImageView icon = Ui.icon(host, ICONS[kind], Palette.mediaText(host, kind), 20, 38);
                icon.setBackground(Ui.rect(Palette.mediaBackground(host, kind), dp(11)));
                LayoutParams iconLp = new LayoutParams(dp(38), dp(38));
                iconLp.setMarginEnd(dp(10));
                tile.addView(icon, iconLp);
                LinearLayout labels = new LinearLayout(host);
                labels.setOrientation(VERTICAL);
                TextView name = Ui.text(host, titles[kind], 14.5f, Palette.textMain(host));
                name.setTypeface(Typeface.DEFAULT_BOLD);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                labels.addView(name);
                TextView small = Ui.text(host, hints[kind], 11.5f, Palette.textSub(host));
                small.setSingleLine(true);
                small.setEllipsize(TextUtils.TruncateAt.END);
                small.setPadding(0, dp(3), 0, 0);
                labels.addView(small);
                tile.addView(labels, new LayoutParams(0, -2, 1));
                LayoutParams lp = new LayoutParams(0, -2, 1);
                if (col == 0) lp.setMarginEnd(dp(10));
                line.addView(tile, lp);
            }
            add(line, row == 0 ? 8 : 10);
        }
    }

    private void titleRow(String title, String label, Runnable onClick) {
        LinearLayout line = new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(host, title, 17, Palette.textMain(host));
        name.setTypeface(Typeface.DEFAULT_BOLD);
        line.addView(name, new LayoutParams(0, -2, 1));
        if (onClick != null) line.addView(action(label, onClick), new LayoutParams(-2, -2));
        else if (label != null && !label.isEmpty()) {
            TextView hint = Ui.text(host, label, 12, Palette.textSub(host));
            line.addView(hint, new LayoutParams(-2, -2));
        }
        add(line, 12);
    }

    private void homeShortcuts() {
        titleRow("快捷入口", "", null);
        shortcut(R.drawable.reader_star, "收藏", "查看四个板块的收藏与待定位文件", "favorites");
        shortcut(R.drawable.ic_settings_library, "已索引资源", "按板块查找已扫描的文件", "library");
        shortcut(R.drawable.ic_folder, "文件入口", "浏览目录或从系统选择器打开文件", "files");
    }

    private void shortcut(int resource, String title, String hint, String route) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        Ui.card(row, 16);
        row.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 16));
        ImageView icon = Ui.icon(host, resource, Palette.accent(host), 20, 44);
        icon.setBackground(Ui.rect(Palette.surface(host), dp(12)));
        row.addView(icon, new LayoutParams(dp(44), dp(44)));
        LinearLayout copy = new LinearLayout(host);
        copy.setOrientation(VERTICAL);
        copy.setPaddingRelative(dp(12), 0, dp(8), 0);
        TextView name = Ui.text(host, title, 14.5f, Palette.textMain(host));
        name.setTypeface(Typeface.DEFAULT_BOLD);
        copy.addView(name);
        TextView detail = Ui.text(host, hint, 12, Palette.textSub(host));
        detail.setPadding(0, dp(4), 0, 0);
        copy.addView(detail);
        row.addView(copy, new LayoutParams(0, -2, 1));
        row.addView(Ui.text(host, "›", 20, Palette.textSub(host)));
        row.setFocusable(true);
        PageMotion.click(row, v -> route(route));
        PageMotion.coverHover(row, 0f);
        add(row, 10);
    }
    private void showResumeGroup(List<Item> items, boolean growProgress) {
        titleRow("接着看", "长按或点 ⋯ 管理", null);
        addResume(items.get(0), growProgress);
        for (int i = 1; i < items.size(); i++) add(resumeRow(items.get(i)), 10);
    }

    private View resumeRow(Item item) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPaddingRelative(dp(12), dp(8), dp(14), dp(8));
        Ui.card(row, 16);
        row.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 16));
        FrameLayout cover = new FrameLayout(host);
        int width = item.video == null ? 34 : 52;
        cover.addView(artwork(item, width), new FrameLayout.LayoutParams(dp(width),
                dp(item.video == null ? 44 : 30), Gravity.CENTER));
        row.addView(cover, new LayoutParams(dp(52), dp(44)));
        LinearLayout copy = new LinearLayout(host);
        copy.setOrientation(VERTICAL);
        copy.setPaddingRelative(dp(12), 0, dp(8), 0);
        TextView title = Ui.title(host, item.title, 14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(title);
        String detail = FORMATS[item.kind] + " · " + resumeDetail(item);
        if (item.video != null && item.video.position > 0 && !videoSettings.resume()) detail += " · 从头播放";
        TextView progress = Ui.text(host, detail, 12, Palette.textSub(host));
        progress.setMaxLines(2);
        progress.setEllipsize(TextUtils.TruncateAt.END);
        progress.setPadding(0, dp(3), 0, 0);
        copy.addView(progress);
        row.addView(copy, new LayoutParams(0, -2, 1));
        if (item.percent >= 0 && (item.video != null || Prefs.isShowProgress()))
            row.addView(Ui.text(host, item.percent + "%", 11.5f, Palette.textSub(host)));
        else if (item.pinned) row.addView(Ui.text(host, "已固定", 11, Palette.accent(host)));
        TextView moreBtn = Ui.text(host, "⋯", 18, Palette.textSub(host));
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setContentDescription("固定或管理此记录");
        moreBtn.setBackground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 17));
        PageMotion.click(moreBtn, v -> itemMenu(item, true));
        LayoutParams moreLp = new LayoutParams(dp(34), dp(34));
        moreLp.setMarginStart(dp(4));
        row.addView(moreBtn, moreLp);
        row.setContentDescription(item.title + "，" + detail + (item.pinned ? "，已固定" : ""));
        row.setFocusable(true);
        PageMotion.click(row, v -> open(item));
        PageMotion.coverHover(row, 0f);
        row.setOnLongClickListener(v -> { itemMenu(item, true); return true; });
        return row;
    }

    private String resumeDetail(Item item) {
        return item.missing ? "待定位 · " + item.resumeProgress : item.resumeProgress;
    }

    private void addResume(Item item, boolean growProgress) {
        LinearLayout card = new LinearLayout(host); card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        Ui.card(card, 20);
        card.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 20));
        int ink = Palette.textMain(host);
        LinearLayout copy = new LinearLayout(host); copy.setOrientation(VERTICAL);
        boolean restartVideo = item.video != null && (!videoSettings.resume() || item.video.finished || item.video.position == 0);
        String kickerLabel = item.pinned ? "已固定" : item.nextEpisode ? "下一集"
                : item.active && !restartVideo ? "继续上次" : "最近打开";
        LinearLayout kickerRow = new LinearLayout(host);
        kickerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView kicker = Ui.text(host, FORMATS[item.kind] + " · " + kickerLabel, 11, Palette.accent(host));
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        kickerRow.addView(kicker, new LayoutParams(0, -2, 1));
        TextView menuBtn = Ui.text(host, "⋯", 18, Palette.textSub(host));
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setContentDescription("固定或管理此记录");
        menuBtn.setBackground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 16));
        PageMotion.click(menuBtn, v -> itemMenu(item, true));
        kickerRow.addView(menuBtn, new LayoutParams(dp(32), dp(32)));
        copy.addView(kickerRow);
        TextView title = Ui.text(host, item.title, 16.5f, ink);
        title.setTypeface(Typeface.DEFAULT_BOLD); title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams titleLp = new LayoutParams(-1, -2); titleLp.topMargin = dp(4); copy.addView(title, titleLp);
        String details = resumeDetail(item);
        TextView progress = Ui.text(host, details, 12, Palette.textSub(host));
        progress.setPadding(0, dp(4), 0, dp(8)); copy.addView(progress);
        if (item.percent >= 0) {
            PageMotion.Progress bar = new PageMotion.Progress(host, Palette.surface(host), Palette.primary(host), true);
            bar.setFraction(item.percent / 100f);
            copy.addView(bar, new LayoutParams(-1, dp(5)));
            if (growProgress) bar.grow();
        }
        String label = item.missing ? "重新定位 →" : item.video == null ? (item.active ? "继续阅读 →" : "打开 →")
                : item.nextEpisode ? "播放下一集 →" : restartVideo ? "从头播放 →" : "继续观看 →";
        TextView go = action(label, () -> open(item));
        int actionInk = Palette.onPrimary(host);
        go.setTextColor(actionInk);
        PageMotion.click(go, actionInk, v -> open(item));
        go.setOnLongClickListener(v -> { itemMenu(item, true); return true; });
        if (liquid) {
            go.setBackground(LiquidGlass.interactiveSurface(host, LiquidGlass.Material.TINTED, 24, Palette.dark(host), 0));
            go.setElevation(dp(3));
            LiquidGlass.bindSpringPress(go);
        } else {
            go.setBackground(Ui.touch(host, Palette.primary(host), Palette.press(host), 24));
        }
        go.setPaddingRelative(dp(12), dp(7), dp(12), dp(7));
        LinearLayout footer = new LinearLayout(host);
        footer.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        if (item.percent >= 0) {
            TextView percent = Ui.text(host, item.percent + "%", 11.5f, Palette.textSub(host));
            footer.addView(percent, new LayoutParams(0, -2, 1));
        }
        footer.addView(go, new LayoutParams(-2, -2));
        LayoutParams footerSpace = new LayoutParams(-1, -2);
        footerSpace.topMargin = dp(8);
        copy.addView(footer, footerSpace);
        int width = item.video != null ? 90 : 64;
        int height = item.video != null ? 51 : 104;
        FrameLayout artwork = artwork(item, width);
        artwork.addView(new PageMotion.CoverGleam(host), new FrameLayout.LayoutParams(-1, -1));
        LayoutParams art = new LayoutParams(dp(width), dp(height));
        art.setMarginEnd(dp(14));
        card.addView(artwork, art);
        card.addView(copy, new LayoutParams(0, -2, 1));
        PageMotion.click(card, v -> open(item));
        PageMotion.coverHover(card, 4f);
        card.setOnLongClickListener(v -> { itemMenu(item, true); return true; });
        add(card, 10);
    }
    private FrameLayout artwork(Item item, int width) {
        FrameLayout box = new FrameLayout(host);
        box.setBackground(Ui.rect(Palette.mediaBackground(host, item.kind), dp(10))); box.setClipToOutline(true);
        String badge = item.kind == Prefs.SCOPE_NOVEL && !item.title.isEmpty()
                ? new String(Character.toChars(item.title.codePointAt(0))) : FORMATS[item.kind];
        TextView fallback = Ui.text(host, badge, 12, Palette.mediaText(host, item.kind));
        fallback.setTypeface(Typeface.DEFAULT_BOLD);
        fallback.setGravity(Gravity.CENTER);
        if (width >= 64) {
            UiPreset colors = Palette.preset(host);
            boolean dark = Palette.dark(host);
            android.graphics.drawable.GradientDrawable cover = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    new int[]{colors.coverStart(dark), colors.coverEnd(dark)});
            cover.setCornerRadius(dp(10));
            box.setBackground(cover);
            fallback.setTextColor(0xfffffdf2);
        }
        box.addView(fallback, new FrameLayout.LayoutParams(-1, -1));
        if (item.video != null) {
            ImageView image = new ImageView(host); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(image, new FrameLayout.LayoutParams(-1, -1));
            VideoThumbnails.bind(image, item.video.uri, 0, videoSettings.thumbnails());
        } else if (item.path != null && !item.missing) {
            ImageView image = new ImageView(host); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(image, new FrameLayout.LayoutParams(-1, -1));
            ThumbLoader.load(item.path, dp(width), (path, bitmap) -> { if (bitmap != null && !detached) image.setImageBitmap(bitmap); });
        }
        box.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return box;
    }
    private void addRow(Item item) {
        LinearLayout row = new LinearLayout(host); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10)); row.setMinimumHeight(dp(64));
        Ui.card(row, 16);
        row.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 16));
        int coverWidth = item.video == null ? 38 : 64;
        row.addView(artwork(item, coverWidth), new LayoutParams(dp(coverWidth), dp(item.video == null ? 52 : 36)));
        LinearLayout copy = new LinearLayout(host); copy.setOrientation(VERTICAL); copy.setPadding(dp(12), 0, dp(8), 0);
        TextView name = Ui.text(host, item.title, 14, Palette.textMain(host)); name.setTypeface(Typeface.DEFAULT_BOLD); name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END); copy.addView(name);
        TextView info = Ui.text(host, FORMATS[item.kind] + " · " + item.subtitle, 11.5f, Palette.textSub(host)); info.setSingleLine(true); info.setEllipsize(TextUtils.TruncateAt.END); info.setPadding(0, dp(6), 0, 0); copy.addView(info);
        row.addView(copy, new LayoutParams(0, -2, 1));
        if (item.percent >= 0 && (item.video != null || Prefs.isShowProgress()))
            row.addView(Ui.text(host, item.percent + "%", 11.5f, Palette.textSub(host)));
        PageMotion.click(row, v -> open(item)); row.setFocusable(true);
        PageMotion.coverHover(row, 0f);
        row.setOnLongClickListener(v -> { itemMenu(item); return true; });
        LayoutParams rowSpace = new LayoutParams(-1, -2);
        rowSpace.bottomMargin = dp(10);
        results.addView(row, rowSpace);
        View divider = new View(host); divider.setBackgroundColor(Palette.divider(host)); results.addView(divider, new LayoutParams(-1, dp(0.6f)));
    }
    private void open(Item item) {
        if (item.video != null) { VideoActivity.open(host, item.video.uri, item.video.parent); return; }
        if (!new File(item.path).exists()) { host.offerRelocate(item.path, item.kind); return; }
        if (item.kind == 2) host.openNovel(item.path); else host.openPdf(item.path);
    }
    private void itemMenu(Item item) { itemMenu(item, false); }

    private void itemMenu(Item item, boolean fromResume) {
        VideoHistory history = item.video == null ? null : new VideoHistory(host);
        boolean favorite = history != null ? history.isFavorite(item.video.uri) : Prefs.isFav(item.kind, item.path);
        Prefs.NovelPosition novel = item.kind == Prefs.FAV_SCOPE_NOVEL ? Prefs.getNovelPosition(item.path) : null;
        boolean finished = history != null ? item.video.finished : novel != null && novel.finished;
        String favoriteAction = favorite ? "取消收藏" : "加入收藏";
        List<String> actions = new ArrayList<>();
        actions.add(favoriteAction);
        actions.add("打开对应书库");
        int finishedAction = -1;
        if (finished) {
            finishedAction = actions.size();
            actions.add(history != null ? "标为在看" : "标为在读");
        }
        boolean inHome = "home".equals(destination);
        HomeResumePins.Pin pin = new HomeResumePins.Pin(item.kind, item.path, item.video);
        boolean pinned = inHome && HomeResumePins.contains(resumePins.entries(), pin);
        int pinAction = -1;
        if (inHome) {
            pinAction = actions.size();
            actions.add(pinned ? "取消固定" : "固定到首页");
        }
        int hideAction = -1;
        if (inHome && fromResume) {
            hideAction = actions.size();
            actions.add("删除当前记录");
        }
        final int markActive = finishedAction, pinIndex = pinAction, hideIndex = hideAction;
        AppDialogs.builder(host).setTitle(item.title).setItems(actions.toArray(new String[0]), (d, which) -> {
            if (which == hideIndex) {
                long openedAt = history != null ? history.openedAt(item.video.uri) : Prefs.getOpenTime(item.path);
                if (pinned) resumePins.remove(pin, history);
                resumePins.hide(pin, openedAt);
                refresh();
                host.showUndo("已从首页隐藏，其他位置记录保留", () -> {
                    resumePins.unhide(pin);
                    if (pinned) resumePins.add(pin, history);
                    refresh();
                });
                return;
            }
            if (which == pinIndex) {
                if (pinned) {
                    resumePins.remove(pin, history);
                    host.toast("已取消固定");
                } else if (resumePins.entries().size() >= HomeResumePins.LIMIT) {
                    host.toast("首页最多固定 3 条，长按已有记录可取消固定");
                    return;
                } else if (resumePins.add(pin, history)) {
                    host.toast("已固定到首页");
                } else {
                    host.toast("无法固定，文件读取权限不可用");
                    return;
                }
                refresh();
                return;
            }
            if (which == 1) { openLibrary(item.kind); return; }
            if (which == markActive) {
                if (history != null) history.clearCompletion(item.video.uri);
                else Prefs.clearNovelCompletion(item.path);
                host.toast(history != null ? "已标为在看" : "已标为在读");
            } else if (history != null) {
                if (!history.toggleFavorite(item.video)) host.toast("无法保留视频读取授权");
            } else Prefs.toggleFav(item.kind, item.path);
            refresh();
        }).setNegativeButton("取消", null).show();
    }

    private static String bookProgress(int scope, String path) {
        return scope == Prefs.FAV_SCOPE_NOVEL ? ShelfText.novelProgress(path) : ShelfText.pageProgress(path);
    }

    private static Item bookItem(int kind, String path) {
        File file = new File(path);
        Item item = new Item();
        item.path = path;
        item.kind = kind;
        item.missing = !file.exists();
        item.title = file.getName();
        int dot = item.title.lastIndexOf('.');
        if (dot > 0 && !file.isDirectory()) item.title = item.title.substring(0, dot);
        item.opened = Prefs.getOpenTime(path);
        String progress = null;
        item.resumeProgress = "未记录进度";
        if (kind == Prefs.SCOPE_NOVEL) {
            Prefs.NovelPosition position = Prefs.getNovelPosition(path);
            if (position != null) {
                item.active = !position.finished;
                item.percent = position.percent();
                progress = position.label();
                item.resumeProgress = "第 " + (position.chapter + 1) + " 章"
                        + (position.finished ? " · 已读" : position.percent() >= 0 ? " · 全书 " + position.percent() + "%" : "");
            }
        } else {
            Prefs.Progress position = Prefs.getProgress(path);
            if (position != null) {
                item.active = position.started() && !position.finished();
                item.percent = position.percent();
                progress = position.label();
                item.resumeProgress = "第 " + (position.page + 1)
                        + (position.total > 0 ? " / " + position.total : "") + " 页" + (position.finished() ? " · 已读" : "");
            }
        }
        item.subtitle = item.missing ? "待定位 · 长按管理" : progress != null && Prefs.isShowProgress() ? progress : "已打开";
        return item;
    }

    private static Item videoItem(VideoHistory.Entry entry) {
        Item item = new Item();
        item.kind = HomeResumePins.VIDEO;
        item.title = entry.title;
        item.video = entry;
        item.active = !entry.finished && entry.position > 0;
        item.percent = VideoCompletion.percent(entry.position, entry.duration, entry.finished);
        item.missing = VideoHistory.isLocalFile(entry.uri) && !new File(entry.uri.getPath()).isFile();
        item.subtitle = entry.label();
        item.resumeProgress = entry.finished ? (entry.duration > 0 ? "已看完 · " + VideoHistory.time(entry.duration) : "已看完")
                : entry.duration > 0 ? VideoHistory.time(entry.position) + " / " + VideoHistory.time(entry.duration)
                : entry.position > 0 ? VideoHistory.time(entry.position) : "尚未播放";
        return item;
    }

    private List<Item> readItems(boolean favorites, int kind) {
        LinkedHashMap<String, Item> unique = new LinkedHashMap<>();
        String[] raw = {Prefs.getRecentRaw(), Prefs.getComicRecentRaw(), Prefs.getNovelRecentRaw()};
        for (int scope = 0; scope < 3; scope++) {
            if (kind >= 0 && kind != scope) continue;
            List<String> paths = favorites ? Prefs.getFavList(scope) : Prefs.splitPathList(raw[scope]);
            int order = paths.size();
            for (String path : paths) {
                if (path.isEmpty() || (!favorites && !new File(path).exists())) continue;
                Item item = bookItem(scope, path);
                if (item.opened <= 0) item.opened = --order;
                unique.put(scope + ":" + path, item);
            }
        }
        if (kind < 0 || kind == 3) {
            VideoHistory history = new VideoHistory(host); List<VideoHistory.Entry> entries = favorites ? history.favorites() : history.entries();
            int index = entries.size();
            for (VideoHistory.Entry entry : entries) {
                Item item = videoItem(entry);
                item.opened = history.openedAt(entry.uri); if (item.opened == 0) item.opened = --index;
                unique.put("3:" + entry.uri, item);
            }
        }
        List<Item> items = new ArrayList<>(unique.values()); Collections.sort(items, (a, b) -> Long.compare(b.opened, a.opened)); return items;
    }
    private SearchSnapshot searchSnapshot(int kind) {
        int revision = ScanCache.revision();
        List<Item> items = readLibrary(-1, false);
        boolean includeVideos = kind < 0 || kind == LibraryInventory.VIDEO;
        boolean partial = false;
        if (includeVideos) {
            LibraryInventory videos = new LibraryInventory(host, new LibraryCheck.Monitor() {
                public boolean cancelled() { return Thread.currentThread().isInterrupted(); }
                public void progress(String label, int done, int total) { }
            });
            try {
                videos.scan(true);
                partial = videos.failed > 0 || videos.limited || videos.needsAccess;
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException unavailable) { partial = true; }
            java.util.Set<String> known = new java.util.HashSet<>();
            for (Item item : items) if (item.video != null) known.add(LibraryInventory.videoKey(item.video.uri));
            for (LibraryCheck.Entry file : videos.files) {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
                Uri uri = LibraryInventory.videoUri(file);
                if (!known.add(LibraryInventory.videoKey(uri))) continue;
                Item item = new Item();
                item.kind = LibraryInventory.VIDEO;
                item.title = file.name;
                item.video = new VideoHistory.Entry(uri, file.name, 0, 0, false, videos.parents.get(file.identity));
                item.subtitle = "视频库";
                item.percent = -1;
                items.add(item);
            }
        }
        sortResources(items);
        return new SearchSnapshot(items, revision, partial, includeVideos);
    }

    private static void sortResources(List<Item> items) {
        Collections.sort(items, (a,b) -> a.opened != b.opened ? Long.compare(b.opened, a.opened)
                : Util.naturalCompare(a.title, b.title));
    }

    /** Read existing book indexes and explicit records without acquiring new grants. */
    private List<Item> readLibrary(int kind, boolean sort) {
        LinkedHashMap<String, Item> indexed = new LinkedHashMap<>();
        for (Item item : readItems(false, kind)) indexed.put(itemKey(item), item);
        for (Item item : readItems(true, kind)) indexed.put(itemKey(item), item);
        String[] kinds = {"pdf", "comic", "novel"};
        for (int scope = 0; scope < kinds.length; scope++) {
            if (kind >= 0 && scope != kind) continue;
            ScanCache.Snapshot snapshot = ScanCache.load(host.getApplicationContext(), kinds[scope], false);
            if (snapshot == null) continue;
            String root = Prefs.scanRoot(scope);
            String prefix = root.endsWith("/") ? root : root + "/";
            for (File file : snapshot.files) {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
                String path = file.getAbsolutePath();
                if (Prefs.isExcluded(path, scope) || (!root.isEmpty() && !path.equals(root) && !path.startsWith(prefix))) continue;
                String key = scope + ":" + path;
                if (indexed.containsKey(key)) continue;
                Item item = new Item(); item.path = path; item.kind = scope; item.title = file.getName();
                int dot = item.title.lastIndexOf('.'); if (dot > 0 && (scope != Prefs.SCOPE_COMIC || file.isFile())) item.title = item.title.substring(0, dot);
                item.opened = Prefs.getOpenTime(path);
                String progress = bookProgress(scope, path);
                File parent = file.getParentFile();
                item.subtitle = progress != null ? progress : (item.opened > 0 ? "已打开" : "未读")
                        + (parent == null ? "" : " · " + parent.getName());
                indexed.put(key, item);
            }
        }
        List<Item> items = new ArrayList<>(indexed.values());
        if (sort) sortResources(items);
        return items;
    }
    private String itemKey(Item item) { return item.kind + ":" + (item.video == null ? item.path : item.video.uri.toString()); }
    private void section(String title, int count, Runnable more) {
        LinearLayout line = new LinearLayout(host); line.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(host, title + "  " + count, 15, Palette.textMain(host)); name.setTypeface(Typeface.DEFAULT_BOLD);
        line.addView(name, new LayoutParams(0, -2, 1));
        if (more != null) line.addView(action("全部书库 →", more), new LayoutParams(-2, dp(48)));
        add(line, 15);
    }
    private void addEmpty(String title, String hint, boolean ignored) {
        LinearLayout empty = new LinearLayout(host); empty.setOrientation(VERTICAL); empty.setPadding(dp(18), dp(24), dp(18), dp(24));
        empty.setBackground(liquid
                ? LiquidGlass.surface(host, LiquidGlass.Material.FROSTED, Palette.radius(host))
                : Ui.outline(host, Palette.cardBg(host), Palette.divider(host), Palette.radius(host)));
        empty.addView(Ui.text(host, title, 18, Palette.textMain(host)));
        TextView message = Ui.text(host, hint, 13, Palette.textSub(host)); message.setPadding(0, dp(10), 0, 0); empty.addView(message); add(empty, 16);
    }
    private void buildNav() {
        String[] labels = {"首页", "PDF", "漫画", "小说", "视频", "更多"};
        int[] icons = {R.drawable.ic_media_home, ICONS[0], ICONS[1], ICONS[2], ICONS[3], R.drawable.ic_gear};
        ColorStateList ink = new ColorStateList(new int[][]{{android.R.attr.state_selected}, {}},
                new int[]{Palette.accent(host), Palette.textSub(host)});
        // https://developer.android.com/guide/topics/ui/accessibility/apps#touch-targets
        for (int i = 0; i < NAV_ROUTES.length; i++) {
            final String route = NAV_ROUTES[i];
            LinearLayout item = new LinearLayout(host);
            item.setOrientation(VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(52));
            item.setFocusable(true);
            item.setContentDescription(labels[i]);
            int radius = liquid ? 24 : 14;
            StateListDrawable focus = new StateListDrawable();
            focus.addState(new int[]{android.R.attr.state_focused},
                    Ui.outline(host, Color.TRANSPARENT, Palette.primary(host), radius));
            focus.addState(new int[0], Ui.rect(Color.TRANSPARENT, dp(radius)));
            if (liquid) {
                // 液态玻璃底栏由 WorkspaceNav 透镜统一承担切换动效，不叠矩形按压波纹以免切页显出方框
                item.setBackground(focus);
                if (Build.VERSION.SDK_INT >= 26) { // api-guard: 26
                    item.setDefaultFocusHighlightEnabled(false);
                }
            } else {
                item.setBackground(new RippleDrawable(ColorStateList.valueOf(Palette.press(host)), focus,
                        Ui.rect(Color.WHITE, dp(radius))));
            }
            ImageView image = new ImageView(host);
            image.setImageResource(icons[i]);
            image.setImageTintList(ink);
            image.setDuplicateParentStateEnabled(true);
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams glyph = new LayoutParams(dp(23), dp(23));
            glyph.topMargin = dp(4);
            item.addView(image, glyph);
            TextView text = Ui.text(host, labels[i], 11, Palette.textSub(host));
            text.setGravity(Gravity.CENTER);
            text.setPadding(0, dp(3), 0, 0);
            text.setMaxLines(1);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setTextColor(ink);
            text.setDuplicateParentStateEnabled(true);
            text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(text, new LayoutParams(-1, -2));
            item.setOnClickListener(v -> {
                int expectedLegacy = "settings".equals(route) ? 4 : shelfRoute(route);
                if (!destination.equals(route) || legacyType != expectedLegacy) route(route);
                PageMotion.pop(image);
            });
            LayoutParams lp = new LayoutParams(0, -2, 1);
            lp.setMargins(dp(2), 0, dp(2), 0);
            nav.addView(item, lp);
        }
    }

    private void paintNav() {
        for (int i = 0; i < NAV_ROUTES.length; i++) {
            if (NAV_ROUTES[i].equals(destination)) { nav.select(i); return; }
        }
        nav.select(0);
    }
    private TextView action(String label, Runnable action) {
        TextView t = Ui.text(host, label, 13, Palette.primary(host)); t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(48)); t.setPadding(dp(8), dp(6), dp(8), dp(6)); t.setFocusable(true);
        t.setBackground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), Palette.controlRadius(host)));
        PageMotion.click(t, v -> action.run()); return t;
    }
    private void add(View view, int top) { LayoutParams lp = new LayoutParams(-1, -2); lp.topMargin = dp(top); stack.addView(view, lp); }
    private int dp(float n) { return Ui.dp(host, n); }
    @Override public boolean dispatchHoverEvent(MotionEvent event) {
        int tool = event.getToolType(0);
        if (tool == MotionEvent.TOOL_TYPE_MOUSE || tool == MotionEvent.TOOL_TYPE_STYLUS)
            ambience.pointer(event.getX() - body.getLeft(), event.getY() - body.getTop(),
                    event.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT);
        return super.dispatchHoverEvent(event);
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); detached = false; }
    @Override protected void onDetachedFromWindow() {
        lastSearch = null;
        detached = true; generation++;
        if (recordsThread != null) recordsThread.interrupt();
        super.onDetachedFromWindow();
    }
}
