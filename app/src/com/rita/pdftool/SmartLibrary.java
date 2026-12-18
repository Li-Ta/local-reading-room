package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.IntConsumer;

import com.rita.pdftool.LibraryCheck.Entry;

/** One cancellable job at a time; large result sets use the platform's recycling ListView. */
final class SmartLibrary {
    private final MainActivity host;
    private LibraryInventory inventory;
    private LibraryCheck.Result checks;
    private AlertDialog busy;
    private volatile Thread worker;
    private Entry browsing;
    private boolean browsingDuplicate;
    private OriginalRemoval originalJob;
    private DuplicateRemoval removing;
    private DuplicateBatch.Job batchJob;
    private boolean inspected;
    private static final long MB = 1024L * 1024;

    SmartLibrary(MainActivity host) { this.host = host; }

    void start() { scan(false); }

    void close() {
        host.checkingLibrary(null);
        browsing = null;
        if (originalJob != null) { originalJob.stop(); originalJob = null; }
        if (removing != null) { removing.cancel(); removing = null; }
        if (batchJob != null) { batchJob.cancel(); batchJob = null; }
        Thread task = worker;
        worker = null;
        if (task != null) task.interrupt();
        if (busy != null) { busy.dismiss(); busy = null; }
    }

    private boolean alive() { return !host.isDestroyed() && !host.isFinishing(); }

    private TextView statusView(String text) {
        TextView status = Ui.text(host, text, 14, Palette.textMain(host));
        int margin = Ui.dp(host, 22);
        status.setPadding(margin, margin, margin, margin);
        return status;
    }

    private LibraryCheck.Monitor monitor(TextView status, boolean verifying) {
        Thread task = Thread.currentThread();
        DuplicateBatch.Job job = batchJob;
        return new LibraryCheck.Monitor() {
            long last;
            public boolean cancelled() { return task != worker || task.isInterrupted(); }
            public void progress(String label, int done, int total) {
                long now = SystemClock.uptimeMillis();
                if (now - last < 150) return;
                last = now;
                String counter = job == null ? "" : "第 " + (job.done() + 1) + " / " + job.count()
                        + " 份  ·  已删除 " + job.removed.size() + " 份\n\n";
                host.runOnUiThread(() -> {
                    if (task != worker || !alive()) return;
                    status.setText(counter + label + "  " + done + (verifying ? "%\n\n两份内容仍然相同才会删除。"
                            : (total > 0 ? " / " + total : " 个") + "\n\n扫描只在本机进行，不会自动删除或移动文件"));
                });
            }
        };
    }

    private void scan(boolean inspect) { scan(inspect, null); }

    private void scan(boolean inspect, Entry focus) {
        if (worker != null || !alive()) return;
        host.checkingLibrary(this);
        TextView status = statusView("正在统计已授权的目录…");
        busy = AppDialogs.builder(host).setTitle(inspect ? "检查文件与重复内容" : "智能书库")
                .setView(status).setNegativeButton("取消", (d,w) -> close())
                .setOnCancelListener(d -> close()).show();
        busy.setCanceledOnTouchOutside(false);
        worker = new Thread(() -> {
            Thread task = Thread.currentThread();
            LibraryCheck.Monitor monitor = monitor(status, false);
            try {
                LibraryInventory next = new LibraryInventory(host, monitor);
                next.scan(false);
                LibraryCheck.Result result = new LibraryCheck(monitor).analyze(next.files, inspect);
                LibraryCheck.check(monitor);
                host.runOnUiThread(() -> {
                    if (task != worker || !alive()) return;
                    close();
                    inventory = next;
                    checks = result;
                    inspected = inspect;
                    if (focus == null) dashboard();
                    else returnToDuplicates(focus);
                });
            } catch (CancellationException ignored) {
                // The owning dialog or activity has gone away.
            } catch (RuntimeException error) {
                host.runOnUiThread(() -> {
                    if (task != worker || !alive()) return;
                    close();
                    host.toast("未能完成检查，请核对目录授权后重试");
                });
            }
        }, "smart-library");
        worker.start();
    }

