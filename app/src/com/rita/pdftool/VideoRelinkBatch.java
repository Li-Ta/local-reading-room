package com.rita.pdftool;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.ToLongFunction;

/** Read only the chosen SAF tree. Never use a backup hint as a live URI. */
final class VideoRelinkBatch {
    private static final int SCAN_LIMIT = 20_000, METADATA_LIMIT = 200, OPTIONS_LIMIT = 24, BATCH_LIMIT = 50;
    private final MainActivity host;
    private final VideoBackup backup;
    private final Map<String, VideoBackup.Record> pending;
    private final Map<String, List<Candidate>> matches;
    private final Set<Uri> used = new HashSet<>();

    static final class Candidate {
        final VideoDirectory.Child file;
        final Uri parent;
        final String location;
        long duration;
        Candidate(VideoDirectory.Child file, Uri parent, String location) {
            this.file = file; this.parent = parent; this.location = location;
        }
    }

    private VideoRelinkBatch(MainActivity host, VideoBackup backup, Map<String, VideoBackup.Record> pending,
                             Map<String, List<Candidate>> matches) {
        this.host = host; this.backup = backup; this.pending = pending; this.matches = matches;
    }

    static void show(MainActivity host, Uri tree) {
        VideoBackup backup = new VideoBackup(host.getApplicationContext());
        android.app.AlertDialog progress = AppDialogs.builder(host).setTitle("正在查找视频")
                .setMessage("只扫描刚才选择的目录，尚未修改记录。")
                .setNegativeButton("取消", null).show();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        progress.setOnDismissListener(d -> cancelled.set(true));
        new Thread(() -> {
            Map<String, VideoBackup.Record> pending = backup.pending();
            Map<String, List<Candidate>> matches;
            try { matches = pending.isEmpty() ? Collections.emptyMap()
                    : collect(host.getApplicationContext(), tree, pending, cancelled::get); }
            catch (IOException | RuntimeException e) {
                host.runOnUiThread(() -> {
                    if (!cancelled.get() && !host.isFinishing() && !host.isDestroyed()) {
                        progress.dismiss(); host.toast("无法读取所选目录");
                    }
                });
                return;
            }
            host.runOnUiThread(() -> {
                if (cancelled.get() || host.isFinishing() || host.isDestroyed()) return;
                progress.dismiss();
                if (pending.isEmpty()) { host.showVideoRelink(); return; }
                new VideoRelinkBatch(host, backup, pending, matches).review();
            });
        }, "video-backup-candidates").start();
    }

    private static String name(String value) { return value.toLowerCase(Locale.ROOT); }
    private static String basename(String value) { return value.substring(value.lastIndexOf('/') + 1); }

    private static Map<String, List<Candidate>> collect(Context context, Uri tree,
                  Map<String, VideoBackup.Record> pending, BooleanSupplier cancelled) throws IOException {
        Set<String> names = new HashSet<>();
        for (VideoBackup.Record record : pending.values()) {
            names.add(name(record.title));
            if (record.hint.startsWith("/")) names.add(name(basename(record.hint)));
        }
        Map<String, List<Candidate>> index = new HashMap<>();
        Map<Uri, String> folders = new HashMap<>();
        Deque<Uri> queue = new ArrayDeque<>();
        Uri root = VideoDirectory.root(tree);
        queue.add(root); folders.put(root, "");
        int seen = 0;
        while (!queue.isEmpty() && seen < SCAN_LIMIT && !cancelled.getAsBoolean()) {
            Uri parent = queue.removeFirst();
            String base = folders.get(parent);
            List<VideoDirectory.Child> children;
            try { children = VideoDirectory.children(context, parent, Collections.emptyMap(), cancelled); }
            catch (IOException | RuntimeException error) {
                if (parent.equals(root)) throw error;
                continue;
            }
            for (VideoDirectory.Child child : children) {
                if (++seen > SCAN_LIMIT || cancelled.getAsBoolean()) break;
                String location = base + child.name;
                if (child.folder) {
                    if (!folders.containsKey(child.uri)) { folders.put(child.uri, location + "/"); queue.add(child.uri); }
                } else if (names.contains(name(child.name))) {
                    List<Candidate> options = index.computeIfAbsent(name(child.name), ignored -> new ArrayList<>());
                    // Keep one extra to signal overflow; an overfull name can never look unique.
                    if (options.size() <= OPTIONS_LIMIT) options.add(new Candidate(child, parent, location));
                }
            }
        }
        Map<Uri, Long> durations = new HashMap<>();
        return match(pending, index, uri -> {
            if (cancelled.getAsBoolean() || durations.size() >= METADATA_LIMIT && !durations.containsKey(uri)) return 0;
            return durations.computeIfAbsent(uri, key -> duration(context, key));
        });
    }

