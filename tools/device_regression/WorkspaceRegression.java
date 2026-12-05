package com.rita.pdftool;

import android.animation.ValueAnimator;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.lang.reflect.*;
import java.util.*;

/** Exercise real APK classes; permissions are not changed and prefs are in memory. */
public final class WorkspaceRegression {
    private static final class Host extends MainActivity {
        Host(Context context) { attachBaseContext(context); }
    }
    private static ContentResolver fixtureDirectory() {
        // Isolated SAF cursor: same document tree and columns as the system picker, no real grants.
        return ContentResolver.wrap(new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] cols, String selection, String[] args, String order) {
                MatrixCursor cursor = new MatrixCursor(cols);
                cursor.addRow(new Object[]{"season/ep10", "ep10.mp4", "video/mp4", 1L, 30L});
                cursor.addRow(new Object[]{"season/ep2", "ep2.mp4", "video/mp4", 1L, 20L});
                if ("com.android.externalstorage.documents".equals(uri.getAuthority()))
                    cursor.addRow(new Object[]{"primary:season/.trashed-1798328962-ep3.mp4", "ep3.mp4", "video/mp4", 1L, 25L});
                return cursor;
            }
            @Override public String getType(Uri uri) { return "video/mp4"; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
            @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
        });
    }

    private static SharedPreferences memory() {
        Map<String, Object> values = new java.util.concurrent.ConcurrentHashMap<>();
        return (SharedPreferences) Proxy.newProxyInstance(WorkspaceRegression.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
            String n = method.getName();
            if (n.equals("getAll")) return new HashMap<>(values);
            if (n.equals("contains")) return values.containsKey(args[0]);
            if (n.equals("edit")) return Proxy.newProxyInstance(WorkspaceRegression.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.Editor.class}, (editor, action, data) -> {
                String op = action.getName();
                if (op.equals("apply")) return null;
                if (op.equals("commit")) return true;
                if (op.equals("remove")) values.remove(data[0]);
                else if (op.startsWith("put")) values.put((String)data[0], data[1]);
                else if (op.equals("clear")) values.clear();
                return editor;
            });
            return n.startsWith("get") ? values.getOrDefault(args[0], args[1]) : null;
        });
    }
    private static int passed;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++; System.out.println("PASS " + message);
    }
    private static Object get(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name); f.setAccessible(true); f.set(target, value);
    }
    private static Object call(Object target, String name, Class<?>[] args, Object... values) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, args); m.setAccessible(true); return m.invoke(target, values);
    }
    private static VideoDirectory.Child clip(Uri uri, String name, long bytes) {
        return new VideoDirectory.Child(uri, name, false, 0, bytes);
    }
    private static Uri uri(File root, String name) { return Uri.fromFile(new File(root, name)); }

    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        // app_process is not a normal app process; newer Android needs explicit font initialization.
        try { android.graphics.Typeface.class.getDeclaredMethod("loadPreinstalledSystemFontMap").invoke(null); }
        catch (NoSuchMethodException ignored) { }
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context system = (Context) thread.getMethod("getSystemContext").invoke(thread.getMethod("systemMain").invoke(null));
        File root = new File(args[0]);
        String apk = new File(root, "app.apk").getPath();
        PackageInfo archive = system.getPackageManager().getPackageArchiveInfo(apk, 0);
        archive.applicationInfo.sourceDir = apk;
        archive.applicationInfo.publicSourceDir = apk;
        Resources candidate = system.getPackageManager().getResourcesForApplication(archive.applicationInfo);
        Context context = system.createPackageContext("com.rita.pdftool", 0);
        Map<String, SharedPreferences> stores = new java.util.concurrent.ConcurrentHashMap<>();
        final ContentResolver[] resolver = {null};
        Host host = new Host(new ContextWrapper(context) {
            @Override public Resources getResources() { return candidate; }
            @Override public AssetManager getAssets() { return candidate.getAssets(); }
            @Override public ContentResolver getContentResolver() { return resolver[0] == null ? super.getContentResolver() : resolver[0]; }
            @Override public SharedPreferences getSharedPreferences(String n, int mode) { return stores.computeIfAbsent(n, k -> memory()); }
            @Override public Context getApplicationContext() { return this; }
            @Override public File getCacheDir() { return root; }
        });
        Prefs.init(host);
        motionPixels();
        controlMotion(host);
        VideoPrefs settings = new VideoPrefs(host);
        VideoHistory history = new VideoHistory(host);
        quickOptions(settings);
        Uri old = uri(root,"ep2.mp4"), moved = uri(root,"moved.mp4"), older = uri(root,"ep1.mp4"), next = uri(root,"ep10.mp4");
        history.save(new VideoHistory.Entry(older,"Episode 1",0,9000,true)); history.markOpened(older);
        Thread.sleep(3);
        history.save(new VideoHistory.Entry(old,"Episode 2",17000,60000,false)); history.markOpened(old);
        long opened = history.openedAt(old);
        // Exercise the production merge/relocation code after the system grant gate.
        check((boolean) call(history,"moveAuthorized",new Class<?>[]{Uri.class,Uri.class,String.class,Uri.class}, old,moved,"Episode 2",null)
                && history.openedAt(moved) == opened && history.openedAt(old) == 0
                && history.entries().get(0).uri.equals(moved), "relocation preserves open time and order");
        check((boolean) call(history,"relinkAuthorized",new Class<?>[]{VideoHistory.Entry.class,Uri.class,boolean.class,boolean.class},
                new VideoHistory.Entry(null,"Archived",0,60000,true),moved,true,true), "restores backup metadata");
        check(history.find(moved).position == 17000 && !history.find(moved).finished && history.isFavorite(moved),
                "completed backup cannot overwrite active rewatch");
        VideoDirectory.Child file2 = clip(moved,"ep2.mp4",20), file10 = clip(next,"ep10.mp4",30);
        VideoDirectory.Neighbors pair = VideoDirectory.neighbors(Arrays.asList(file10, file2, clip(older,"ep1.mp4",10)), moved);
        check(pair.previous.uri.equals(older) && pair.next.uri.equals(next), "episodes use same-folder natural order");
        check(VideoDirectory.neighbors(Arrays.asList(file10, file2), next).next == null, "last episode does not wrap");
        VideoBackup backup = new VideoBackup(host);
        VideoBackup.Record record = new VideoBackup.Record("ep10.mp4","/old/ep10.mp4",5000,40000,true,false,false,30);
        org.json.JSONObject json = new org.json.JSONObject().put("records", new org.json.JSONArray().put(record.json()));
        check(backup.previewPending(json) == 1 && backup.pending().isEmpty(), "video backup preview does not persist anything");
        backup.importData(json);
        check(backup.pending().get(record.key()).bytes == 30, "optional video file size round-trips");
        VideoRelinkBatch.Candidate match = new VideoRelinkBatch.Candidate(file10, Uri.fromFile(root), "z/ep10.mp4");
        VideoRelinkBatch.Candidate other = new VideoRelinkBatch.Candidate(clip(older,"ep10.mp4",23), Uri.fromFile(root), "a/ep10.mp4");
        Map<String,List<VideoRelinkBatch.Candidate>> matches = VideoRelinkBatch.match(backup.pending(),
                Collections.singletonMap("ep10.mp4", Arrays.asList(other,match)), u -> u.equals(next) ? 40000 : 50000);
        check(matches.get(record.key()).get(0) == match && matches.get(record.key()).size() == 2,
                "size and duration rank same-name candidates without resolving ambiguity");

        // Real card with a representative frame seeded through the player-cache API.
        new File(moved.getPath()).createNewFile();
        WorkspaceView workspace = new WorkspaceView(host, new SwipePager(host), null);
        Class<?> item = Class.forName("com.rita.pdftool.WorkspaceView$Item");
        List<?> items = (List<?>) call(workspace,"readItems",new Class<?>[]{boolean.class,int.class},false,3);
        check(call(workspace,"chooseResume",new Class<?>[]{List.class},items) == items.get(0), "home selects the active watch record");
        Object active = items.get(0);
        // A completed newer item without a readable next folder must not hide an active rewatch.
        history.save(new VideoHistory.Entry(older,"Episode 1",0,9000,true)); history.markOpened(older);
        List<?> completedFirst = (List<?>) call(workspace,"readItems",new Class<?>[]{boolean.class,int.class},false,3);
        Object fallback = call(workspace,"chooseResume",new Class<?>[]{List.class},completedFirst);
        check(fallback == completedFirst.get(1), "home skips the latest finished video when no next episode is available");
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            resolver[0] = fixtureDirectory();
            Uri externalFolder = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    Uri.parse("content://com.android.externalstorage.documents/tree/primary%3Aseason"), "primary:season");
            List<VideoDirectory.Child> external = VideoDirectory.children(host, externalFolder, Collections.emptyMap(), () -> false);
            check(external.size() == 2, "trashed video with its old display name is hidden from SAF results");
            Uri folder = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                    Uri.parse("content://fixture/tree/season"), "season");
            Uri ep2 = android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, "season/ep2");
            Uri ep10 = android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, "season/ep10");
            history.save(new VideoHistory.Entry(ep2,"ep2.mp4",0,9000,true,folder)); history.markOpened(ep2);
            List<?> recent = (List<?>) call(workspace,"readItems",new Class<?>[]{boolean.class,int.class},false,3);
            Object suggested = call(workspace,"chooseResume",new Class<?>[]{List.class},recent);
            check((boolean) get(suggested,"nextEpisode") && ((VideoHistory.Entry) get(suggested,"video")).uri.equals(ep10)
                    && history.find(ep10) == null, "finished episode proposes the next SAF sibling without adding history");
            history.save(new VideoHistory.Entry(ep10,"ep10.mp4",0,9000,true,folder));
            suggested = call(workspace,"chooseResume",new Class<?>[]{List.class},recent);
            check(((VideoHistory.Entry) get(suggested,"video")).uri.equals(moved), "already watched next episode is not recommended");
            resolver[0] = null;
        }
        FrameLayout disabled = addCard(workspace,item,active,settings,false);
        check(disabled.getChildAt(1).getVisibility() == View.INVISIBLE, "disabled video previews keep fallback");
        Bitmap frame = Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888);
        frame.eraseColor(0xff24a070);
        VideoThumbnails.rememberFrame(host,moved,frame,VideoThumbnails.generation());
        FrameLayout enabled = addCard(workspace,item,active,settings,true);
        check(enabled.getLayoutParams().width > enabled.getLayoutParams().height, "home artwork is landscape");
        ImageView image = (ImageView) enabled.getChildAt(1);
        homeResumeGroup(host, workspace, history, root, moved);
        videoMaintenance(host, history, backup, record, root, moved);
        if (args.length > 1) measureRows(workspace, root);
        awaitThumbnail(new Handler(Looper.getMainLooper()), image, SystemClock.uptimeMillis()+5000, host, root, moved);
        Looper.loop();
    }

    private static void quickOptions(VideoPrefs settings) {
        int originalCount = settings.quickEnabledCount();
        settings.setGrid(true);
        settings.setSort(2);
        settings.setRecentFilter(Prefs.RECENT_FINISHED);
        settings.setQuickOptions(false);
        check(settings.quickEnabledCount() == 0, "quick controls can disable all five video switches");
        settings.setQuickOptions(true);
        check(settings.quickEnabledCount() == 5, "quick controls can enable all five video switches");
        settings.setQuickOptions(null);
        check(settings.quickEnabledCount() == originalCount && settings.grid() && settings.sort() == 2
                        && settings.recentFilter() == Prefs.RECENT_FINISHED,
                "restoring quick defaults preserves video layout, sort and history filter");
    }

    private static void videoMaintenance(Host host, VideoHistory history, VideoBackup backup,
            VideoBackup.Record imported, File root, Uri original) throws Exception {
        Uri absent = uri(root, "missing.mp4");
        Uri folder = Uri.parse("content://fixture/tree/videos");
        VideoHistory.Entry before = new VideoHistory.Entry(absent, "Missing", 12000, 60000, false);
        VideoHistory.Entry finished = new VideoHistory.Entry(absent, "Missing", 0, 60000, true);
        history.save(before);
        check(VideoHistory.isUnavailable(host, absent, true)
                        && !VideoHistory.isUnavailable(host, absent, false)
                        && !VideoHistory.isUnavailable(host, original, true),
                "missing video suggestions distinguish readable local storage from missing permission");
        history.save(finished);
        history.markOpened(absent);
        history.save(new VideoHistory.Entry(original, "Playable", 5000, 40000, false));
        history.markOpened(original);
        check(history.removeRecentEntries(Collections.singletonList(before)) == 0,
                "unavailable cleanup skips a record updated after review");

        VideoHistory.Entry pin = new VideoHistory.Entry(original, "Pinned", 5000, 40000, false);
        String book = new File(root, "resume.pdf").getAbsolutePath();
        org.json.JSONArray pins = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("kind", Prefs.SCOPE_PDF).put("path", book))
                .put(pin.toJson().put("kind", HomeResumePins.VIDEO));
        host.getSharedPreferences(VideoHistory.STORE, Context.MODE_PRIVATE).edit()
                .putString("favorites", new org.json.JSONArray().put(finished.toJson()).toString())
                .putString("home_resume_pins", pins.toString())
                .putString("library_tree", folder.toString())
                .putLong("opened_legacy", 123)
                .apply();
        VideoPrefs settings = new VideoPrefs(host);
        settings.setResume(false);
        VideoFolderBlocks blocks = new VideoFolderBlocks(host);
        blocks.add("path:/fixture/hidden", "Hidden");
        check(history.removeRecentEntries(Collections.singletonList(finished)) == 1
                        && VideoHistory.lookup(history.entries(), absent) == null
                        && VideoHistory.lookup(history.entries(), original) != null
                        && history.find(absent).finished,
                "only selected recent rows are removed and favorite progress is kept");
        check(history.clearWatchHistory() && history.entries().isEmpty()
                        && history.openedAt(original) == 0 && history.openedAt(absent) == 0
                        && !host.getSharedPreferences(VideoHistory.STORE, Context.MODE_PRIVATE).contains("opened_legacy"),
                "clearing video history empties recents and all open timestamps");
        VideoHistory.Entry keptFavorite = history.favorites().get(0);
        HomeResumePins savedPins = new HomeResumePins(host);
        VideoHistory.Entry keptPin = savedPins.findVideo(original);
        check(history.isFavorite(absent) && !keptFavorite.finished && keptFavorite.duration == 60000
                        && keptPin != null && keptPin.position == 0 && keptPin.duration == 40000
                        && savedPins.entries().get(0).path.equals(book),
                "favorite and pinned video shortcuts survive with cleared progress, alongside book pins");
        check(folder.equals(history.tree()) && !settings.resume() && Prefs.getProgress(book).page == 11
                        && backup.pending().containsKey(imported.key()) && blocks.entries().size() == 1
                        && new File(original.getPath()).isFile() && !history.clearWatchHistory(),
                "video cleanup is repeatable and preserves library, backup, reading data and originals");
    }

    private static void homeResumeGroup(Host host, WorkspaceView workspace, VideoHistory history, File root, Uri video) throws Exception {
        File pdf = new File(root, "resume.pdf"), novel = new File(root, "resume.txt");
        pdf.createNewFile();
        novel.createNewFile();
        Prefs.setRecentRaw(pdf.getAbsolutePath());
        Prefs.setNovelRecentRaw(novel.getAbsolutePath());
        Prefs.setProgress(pdf.getAbsolutePath(), 11, 48, 0f);
        Prefs.setNovelPosition(novel.getAbsolutePath(), new Prefs.Progress(1, 8, 0.25f),
                new Prefs.NovelPosition(3, 8, 250, 0.25f, false));
        history.markOpened(video);
        Class<?>[] selection = {List.class, int.class};
        List<?> recent = (List<?>) call(workspace, "readItems", new Class<?>[]{boolean.class, int.class}, false, -1);
        List<?> selected = (List<?>) call(workspace, "chooseResumes", selection, recent, -1);
        check(selected.size() == 3 && ((VideoHistory.Entry) get(selected.get(0), "video")).uri.equals(video),
                "home keeps one primary video and two distinct book resume entries");
        check("第 12 / 48 页".equals(get(selected.get(1), "resumeProgress"))
                        && "第 4 章 · 全书 40%".equals(get(selected.get(2), "resumeProgress")),
                "the compact entries use their own page and chapter progress");
        View row = (View) call(workspace, "resumeRow", new Class<?>[]{selected.get(1).getClass()}, selected.get(1));
        check(row.isClickable() && row.isLongClickable() && row.getContentDescription().toString().contains("第 12 / 48 页"),
                "compact resume row opens, has a pin menu, and exposes progress to accessibility");
        HomeResumePins pins = new HomeResumePins(host);
        HomeResumePins.Pin pdfPin = new HomeResumePins.Pin(Prefs.SCOPE_PDF, pdf.getAbsolutePath(), null);
        check(pins.add(pdfPin, history) && new HomeResumePins(host).entries().size() == 1, "home pin persists in the shared store");
        selected = (List<?>) call(workspace, "chooseResumes", selection, recent, -1);
        check(selected.size() == 3 && (boolean) get(selected.get(0), "pinned")
                && pdf.getAbsolutePath().equals(get(selected.get(0), "path")), "pinned book leads without repeating in suggestions");
        Prefs.setRecentRaw("");
        recent = (List<?>) call(workspace, "readItems", new Class<?>[]{boolean.class, int.class}, false, -1);
        selected = (List<?>) call(workspace, "chooseResumes", selection, recent, -1);
        check(pdf.getAbsolutePath().equals(get(selected.get(0), "path")), "pin survives recent-list eviction");
        pins.remove(pdfPin, history);
        check(pins.entries().isEmpty(), "unpinning removes the shortcut");

        // Seed a pin that already holds a grant in the installed app. This isolated Context does not acquire grants.
        org.json.JSONArray saved = new org.json.JSONArray().put(history.find(video).toJson().put("kind", HomeResumePins.VIDEO));
        host.getSharedPreferences(VideoHistory.STORE, Context.MODE_PRIVATE).edit().putString("home_resume_pins", saved.toString()).apply();
        history.save(new VideoHistory.Entry(video, "Episode 2", 25000, 60000, false));
        history.remove(video);
        history.removeFavorite(video);
        check(history.find(video) != null && history.find(video).position == 25000,
                "pinned video retains and updates playback progress after leaving recent and favorites");
        pins.remove(new HomeResumePins.Pin(HomeResumePins.VIDEO, null, history.find(video)), history);
    }

    private static void motionPixels() {
        Bitmap bitmap = Bitmap.createBitmap(144, 100, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        try {
            android.graphics.RectF box = new android.graphics.RectF(12, 20, 132, 80);
            PageMotion.Sheen sheen = new PageMotion.Sheen(0xff3c705b, false);
            sheen.draw(canvas, box, 18, 0f);
            sheen.draw(canvas, box, 18, 1f);
            check(centroid(bitmap, 0, 0, 144, 100) < 0, "navigation sheen draws nothing before and after the sweep");
            sheen.draw(canvas, box, 18, .35f);
            float early = centroid(bitmap, 12, 20, 132, 80);
            bitmap.eraseColor(0);
            sheen.draw(canvas, box, 18, .65f);
            float late = centroid(bitmap, 12, 20, 132, 80);
            check(early >= 12 && late > early + 20 && late < 132, "navigation light travels across the active capsule");

            PageMotion.Ring ring = new PageMotion.Ring(0xff68aa8c, 2f);
            ring.setBounds(24, 6, 120, 94);
            bitmap.eraseColor(0);
            ring.draw(canvas);
            ring.progress = 1f;
            ring.draw(canvas);
            check(centroid(bitmap, 0, 0, 144, 100) < 0, "favorite pulse has no idle or trailing pixels");
            ring.progress = .44f;
            ring.draw(canvas);
            check(centroid(bitmap, 24, 6, 120, 94) > 0 && bitmap.getPixel(72, 50) == 0,
                    "favorite ripple is visible while leaving the star center clear");
        } finally { bitmap.recycle(); }
    }

    private static void controlMotion(Context context) throws Exception {
        // Give the isolated process a laid-out target without opening an activity or reading user data.
        View button = new View(context) {
            @Override public boolean isAttachedToWindow() { return true; }
            @Override public boolean isShown() { return true; }
        };
        int[] clicks = {0};
        PageMotion.click(button, v -> clicks[0]++);
        button.performClick();
        check(clicks[0] == 1 && button.getTag(R.id.page_motion_sweep) == null,
                "click action runs once even when the target has no layout");
        if (!PageMotion.animatorsEnabled()) return; // Respect the device's animation setting.
        PageMotion.tapAfterLayout(button);
        button.layout(0, 0, 144, 100);
        Drawable first = (Drawable) button.getTag(R.id.page_motion_sweep);
        check(first != null && first.getCallback() != null, "a newly laid out control gets the deferred sheen");
        ValueAnimator firstAnimator = (ValueAnimator) get(first, "animator");
        firstAnimator.setCurrentFraction(.5f);
        Bitmap bitmap = Bitmap.createBitmap(144, 100, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            button.draw(canvas);
            check(centroid(bitmap, 1, 1, 143, 99) > 0, "non-navigation control draws the sheen inside its bounds");
            first.setAlpha(0);
            bitmap.eraseColor(0);
            button.draw(canvas);
            check(centroid(bitmap, 0, 0, 144, 100) < 0, "control sheen honors drawable alpha");
        } finally { bitmap.recycle(); }
        button.performClick();
        Drawable next = (Drawable) button.getTag(R.id.page_motion_sweep);
        check(clicks[0] == 2 && next != null && next != first && first.getCallback() == null,
                "repeat taps keep the original action and replace the previous overlay");
        ((View.OnAttachStateChangeListener) next).onViewDetachedFromWindow(button);
        check(button.getTag(R.id.page_motion_sweep) == null && next.getCallback() == null,
                "detaching the target clears the active overlay");
        button.requestLayout();
        PageMotion.tapAfterLayout(button);
        Drawable last = (Drawable) button.getTag(R.id.page_motion_sweep);
        check(last != null, "a laid-out control does not wait for unchanged bounds");
        ((ValueAnimator) get(last, "animator")).end();
        check(button.getTag(R.id.page_motion_sweep) == null && last.getCallback() == null,
                "finishing the animation clears the overlay");
    }

    private static float centroid(Bitmap image, int left, int top, int right, int bottom) {
        int strength = 0, moment = 0;
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            int alpha = image.getPixel(x, y) >>> 24;
            if (alpha == 0) continue;
            if (x < left || x >= right || y < top || y >= bottom) throw new AssertionError("effect escaped control bounds");
            strength += alpha;
            moment += x * alpha;
        }
        return strength == 0 ? -1f : moment / (float) strength;
    }

    private static FrameLayout addCard(WorkspaceView ws, Class<?> item, Object active, VideoPrefs prefs, boolean enabled) throws Exception {
        prefs.setThumbnails(enabled); prefs.setResume(enabled);
        call(ws,"addResume",new Class<?>[]{item,boolean.class},active,true);
        LinearLayout stack = (LinearLayout)get(ws,"stack");
        LinearLayout card = (LinearLayout)stack.getChildAt(stack.getChildCount()-1);
        LinearLayout text = (LinearLayout) card.getChildAt(1);
        check(((TextView)text.getChildAt(2)).getText().toString().equals("00:17 / 01:00"), "home shows playback time and duration");
        LinearLayout actions = (LinearLayout) text.getChildAt(text.getChildCount() - 1);
        TextView open = (TextView) actions.getChildAt(actions.getChildCount() - 1);
        check(open.getText().toString().startsWith(enabled ? "继续观看" : "从头播放"),
                "home action respects resume preference");
        return (FrameLayout) card.getChildAt(0);
    }

    private static void measureRows(WorkspaceView ws, File root) throws Exception {
        List<String> paths = new ArrayList<>();
        for (int i = 0; i < 500; i++) paths.add(new File(root,"fixture-"+i+".pdf").getPath());
        // Favorites include missing files without opening or rendering them, giving a deterministic large row fixture.
        Prefs.setFavRaw(Prefs.FAV_SCOPE_PDF, Prefs.joinPathList(paths));
        List<?> rows = (List<?>) call(ws,"readItems",new Class<?>[]{boolean.class,int.class},true,0);
        ScrollView view = new ScrollView(ws.getContext());
        LinearLayout list = new LinearLayout(ws.getContext()); list.setOrientation(LinearLayout.VERTICAL); view.addView(list);
        set(ws,"results",list); set(ws,"visibleItems",rows); set(ws,"visibleCount",0);
        long started = SystemClock.uptimeMillis();
        for (int i=0;i<5;i++) call(ws,"appendRows",new Class<?>[]{int.class},40);
        int width=720, height=1200;
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        view.layout(0,0,width,height);
        long prepare = SystemClock.uptimeMillis() - started;
        Bitmap bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        long[] ms = new long[80];
        for(int i=0;i<ms.length;i++) {
            long t=System.nanoTime();
            view.scrollTo(0,i*90);
            view.draw(canvas);
            ms[i]=System.nanoTime()-t;
        }
        Arrays.sort(ms);
        System.out.println("PERF workspace_rows=200 indexed=500 bind_layout_ms="+prepare+" synthetic_draw_p95_ms="+ms[75]/1_000_000d);
        bitmap.recycle();
    }
    private static void awaitThumbnail(Handler handler, ImageView image, long deadline, Host host, File root, Uri video) {
        handler.postDelayed(() -> {
            if (image.getDrawable() == null && SystemClock.uptimeMillis() < deadline) {
                awaitThumbnail(handler,image,deadline,host,root,video); return;
            }
            try {
                check(image.getDrawable() != null && image.getVisibility() == View.VISIBLE, "cached video frame reaches home card");
                check(VideoThumbnails.diskBytes(host) > 0, "video preview reports its real disk size");
                File otherCache = new File(root, "separate-book-cover.jpg");
                otherCache.createNewFile();
                int[] completed = {0};
                java.util.function.Consumer<Boolean> done = cleared -> {
                    try {
                        check(cleared && VideoThumbnails.diskBytes(host) == 0 && otherCache.isFile()
                                        && new File(video.getPath()).isFile(),
                                "video cache cleanup leaves the original and other caches in place");
                        if (++completed[0] == 2) {
                            System.out.println("WORKSPACE REGRESSION COMPLETE: " + passed + " checks");
                            System.exit(0);
                        }
                    } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
                };
                VideoThumbnails.clear(host, done);
                VideoThumbnails.clear(host, done);
            } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        },25);
    }
}