    private void dashboard() {
        if (!alive()) return;
        LibraryInventory inv = inventory;
        List<String> rows = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        rows.add("重复文件  ·  " + checks.duplicates.size() + " 组\n批量删除可每组保留一份，预计节省 " + Util.size(checks.redundant));
        actions.add(() -> groups(true));
        rows.add("名称相似  ·  " + checks.similar.size() + " 组\n内容可能不同，请核对后手动删除");
        actions.add(() -> groups(false));
        rows.add("大文件\n按大小降序查看，支持 10 / 100 / 500 MB 和 1 GB");
        actions.add(this::largeFiles);
        rows.add("未读与未看  ·  " + inv.unread + " 项\n按文件大小排列");
        actions.add(() -> filter("未读与未看", e -> e.unread));
        for (int k = 0; k < 4; k++) {
            final int kind = k;
            long percent = inv.totalBytes == 0 ? 0 : Math.round(100.0 * inv.bytes[k] / inv.totalBytes);
            rows.add(LibraryInventory.TYPES[k] + "  ·  " + inv.totals[k] + " 项\n"
                    + Util.size(inv.bytes[k]) + "  ·  已知大小的 " + percent + "%");
            actions.add(() -> filter(LibraryInventory.TYPES[kind], e -> e.kind == kind));
        }
        rows.add("待核对文件  ·  " + checks.issues.size() + " 项\n空文件、读取失败" + (inspected ? "或文件头异常" : "或校验时变动"));
        actions.add(() -> showFiles("待核对文件", new ArrayList<>(checks.issues.keySet())));
        if (!inspected) {
            rows.add("进一步检查文件头\n重新扫描并读取文件开头，不进行完整解码");
            actions.add(() -> scan(true));
        }
        rows.add("空文件夹  ·  " + inv.empty.size() + " 个\n仅统计实际为空的本地子目录");
        actions.add(() -> showText("空文件夹", new ArrayList<>(inv.empty)));
        rows.add("书籍位置变化  ·  " + inv.moved.size() + " 项\n为最近和收藏中的失效路径查找同名候选");
        actions.add(() -> {
            if (inv.moved.isEmpty()) empty(this::dashboard);
            else BookRelinkDialog.showSuggestions(host, inv.moved);
        });
        rows.add("查看扫描范围与限制\n" + (inv.needsAccess ? "部分目录未获授权  ·  " : "")
                + "跳过 " + inv.failed + " 处" + (inv.limited ? "  ·  达到扫描上限" : ""));
        actions.add(() -> AppDialogs.builder(host).setTitle("扫描说明")
                .setMessage("沿用四个书库的目录和屏蔽设置。每类最多 2 万项，扫描不会自动删除或移动原文件。"
                        + "\n\n图片目录漫画 " + checks.skippedFolders + " 卷计入容量，整卷不参与文件查重。"
                        + "大小未知 " + inv.unknown + " 项不计入已知容量或重复组。"
                        + "\n\n同大小文件经完整 SHA-256 校验后分组。可逐份核对，或点「批量删除」为每组选择一份保留。名称相似只作为线索。空文件、异常文件头不能直接证明损坏。"
                        + "\n\n大文件、名称相似等列表可手动删除原文件，不会自动保留副本。删除不进回收站。只读目录请使用文件管理器。")
                .setPositiveButton("返回", (d,w) -> dashboard()).setOnCancelListener(d -> dashboard()).show());
        String title = inv.files.size() + " 项  ·  " + Util.size(inv.totalBytes);
        if (inv.needsAccess || inv.limited || inv.failed > 0) title = "部分结果  ·  " + title;
        AppDialogs.builder(host).setTitle(title)
                .setAdapter(adapter(rows.size(), rows::get), (d,i) -> actions.get(i).run())
                .setNeutralButton("重新检查", (d,w) -> scan(inspected))
                .setNegativeButton("完成", null).show();
    }

    private void largeFiles() {
        long[] sizes = {10,100,500,1024};
        String[] names = {"至少 10 MB","至少 100 MB","至少 500 MB","至少 1 GB"};
        showList("大文件", sizes.length, i -> names[i], i ->
                filter(names[i], file -> file.bytes >= sizes[i] * MB), this::dashboard);
    }

    private void groups(boolean same) {
        List<List<Entry>> groups = same ? checks.duplicates : checks.similar;
        String title = same ? "重复文件" : "名称相似";
        if (groups.isEmpty()) { empty(this::dashboard); return; }
        BaseAdapter rows = adapter(groups.size(), i -> {
            List<Entry> group = groups.get(i);
            return group.get(0).name + "\n" + group.size() + " 项  ·  "
                    + (same ? "预计可节省 " + Util.size(LibraryCheck.extra(group)) : "请逐项核对内容");
        });
        AlertDialog.Builder dialog = AppDialogs.builder(host).setTitle(title + "  ·  " + groups.size() + " 组")
                .setAdapter(rows, (d,i) -> {
                    if (same) duplicateGroup(groups.get(i));
                    else new ResultFiles(title + "  ·  " + (i + 1), groups.get(i), true).show();
                }).setNegativeButton("返回", (d,w) -> dashboard()).setOnCancelListener(d -> dashboard());
        if (same) dialog.setNeutralButton("批量删除", (d,w) -> startBatch());
        dialog.show();
    }