    static Map<String, List<Candidate>> match(Map<String, VideoBackup.Record> pending,
                  Map<String, List<Candidate>> index, ToLongFunction<Uri> duration) {
        Map<String, List<Candidate>> matches = new LinkedHashMap<>();
        for (Map.Entry<String, VideoBackup.Record> entry : pending.entrySet()) {
            VideoBackup.Record record = entry.getValue();
            Set<Candidate> found = new LinkedHashSet<>(index.getOrDefault(name(record.title), Collections.emptyList()));
            if (record.hint.startsWith("/")) found.addAll(index.getOrDefault(name(basename(record.hint)), Collections.emptyList()));
            if (found.isEmpty()) continue;
            List<Candidate> candidates = new ArrayList<>(found);
            for (Candidate candidate : candidates) {
                if (record.duration > 0 || candidates.size() == 1) {
                    long measured = duration.applyAsLong(candidate.file.uri);
                    if (measured > 0) candidate.duration = measured;
                }
            }
            candidates.sort(Comparator.<Candidate>comparingInt(c -> score(record, c)).reversed().thenComparing(c -> c.location));
            matches.put(entry.getKey(), candidates);
        }
        return matches;
    }

    private static int score(VideoBackup.Record record, Candidate candidate) {
        return (record.bytes > 0 && candidate.file.bytes == record.bytes ? 2 : 0)
                + (record.duration > 0 && candidate.duration > 0 && Math.abs(record.duration - candidate.duration) <= 1000 ? 1 : 0);
    }

