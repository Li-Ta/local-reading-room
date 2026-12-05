package com.rita.pdftool;

import android.net.Uri;
import java.io.File;
import java.util.*;

final class BookRelinkDialog {
    private final MainActivity activity;
    private final List<String> missing;
    private final Map<String, List<File>> candidates;
    private final Set<File> used = new HashSet<>();
    private int linked;

    private BookRelinkDialog(MainActivity activity, List<String> missing, Map<String, List<File>> candidates) {
        this.activity = activity; this.missing = missing; this.candidates = candidates;
    }

    static void show(MainActivity activity, Uri uri) {
        String path = LocalDocuments.path(uri, true);
        if (path == null) { activity.toast("请选择内部存储或 SD 卡上的实际书库目录"); return; }
        activity.toast("正在查找同名书籍…");
        BackupFormat.Backup snapshot = Prefs.exportBackup();
        new Thread(() -> {
            try {
                List<String> missing = BookRelink.missing(snapshot);
                Map<String, List<File>> candidates = BookRelink.collect(new File(path), missing);
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    new BookRelinkDialog(activity, missing, candidates).showMissing();
                });
            } catch (Exception e) { activity.runOnUiThread(() -> activity.toast("无法查找书籍：" + e.getMessage())); }
        }, "book-relink").start();
    }

    static void showSuggestions(MainActivity activity, Map<String, List<File>> candidates) {
        new BookRelinkDialog(activity, new ArrayList<>(candidates.keySet()), candidates).showMissing();
    }

    private void showMissing() {
        if (missing.isEmpty()) { finish(); return; }
        String[] labels = new String[missing.size()];
        for (int i = 0; i < labels.length; i++) {
            List<File> list = candidates.get(missing.get(i));
            labels[i] = missing.get(i) + "\n" + (list == null ? "所选目录没有匹配项" : list.size() + " 个同名候选");
        }
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(activity).setTitle("查找新位置 · " + missing.size() + " 本")
                .setItems(labels, (d, index) -> choose(missing.get(index)))
                .setNegativeButton("完成", (d, w) -> finish()).setOnCancelListener(d -> finish());
        Map<File, Integer> occurrences = new HashMap<>();
        for (String old : missing) for (File file : candidates.getOrDefault(old, Collections.emptyList()))
            occurrences.merge(file, 1, Integer::sum);
        Map<String, File> unique = new LinkedHashMap<>();
        for (String old : missing) {
            List<File> files = candidates.getOrDefault(old, Collections.emptyList());
            if (files.size() == 1 && occurrences.get(files.get(0)) == 1 && !used.contains(files.get(0)))
                unique.put(old, files.get(0));
        }
        if (!unique.isEmpty()) dialog.setNeutralButton("批量核对", (d, w) -> select(unique));
        dialog.show();
    }

    private void select(Map<String, File> unique) {
        List<String> paths = new ArrayList<>(unique.keySet());
        String[] labels = new String[paths.size()];
        boolean[] checked = new boolean[paths.size()];
        for (int i = 0; i < labels.length; i++) {
            String old = paths.get(i); File file = unique.get(old);
            labels[i] = old + "\n→ " + file.getAbsolutePath() + (file.isFile() ? " · " + Util.size(file.length()) : "");
        }
        // https://developer.android.com/reference/android/app/AlertDialog.Builder#setMultiChoiceItems(java.lang.CharSequence[],boolean[],android.content.DialogInterface.OnMultiChoiceClickListener)
        AppDialogs.builder(activity).setTitle("勾选确认是同一本的记录")
                .setMultiChoiceItems(labels, checked, (d, i, value) -> checked[i] = value)
                .setNegativeButton("返回", (d, w) -> showMissing())
                .setPositiveButton("关联已选", (d, w) -> {
                    int failed = 0;
                    for (int i = 0; i < checked.length; i++) if (checked[i]) {
                        String old = paths.get(i); File file = unique.get(old);
                        if (activity.relinkBook(old, file, -1)) { linked++; used.add(file); missing.remove(old); }
                        else failed++;
                    }
                    if (failed > 0) activity.toast(failed + " 条路径已变化，未关联");
                    showMissing();
                }).show();
    }

    private void choose(String old) {
        List<File> options = new ArrayList<>(candidates.getOrDefault(old, Collections.emptyList()));
        options.removeAll(used);
        if (options.isEmpty()) { activity.toast("没有可用的同名候选"); showMissing(); return; }
        String[] labels = new String[options.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = options.get(i).getAbsolutePath();
        AppDialogs.builder(activity).setTitle("请选择同一本书")
                .setItems(labels, (d, i) -> confirm(old, options.get(i)))
                .setNegativeButton("返回", (d, w) -> showMissing()).setOnCancelListener(d -> showMissing()).show();
    }

    private void confirm(String old, File file) {
        AppDialogs.builder(activity).setTitle("确认关联这一本？")
                .setMessage("旧路径：\n" + old + "\n\n新路径：\n" + file.getAbsolutePath()
                        + "\n\n同名不一定是同一本，请确认。只合并记录，不修改原文件。")
                .setPositiveButton("确认关联", (d, w) -> {
                    if (activity.relinkBook(old, file, -1)) { linked++; used.add(file); missing.remove(old); }
                    else activity.toast("路径已变化，未修改记录");
                    showMissing();
                }).setNegativeButton("取消", (d, w) -> showMissing()).setOnCancelListener(d -> showMissing()).show();
    }

    private void finish() {
        activity.toast(linked > 0 ? "已关联 " + linked + " 本" : missing.isEmpty() ? "没有需要关联的书籍" : "没有修改书籍记录");
        if (linked > 0) activity.recreate();
    }
}