    private void filter(String title, java.util.function.Predicate<Entry> match) {
        List<Entry> entries = new ArrayList<>();
        for (Entry file : inventory.files) if (match.test(file)) entries.add(file);
        showFiles(title, entries);
    }

    private void showText(String title, List<String> paths) {
        showList(title, paths.size(), paths::get, i -> AppDialogs.builder(host).setTitle(title)
                .setMessage(paths.get(i)).setPositiveButton("返回", (d,w) -> showText(title, paths))
                .setOnCancelListener(d -> showText(title, paths)).show(), this::dashboard);
    }

    private String details(Entry file) {
        String issue = checks.issues.get(file);
        return LibraryInventory.TYPES[file.kind] + "  ·  " + (file.bytes < 0 ? "大小未知" : Util.size(file.bytes))
                + (file.favorite ? "  ·  已收藏" : "") + "  ·  " + file.progress
                + (issue == null ? "" : "\n" + issue) + "\n" + file.path;
    }

    private void showFiles(String title, List<Entry> files) {
        if (files.isEmpty()) { empty(this::dashboard); return; }
        new ResultFiles(title, files, false).show();
    }

    private boolean writable() {
        return Build.VERSION.SDK_INT >= 30 && Util.hasAllFiles(host);
    }

    /** Ordinary results never preselect an item, including groups based only on similar names. */
    private final class ResultFiles {
        final String title;
        final List<Entry> files;
        final boolean similar;
        int position;
        AlertDialog list;

        ResultFiles(String title, List<Entry> files, boolean similar) {
            this.title = title;
            this.files = files;
            this.similar = similar;
        }

        void back() {
            if (similar && !checks.similar.isEmpty()) groups(false);
            else dashboard();
        }

        void show() {
            if (!alive()) return;
            if (files.isEmpty() || similar && !checks.similar.contains(files)) { back(); return; }
            boolean access = writable();
            BaseAdapter rows = adapter(files.size(), i -> line(files.get(i)), false,
                    i -> access && local(files.get(i)) ? "删除" : "定位", i -> {
                        if (!list.isShowing()) return;
                        position = list.getListView().getFirstVisiblePosition();
                        list.dismiss();
                        Entry file = files.get(i);
                        if (access && local(file)) confirmOriginal(Collections.singletonList(file), this::show);
                        else browse(file, false, this::show);
                    });
            AlertDialog.Builder dialog = AppDialogs.builder(host).setTitle(title + "  ·  " + files.size())
                    .setAdapter(rows, (d,i) -> {
                        position = list.getListView().getFirstVisiblePosition();
                        showDetails(files.get(i));
                    })
                    .setNegativeButton("返回", (d,w) -> back()).setOnCancelListener(d -> back());
            if (access && files.stream().anyMatch(this::local))
                dialog.setNeutralButton("多选删除", (d,w) -> {
                    position = list.getListView().getFirstVisiblePosition();
                    select(new LinkedHashSet<>());
                });
            list = dialog.show();
            if (position > 0) list.getListView().setSelection(Math.min(position, files.size() - 1));
        }

        boolean local(Entry file) { return file.source instanceof LibraryCheck.LocalFile; }
        String line(Entry file) { return file.name + "\n" + details(file); }

        void showDetails(Entry file) {
            AlertDialog.Builder dialog = AppDialogs.builder(host).setTitle(file.name)
                    .setNeutralButton("文件管理器", (d,w) -> browse(file, false, () -> showDetails(file)))
                    .setOnCancelListener(d -> show());
            if (writable() && local(file)) {
                dialog.setMessage(details(file)).setNegativeButton("打开", (d,w) -> { show(); open(file); })
                        .setPositiveButton("删除原文件", (d,w) ->
                                confirmOriginal(Collections.singletonList(file), () -> showDetails(file)));
            } else {
                String reason = file.source == null ? "图片文件夹请到漫画书库或文件管理器处理。"
                        : "当前只有读取权限，请到文件管理器中处理。";
                dialog.setMessage(details(file) + "\n\n" + reason)
                        .setNegativeButton("返回", (d,w) -> show())
                        .setPositiveButton("打开", (d,w) -> { show(); open(file); });
            }
            dialog.show();
        }

