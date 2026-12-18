package com.rita.pdftool;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.SystemClock;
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
    private boolean inspected;
    private static final long MB = 1024L * 1024;

    SmartLibrary(MainActivity host) { this.host = host; }

    void start() { scan(false); }

    void close() {
        host.checkingLibrary(null);
        Thread task = worker;
        worker = null;
        if (task != null) task.interrupt();
        if (busy != null) { busy.dismiss(); busy = null; }
    }

    private boolean alive() { return !host.isDestroyed() && !host.isFinishing(); }

    private void scan(boolean inspect) {
        if (worker != null || !alive()) return;
        host.checkingLibrary(this);
        TextView status = Ui.text(host, "正在统计已授权的目录…", 14, Palette.textMain(host));
        int margin = Ui.dp(host, 22);
        status.setPadding(margin, margin, margin, margin);
        busy = AppDialogs.builder(host).setTitle(inspect ? "检查文件与重复内容" : "智能书库")
                .setView(status).setNegativeButton("取消", (d,w) -> close())
                .setOnCancelListener(d -> close()).show();
        busy.setCanceledOnTouchOutside(false);
        worker = new Thread(() -> {
            Thread task = Thread.currentThread();
            LibraryCheck.Monitor monitor = new LibraryCheck.Monitor() {
                long last;
                public boolean cancelled() { return task != worker || task.isInterrupted(); }
                public void progress(String label, int done, int total) {
                    long now = SystemClock.uptimeMillis();
                    if (now - last < 150) return;
                    last = now;
                    host.runOnUiThread(() -> {
                        if (task == worker && alive())
                            status.setText(label + "  " + done + (total > 0 ? " / " + total : " 个")
                                    + "\n\n仅在本机检查，不会删除或移动原文件");
                    });
                }
            };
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
                    dashboard();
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
        rows.add("重复文件  ·  " + checks.duplicates.size() + " 组\n每组保留一份，预计可节省 " + Util.size(checks.redundant));
        actions.add(() -> groups(true));
        rows.add("名称相似  ·  " + checks.similar.size() + " 组\n仅供核对，不计入可节省空间");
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
        actions.add(() -> showFiles("待核对文件", new ArrayList<>(checks.issues.keySet()), this::dashboard));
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
                .setMessage("沿用四个书库的目录和屏蔽设置。每类最多 2 万项，不删除或移动原文件。"
                        + "\n\n图片目录漫画 " + checks.skippedFolders + " 卷计入容量，整卷不参与文件查重。"
                        + "大小未知 " + inv.unknown + " 项不计入已知容量或重复组。"
                        + "\n\n同大小文件经完整 SHA-256 校验后分组。名称相似只作为线索。空文件、异常文件头不能直接证明损坏。"
                        + "\n\n如有目录未授权，可先在各分类书库设置权限，然后重新检查。")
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
        showList(title, groups.size(), i -> {
            List<Entry> group = groups.get(i);
            return group.get(0).name + "\n" + group.size() + " 项  ·  "
                    + (same ? "预计可节省 " + Util.size(LibraryCheck.extra(group)) : "请逐项核对内容");
        }, i -> showFiles(title + "  ·  " + (i + 1), groups.get(i), () -> groups(same)), this::dashboard);
    }

    private void filter(String title, java.util.function.Predicate<Entry> match) {
        List<Entry> entries = new ArrayList<>();
        for (Entry file : inventory.files) if (match.test(file)) entries.add(file);
        showFiles(title, entries, this::dashboard);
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

    private void showFiles(String title, List<Entry> files, Runnable back) {
        showList(title, files.size(), i -> files.get(i).name + "\n" + details(files.get(i)), i -> {
            Entry file = files.get(i);
            Runnable again = () -> showFiles(title, files, back);
            AppDialogs.builder(host).setTitle(file.name).setMessage(details(file))
                    .setNegativeButton("返回", (d,w) -> again.run()).setOnCancelListener(d -> again.run())
                    .setPositiveButton("打开", (d,w) -> {
                        again.run();
                        if (file.kind == LibraryInventory.VIDEO)
                            VideoActivity.open(host, LibraryInventory.videoUri(file), inventory.parents.get(file.identity));
                        else if (file.kind == Prefs.SCOPE_NOVEL) host.openNovel(file.path);
                        else host.openPdf(file.path);
                    }).show();
        }, back);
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
        return new BaseAdapter() {
            public int getCount() { return count; }
            public Object getItem(int i) { return label.apply(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View recycled, ViewGroup parent) {
                LinearLayout row = (LinearLayout) recycled;
                if (row == null) {
                    row = new LinearLayout(host);
                    row.setOrientation(LinearLayout.VERTICAL);
                    int x = Ui.dp(host, 22), y = Ui.dp(host, 11);
                    row.setPadding(x,y,x,y);
                    row.setMinimumHeight(Ui.dp(host, 52));
                    TextView name = Ui.text(host, "", 15, Palette.textMain(host));
                    name.setTypeface(Typeface.DEFAULT_BOLD);
                    name.setMaxLines(2);
                    name.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(name);
                    TextView sub = Ui.text(host, "", 12.5f, Palette.textSub(host));
                    sub.setPadding(0,Ui.dp(host,5),0,0);
                    sub.setMaxLines(4);
                    sub.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(sub);
                }
                String text = label.apply(i);
                int end = text.indexOf('\n');
                ((TextView)row.getChildAt(0)).setText(end < 0 ? text : text.substring(0,end));
                TextView sub = (TextView)row.getChildAt(1);
                sub.setVisibility(end < 0 ? View.GONE : View.VISIBLE);
                sub.setText(end < 0 ? "" : text.substring(end+1));
                return row;
            }
        };
    }
}