    private static long duration(Context context, Uri uri) {
        // https://developer.android.com/reference/android/media/MediaMetadataRetriever#METADATA_KEY_DURATION
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, uri);
            return Math.max(0, Long.parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
        } catch (RuntimeException ignored) { return 0; }
        finally { try { retriever.release(); } catch (IOException | RuntimeException ignored) { } }
    }

    private void review() {
        Map<Uri, Integer> occurrences = new HashMap<>();
        for (List<Candidate> list : matches.values()) for (Candidate c : list) occurrences.merge(c.file.uri, 1, Integer::sum);
        List<String> unique = new ArrayList<>(), manual = new ArrayList<>();
        for (Map.Entry<String, List<Candidate>> e : matches.entrySet()) {
            if (e.getValue().stream().allMatch(candidate -> used.contains(candidate.file.uri))) continue;
            Candidate c = e.getValue().get(0);
            if (e.getValue().size() == 1 && occurrences.get(c.file.uri) == 1 && !used.contains(c.file.uri)
                    && compatible(pending.get(e.getKey()), c)) unique.add(e.getKey());
            else manual.add(e.getKey());
        }
        String summary = "可批量核对 " + unique.size() + " 条，需逐条核对 " + manual.size() + " 条，未找到同名候选 "
                + (pending.size() - unique.size() - manual.size()) + " 条。\n\n最多扫描 " + SCAN_LIMIT + " 个条目；同名不代表同一个文件。";
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(host).setTitle("视频关联候选").setMessage(summary)
                .setNegativeButton("返回", (d, w) -> host.showVideoRelink());
        if (!unique.isEmpty()) dialog.setPositiveButton("批量核对", (d,w) -> select(unique.subList(0, Math.min(BATCH_LIMIT, unique.size()))));
        if (!manual.isEmpty()) dialog.setNeutralButton("逐条选择", (d,w) -> manual(manual));
        dialog.show();
    }

    private static boolean compatible(VideoBackup.Record record, Candidate c) {
        return (record.bytes <= 0 || c.file.bytes < 0 || record.bytes == c.file.bytes)
                && (record.duration <= 0 || c.duration <= 0 || Math.abs(record.duration - c.duration) <= 1000);
    }

    private void select(List<String> keys) {
        String[] labels = new String[keys.size()];
        boolean[] checked = new boolean[keys.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = describe(keys.get(i), matches.get(keys.get(i)).get(0));
        // https://developer.android.com/reference/android/app/AlertDialog.Builder#setMultiChoiceItems(java.lang.CharSequence[],boolean[],android.content.DialogInterface.OnMultiChoiceClickListener)
        AppDialogs.builder(host).setTitle("勾选要关联的记录（默认不选）")
                .setMultiChoiceItems(labels, checked, (d, i, value) -> checked[i] = value)
                .setNegativeButton("返回", (d,w) -> review())
                .setPositiveButton("关联已选", (d,w) -> {
                    Map<String, Candidate> selected = new LinkedHashMap<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) {
                        String key = keys.get(i);
                        selected.put(key, matches.get(key).get(0));
                    }
                    link(selected);
                }).show();
    }

    private void manual(List<String> keys) {
        String[] labels = new String[keys.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = pending.get(keys.get(i)).title;
        AppDialogs.builder(host).setTitle("选择要核对的视频").setItems(labels, (d,i) -> {
            String key = keys.get(i);
            List<Candidate> options = new ArrayList<>(matches.get(key));
            options.removeIf(c -> used.contains(c.file.uri));
            String[] choices = new String[Math.min(OPTIONS_LIMIT, options.size())];
            for (int n = 0; n < choices.length; n++) choices[n] = describe(key, options.get(n));
            AppDialogs.builder(host).setTitle(options.size() > choices.length ? "前 24 个候选 · 可返回手动选文件" : "选择同一个视频")
                    .setItems(choices, (dialog,n) -> AppDialogs.builder(host).setTitle("确认关联这条记录？")
                            .setMessage(describe(key, options.get(n)) + "\n\n只恢复记录，不会修改原文件。")
                            .setNegativeButton("返回", (c,w) -> review())
                            .setPositiveButton("确认关联", (c,w) -> link(Collections.singletonMap(key, options.get(n)))).show())
                    .setNegativeButton("返回", (c,w) -> review()).show();
        }).setNegativeButton("返回", (d,w) -> review()).show();
    }

    private String describe(String key, Candidate c) {
        VideoBackup.Record record = pending.get(key);
        return record.title + " → " + c.location + "\n大小：" + size(record.bytes) + " → " + size(c.file.bytes)
                + " · 时长：" + time(record.duration) + " → " + time(c.duration);
    }

    private static String size(long n) { return n < 0 ? "未知" : Util.size(n); }
    private static String time(long n) { return n <= 0 ? "未知" : VideoHistory.time((int) Math.min(Integer.MAX_VALUE, n)); }

    private void link(Map<String, Candidate> selected) {
        if (selected.isEmpty()) { review(); return; }
        Map<String, VideoBackup.Link> request = new LinkedHashMap<>();
        for (Map.Entry<String, Candidate> e : selected.entrySet()) {
            Candidate c = e.getValue();
            if (!used.contains(c.file.uri))
                request.put(e.getKey(), new VideoBackup.Link(c.file.uri, c.parent, c.file.name));
        }
        android.app.AlertDialog progress = AppDialogs.builder(host).setTitle("正在恢复视频记录")
                .setMessage("正在核对 " + selected.size() + " 条记录的读取权限…")
                .setCancelable(false).show();
        new Thread(() -> {
            Set<String> restored;
            try { restored = backup.linkAll(request); }
            catch (org.json.JSONException | RuntimeException error) { restored = Collections.emptySet(); }
            Set<String> done = restored;
            host.runOnUiThread(() -> {
                if (host.isDestroyed() || host.isFinishing()) return;
                progress.dismiss();
                for (String key : done) {
                    used.add(request.get(key).video);
                    pending.remove(key);
                    matches.remove(key);
                }
                if (!done.isEmpty()) host.onVideoBackupLinked();
                int failed = selected.size() - done.size();
                host.toast("已关联 " + done.size() + " 条，未关联 " + failed + " 条"
                        + (failed > 0 ? "。未成功的记录仍保留，请检查读取权限或最近记录容量" : ""));
                if (!pending.isEmpty()) review();
            });
        }, "video-backup-restore").start();
    }
}