        void select(Set<Entry> selected) {
            List<Entry> eligible = new ArrayList<>();
            for (Entry file : files) if (local(file)) eligible.add(file);
            ListView choices = new ListView(host);
            choices.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
            choices.setAdapter(new ArrayAdapter<Entry>(host, android.R.layout.simple_list_item_multiple_choice, eligible) {
                @Override public View getView(int i, View view, ViewGroup parent) {
                    CheckedTextView row = (CheckedTextView)super.getView(i, view, parent);
                    row.setSingleLine(false);
                    row.setText(line(eligible.get(i)));
                    row.setTextSize(14);
                    row.setTextColor(Palette.textMain(host));
                    row.setPadding(Ui.dp(host,18), Ui.dp(host,10), Ui.dp(host,14), Ui.dp(host,10));
                    return row;
                }
            });
            for (int i = 0; i < eligible.size(); i++)
                if (selected.contains(eligible.get(i))) choices.setItemChecked(i, true);
            AlertDialog dialog = AppDialogs.builder(host).setTitle("勾选要删除的原文件")
                    .setView(choices).setNegativeButton("返回", (d,w) -> show()).setOnCancelListener(d -> show())
                    .setPositiveButton("下一步", (d,w) -> confirmOriginal(selected, () -> select(selected))).show();
            Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setEnabled(!selected.isEmpty());
            choices.setOnItemClickListener((parent,row,i,id) -> {
                if (choices.isItemChecked(i)) selected.add(eligible.get(i));
                else selected.remove(eligible.get(i));
                next.setEnabled(!selected.isEmpty());
                next.setText("下一步（" + selected.size() + "）");
            });
        }

        void confirmOriginal(Collection<Entry> selected, Runnable cancel) {
            if (selected.isEmpty()) { show(); return; }
            OriginalRemoval job = new OriginalRemoval(selected);
            int count = job.targets.size();
            String warning = (similar ? "名称相似不代表内容相同。" : "")
                    + "可能删掉唯一一份。原文件不进回收站，收藏和进度记录保留。";
            AlertDialog.Builder dialog = AppDialogs.builder(host)
                    .setNegativeButton("取消", (d,w) -> cancel.run()).setOnCancelListener(d -> cancel.run())
                    .setPositiveButton("删除原文件", (d,w) -> removeOriginals(job, this));
            if (count == 1) {
                Entry file = job.targets.get(0);
                dialog.setTitle("永久删除原文件？").setMessage(details(file) + "\n\n" + warning)
                        .setNeutralButton("文件管理器", (d,w) -> browse(file, false, cancel));
            } else {
                String summary = "永久删除 " + count + " 个文件，合计 " + Util.size(job.bytes)
                        + (job.favorites == 0 ? "" : "，含 " + job.favorites + " 个收藏") + "？\n" + warning;
                dialog.setCustomTitle(statusView(summary))
                        .setAdapter(adapter(count, i -> line(job.targets.get(i)), true), null);
            }
            dialog.show();
        }
    }

    private void removeOriginals(OriginalRemoval job, ResultFiles page) {
        if (!alive() || worker != null) return;
        host.checkingLibrary(this);
        originalJob = job;
        int total = job.targets.size();
        TextView status = statusView("正在核对文件…");
        busy = AppDialogs.builder(host).setTitle("删除原文件").setView(status).setCancelable(false)
                .setNegativeButton("停止删除", null).show();
        Button stop = busy.getButton(AlertDialog.BUTTON_NEGATIVE);
        stop.setOnClickListener(v -> { job.stop(); stop.setEnabled(false); stop.setText("正在停止…"); });
        worker = new Thread(() -> {
            Thread task = Thread.currentThread();
            long[] last = {0};
            try {
                job.execute(this::writable, index -> {
                    long now = SystemClock.uptimeMillis();
                    if (now - last[0] < 150) return;
                    last[0] = now;
                    host.runOnUiThread(() -> {
                        if (worker == task && alive()) status.setText("正在删除 " + index + " / " + total);
                    });
                });
                forget(job.removed);
                if (!page.similar) page.files.removeIf(job.removed::contains);
            } catch (RuntimeException error) {
                host.runOnUiThread(() -> {
                    if (worker != task || !alive()) return;
                    close();
                    if (job.kinds != 0) host.libraryFilesChanged(job.kinds);
                    host.toast("已删除 " + job.removed.size() + " 个原文件，操作中断，正在重新检查");
                    scan(inspected);
                });
                return;
            }
            host.runOnUiThread(() -> {
                if (worker != task || !alive()) return;
                close();
                if (job.kinds != 0) host.libraryFilesChanged(job.kinds);
                if (job.removed.size() == total) {
                    host.toast("已删除 " + total + " 个原文件");
                    page.show();
                    return;
                }
                Runnable back = () -> { if (job.changed > 0) scan(inspected); else page.show(); };
                AppDialogs.builder(host).setTitle("删除结果")
                        .setMessage("已删除 " + job.removed.size() + " 个原文件"
                                + (job.changed > 0 ? "\n已变动或无法核对，跳过 " + job.changed + " 个" : "")
                                + (job.denied > 0 ? "\n无法删除 " + job.denied + " 个，请检查权限或使用文件管理器" : "")
                                + (job.pending() > 0 ? "\n未处理 " + job.pending() + " 个" : ""))
                        .setPositiveButton(job.changed > 0 ? "重新检查" : "返回", (d,w) -> back.run())
                        .setOnCancelListener(d -> back.run()).show();
            });
        }, "delete-originals");
        worker.start();
    }

    private void open(Entry file) {
        if (file.kind == LibraryInventory.VIDEO)
            VideoActivity.open(host, LibraryInventory.videoUri(file), inventory.parents.get(file.identity));
        else if (file.kind == Prefs.SCOPE_NOVEL) host.openNovel(file.path);
        else host.openPdf(file.path);
    }

    private void duplicateGroup(List<Entry> group) {
        showList("点选要处理的副本", group.size(), i -> group.get(i).name + "\n" + details(group.get(i)),
                i -> duplicateDetails(group, group.get(i)), () -> groups(true));
    }

    private void duplicateDetails(List<Entry> group, Entry file) {
        Runnable back = () -> duplicateGroup(group);
        DuplicateRemoval removal = writable()
                ? DuplicateRemoval.forFile(checks, group, file) : null;
        AlertDialog.Builder dialog = AppDialogs.builder(host).setTitle(file.name)
                .setNeutralButton("文件管理器", (d,w) -> browse(file, true, () -> duplicateDetails(group, file)))
                .setOnCancelListener(d -> back.run());
        if (removal == null) {
            dialog.setMessage(details(file) + "\n\n这份文件仅供查看，可到文件管理器中处理。")
                    .setNegativeButton("返回", (d,w) -> back.run())
                    .setPositiveButton("打开", (d,w) -> { back.run(); open(file); });
        } else {
            dialog.setMessage(details(file))
                    .setNegativeButton("打开", (d,w) -> { back.run(); open(file); })
                    .setPositiveButton("删除此份", (d,w) -> confirm(group, removal));
        }
        dialog.show();
    }

    private void browse(Entry file, boolean duplicate, Runnable back) {
        try {
            Uri folder = LocalDocuments.containingFolder(file.path, inventory.parents.get(file.identity));
            if (folder != null) {
                // A file manager uses its own access. Never forward a tree grant or file:// URI.
                host.startActivity(new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR));
                browsing = file;
                browsingDuplicate = duplicate;
                host.checkingLibrary(this);
                return;
            }
        } catch (android.content.ActivityNotFoundException | IllegalArgumentException | SecurityException ignored) { }
        AppDialogs.builder(host).setTitle("无法直接打开所在目录")
                .setMessage("请在文件管理器中搜索文件名，核对位置后再删除。\n\n" + file.name + "\n" + file.path)
                .setNegativeButton("返回", (d,w) -> back.run())
                .setOnCancelListener(d -> back.run())
                .setPositiveButton("复制文件名", (d,w) -> {
                    try {
                        host.getSystemService(ClipboardManager.class)
                                .setPrimaryClip(ClipData.newPlainText("文件名", file.name));
                        host.toast("已复制文件名");
                    } catch (RuntimeException e) { host.toast("无法复制文件名"); }
                    back.run();
                }).show();
    }

    void onResume() {
        if (browsing == null) return;
        Entry file = browsing;
        browsing = null;
        FileStatCache.invalidate(file.path);
        host.libraryFilesChanged(1 << file.kind);
        scan(inspected, browsingDuplicate ? file : null);
    }

    private void confirm(List<Entry> group, DuplicateRemoval removal) {
        Entry file = removal.target;
        Runnable back = () -> duplicateDetails(group, file);
        AppDialogs.builder(host).setTitle("永久删除这一份？")
                .setMessage("将删除\n" + details(file) + "\n\n将保留\n" + details(removal.keep)
                        + "\n\n只删除上方选中的文件，不进回收站。原有收藏和进度不会自动转移。")
                .setNegativeButton("取消", (d,w) -> back.run()).setOnCancelListener(d -> back.run())
                .setPositiveButton("删除此份", (d,w) -> remove(group, removal)).show();
    }

    private void remove(List<Entry> group, DuplicateRemoval removal) {
        if (worker != null || !alive()) return;
        host.checkingLibrary(this);
        removing = removal;
        TextView status = statusView("正在重新校验两份文件…");
        busy = AppDialogs.builder(host).setTitle("删除前核对").setView(status).setCancelable(false)
                .setNegativeButton("取消删除", null).show();
        busy.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            if (!removal.cancel()) return;
            close();
            duplicateGroup(group);
        });
        worker = new Thread(() -> {
            Thread task = Thread.currentThread();
            DuplicateRemoval.Outcome outcome;
            try {
                outcome = Util.hasAllFiles(host) ? removal.execute(monitor(status, true))
                        : DuplicateRemoval.Outcome.DENIED;
            } catch (CancellationException cancelled) {
                return;
            } catch (RuntimeException e) {
                outcome = DuplicateRemoval.Outcome.DENIED;
            }
            DuplicateRemoval.Outcome result = outcome;
            if (result == DuplicateRemoval.Outcome.DELETED) {
                forget(Collections.singleton(removal.target));
            }
            host.runOnUiThread(() -> {
                if (task != worker || !alive()) return;
                close();
                if (result == DuplicateRemoval.Outcome.DENIED) {
                    host.toast("无法删除，请在文件管理器中处理");
                    duplicateDetails(group, removal.target);
                } else if (result == DuplicateRemoval.Outcome.CHANGED) {
                    host.toast("文件已变动或无法核对，未删除。正在重新检查");
                    scan(inspected, removal.keep);
                } else {
                    host.libraryFilesChanged(1 << removal.target.kind);
                    host.toast("已删除 " + removal.target.name);
                    returnToDuplicates(removal.keep);
                }
            });
        }, "remove-duplicate");
        worker.start();
    }

    private void forget(Set<Entry> removed) {
        inventory.forget(removed);
        checks.forget(removed);
    }

    private void startBatch() {
        DuplicateBatch batch = writable()
                ? new DuplicateBatch(checks) : null;
        if (batch == null || batch.groups.isEmpty()) {
            AppDialogs.builder(host).setTitle("没有可批量删除的组")
                    .setMessage("批量删除需要 Android 11 及以上的「所有文件访问」权限，且组内各份都需是本地文件。只读目录可点开文件，选择「文件管理器」处理。")
                    .setPositiveButton("返回", (d,w) -> groups(true))
                    .setOnCancelListener(d -> groups(true)).show();
            return;
        }
        preview(batch, 0);
    }

    private void preview(DuplicateBatch batch, int position) {
        int count = batch.groups.size();
        int selected = 0;
        for (DuplicateBatch.Group group : batch.groups) if (group.selected) selected++;
        boolean all = selected == count;
        String heading = "每组保留一份  ·  已选 " + selected + " / " + count + " 组"
                + "\n优先保留已收藏、读过或看过的文件。点组改选或跳过。"
                + (batch.skipped == 0 ? "" : "\n另有 " + batch.skipped + " 组含只读文件，已跳过。");
        BaseAdapter rows = adapter(count, i -> {
            DuplicateBatch.Group group = batch.groups.get(i);
            if (!group.selected) return "已跳过  ·  " + group.keep.name + "\n整组保留，点此重新选择";
            return "保留  ·  " + group.keep.name + "\n删除其余 " + (group.files.size() - 1)
                    + " 份  ·  可节省 " + Util.size(LibraryCheck.extra(group.files)) + "\n" + details(group.keep);
        }, true);
        AlertDialog dialog = AppDialogs.builder(host).setCustomTitle(statusView(heading))
                .setAdapter(rows, (d,i) -> chooseKeeper(batch, i))
                .setNegativeButton("返回", (d,w) -> groups(true)).setOnCancelListener(d -> groups(true))
                .setNeutralButton(all ? "全不选" : "全选", (d,w) -> {
                    for (DuplicateBatch.Group group : batch.groups) group.selected = !all;
                    preview(batch, ((AlertDialog)d).getListView().getFirstVisiblePosition());
                })
                .setPositiveButton("下一步", (d,w) ->
                        confirmBatch(batch, ((AlertDialog)d).getListView().getFirstVisiblePosition())).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(selected > 0);
        if (position > 0) dialog.getListView().setSelection(position);
    }

    private void chooseKeeper(DuplicateBatch batch, int index) {
        DuplicateBatch.Group group = batch.groups.get(index);
        Runnable back = () -> preview(batch, index);
        BaseAdapter rows = adapter(group.files.size(), i -> {
            Entry file = group.files.get(i);
            String action = !group.selected ? "已跳过" : file == group.keep ? "保留" : "待删";
            return action + "  ·  " + file.name + "\n" + details(file);
        }, true);
        AppDialogs.builder(host).setTitle("点选要保留的一份")
                .setAdapter(rows, (d,i) -> {
                    group.keep = group.files.get(i);
                    group.selected = true;
                    back.run();
                })
                .setNeutralButton(group.selected ? "跳过本组" : "恢复本组", (d,w) -> {
                    group.selected = !group.selected;
                    back.run();
                })
                .setNegativeButton("返回", (d,w) -> back.run()).setOnCancelListener(d -> back.run()).show();
    }

    private void confirmBatch(DuplicateBatch batch, int position) {
        DuplicateBatch.Job job = batch.prepare();
        if (job == null) {
            host.toast("重复组已变化，未删除。正在重新检查");
            scan(inspected);
            return;
        }
        if (job.count() == 0) { preview(batch, position); return; }
        int skipped = checks.duplicates.size() - job.groupCount;
        AppDialogs.builder(host).setTitle("永久删除 " + job.count() + " 份副本？")
                .setMessage("已选 " + job.groupCount + " 组，每组保留一份。预计节省 " + Util.size(job.bytes) + "。"
                        + (skipped == 0 ? "" : "\n另有 " + skipped + " 组不处理。")
                        + (job.withRecords == 0 ? "" : "\n\n待删文件中有 " + job.withRecords
                                + " 份已收藏、读过或看过，相关记录不会自动转移。")
                        + "\n\n删除前会逐份核对内容，无法确认时跳过。删除不进回收站，中途停止也无法撤销已完成的删除。")
                .setNegativeButton("返回核对", (d,w) -> preview(batch, position))
                .setOnCancelListener(d -> preview(batch, position))
                .setPositiveButton("删除 " + job.count() + " 份", (d,w) -> runBatch(job)).show();
    }

    private void runBatch(DuplicateBatch.Job job) {
        if (worker != null || !alive()) return;
        host.checkingLibrary(this);
        batchJob = job;
        TextView status = statusView("正在逐份核对…");
        busy = AppDialogs.builder(host).setTitle("批量删除").setView(status).setCancelable(false)
                .setNegativeButton("停止删除", null).show();
        Button stop = busy.getButton(AlertDialog.BUTTON_NEGATIVE);
        stop.setOnClickListener(v -> {
            job.cancel();
            stop.setEnabled(false);
            stop.setText("正在停止…");
        });
        worker = new Thread(() -> {
            Thread task = Thread.currentThread();
            try {
                job.execute(monitor(status, true), () -> Util.hasAllFiles(host));
                forget(job.removed);
            } catch (RuntimeException error) {
                host.runOnUiThread(() -> {
                    if (task != worker || !alive()) return;
                    close();
                    host.toast("已删除 " + job.removed.size() + " 份，操作中断，正在重新检查");
                    scan(inspected);
                });
                return;
            }
            host.runOnUiThread(() -> {
                if (task != worker || !alive()) return;
                close();
                showBatchResult(job);
            });
        }, "remove-duplicates");
        worker.start();
    }

    private void showBatchResult(DuplicateBatch.Job job) {
        int kinds = 0;
        for (Entry file : job.removed) kinds |= 1 << file.kind;
        if (kinds != 0) host.libraryFilesChanged(kinds);
        int pending = job.count() - job.done();
        Runnable back = () -> {
            if (job.changed > 0) scan(inspected);
            else if (checks.duplicates.isEmpty()) dashboard();
            else groups(true);
        };
        AppDialogs.builder(host).setTitle(pending > 0 ? "已停止批量删除" : "批量处理完成")
                .setMessage("已删除 " + job.removed.size() + " 份，合计 " + Util.size(job.deletedBytes)
                        + (pending == 0 ? "" : "\n未处理 " + pending + " 份")
                        + (job.changed == 0 ? "" : "\n文件变动或无法校验，跳过 " + job.changed + " 份")
                        + (job.denied == 0 ? "" : "\n无法删除 " + job.denied + " 份，可用文件管理器处理"))
                .setPositiveButton(job.changed > 0 ? "重新检查" : "完成", (d,w) -> back.run())
                .setOnCancelListener(d -> back.run()).show();
    }

    private void returnToDuplicates(Entry focus) {
        for (List<Entry> group : checks.duplicates) {
            for (Entry entry : group) {
                if (entry.identity.equals(focus.identity)) {
                    duplicateGroup(group);
                    return;
                }
            }
        }
        if (checks.duplicates.isEmpty()) dashboard();
        else groups(true);
    }

    private void empty(Runnable back) {
        host.toast("当前扫描范围内没有匹配项");
        back.run();
    }

    private void showList(String title, int count, java.util.function.IntFunction<String> label,
                          IntConsumer select, Runnable back) {
        if (!alive()) return;
        if (count == 0) { empty(back); return; }
        AppDialogs.builder(host).setTitle(title + "  ·  " + count)
                .setAdapter(adapter(count, label), (d,i) -> select.accept(i))
                .setNegativeButton("返回", (d,w) -> back.run()).setOnCancelListener(d -> back.run()).show();
    }

    private BaseAdapter adapter(int count, java.util.function.IntFunction<String> label) {
        return adapter(count, label, false);
    }

    private BaseAdapter adapter(int count, java.util.function.IntFunction<String> label, boolean fullPaths) {
        return adapter(count, label, fullPaths, null, null);
    }

    private BaseAdapter adapter(int count, java.util.function.IntFunction<String> label, boolean fullPaths,
                                java.util.function.IntFunction<String> action, IntConsumer click) {
        return new BaseAdapter() {
            public int getCount() { return count; }
            public Object getItem(int i) { return label.apply(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View recycled, ViewGroup parent) {
                LinearLayout row = (LinearLayout) recycled;
                if (row == null) {
                    row = new LinearLayout(host);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    int x = Ui.dp(host, 22), y = Ui.dp(host, 11);
                    row.setPadding(x,y,action == null ? x : Ui.dp(host,14),y);
                    row.setMinimumHeight(Ui.dp(host, 52));
                    LinearLayout copy = new LinearLayout(host);
                    copy.setOrientation(LinearLayout.VERTICAL);
                    row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
                    TextView name = Ui.text(host, "", 15, Palette.textMain(host));
                    name.setTypeface(Typeface.DEFAULT_BOLD);
                    name.setMaxLines(2);
                    name.setEllipsize(TextUtils.TruncateAt.END);
                    copy.addView(name);
                    TextView sub = Ui.text(host, "", 12.5f, Palette.textSub(host));
                    sub.setPadding(0,Ui.dp(host,5),0,0);
                    if (!fullPaths) sub.setMaxLines(4);
                    sub.setEllipsize(TextUtils.TruncateAt.END);
                    copy.addView(sub);
                    if (action != null) {
                        TextView button = Ui.text(host, "", 13, Palette.textMain(host));
                        button.setGravity(Gravity.CENTER);
                        button.setTypeface(Typeface.DEFAULT_BOLD);
                        button.setBackground(Ui.touch(host, Palette.tint(host), Palette.press(host), 12));
                        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Ui.dp(host,56), Ui.dp(host,48));
                        params.setMarginStart(Ui.dp(host,10));
                        row.addView(button, params);
                    }
                }
                String text = label.apply(i);
                int end = text.indexOf('\n');
                LinearLayout copy = (LinearLayout)row.getChildAt(0);
                TextView name = (TextView)copy.getChildAt(0);
                name.setText(end < 0 ? text : text.substring(0,end));
                TextView sub = (TextView)copy.getChildAt(1);
                sub.setVisibility(end < 0 ? View.GONE : View.VISIBLE);
                sub.setText(end < 0 ? "" : text.substring(end+1));
                if (action != null) {
                    TextView button = (TextView)row.getChildAt(1);
                    button.setText(action.apply(i));
                    button.setContentDescription(button.getText() + " " + name.getText());
                    button.setOnClickListener(v -> click.accept(i));
                    button.setFocusable(false);
                }
                return row;
            }
        };
    }
}
