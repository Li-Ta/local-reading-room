package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.format.Formatter;
import android.widget.ProgressBar;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Retains the update operation while the main screen leaves the foreground. */
final class AppUpdates {
    private static final long CHECK_INTERVAL = 6 * 60 * 60 * 1000L;
    private static final long RETRY_INTERVAL = 10 * 60 * 1000L;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private MainActivity host;
    private AlertDialog dialog;
    private ProgressBar progressBar;
    private long lastAttempt = -RETRY_INTERVAL;
    private boolean checkedDisk, checking, userRequested, verifying;
    private GitHubUpdate available;
    private String readyVersion;
    private boolean offerAvailable, offerInstall;
    private AtomicBoolean cancelDownload;
    private int progress;

    void resume(MainActivity activity) {
        host = activity;
        if (cancelDownload != null || offerInstall || offerAvailable) {
            presentPending();
            return;
        }
        if (userRequested || !checkedDisk || (readyVersion == null && automaticCheckDue(activity))) check(false);
    }

    void pause(MainActivity activity) {
        if (host != activity) return;
        closeDialog();
        host = null;
    }

    void open() {
        if (host == null) return;
        if (cancelDownload != null) {
            if (cancelDownload.get()) host.toast("正在取消下载…");
            else showProgress();
        } else if (verifying) host.toast("正在校验安装包…");
        else if (readyVersion != null) showInstall();
        else check(true);
    }

    private boolean automaticCheckDue(Context context) {
        long lastSuccess = preferences(context).getLong("last_success", 0);
        long age = System.currentTimeMillis() - lastSuccess;
        return SystemClock.elapsedRealtime() - lastAttempt >= RETRY_INTERVAL
                && (age >= CHECK_INTERVAL || age < 0);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("app_updates", Context.MODE_PRIVATE);
    }

    private void check(boolean manual) {
        if (host == null) return;
        if (manual) {
            userRequested = true;
            host.toast("正在检查更新…");
        }
        if (checking) return;
        checking = true;
        boolean network = userRequested || automaticCheckDue(host);
        if (network) lastAttempt = SystemClock.elapsedRealtime();
        Context context = host.getApplicationContext();
        boolean readSaved = !checkedDisk;
        worker.execute(() -> {
            try {
                String saved = readSaved ? GitHubUpdate.savedVersion(context) : null;
                if (saved != null) {
                    ui.post(() -> finishCheck(null, saved, false));
                    return;
                }
                if (!network) {
                    ui.post(() -> {
                        checkedDisk = true;
                        checking = false;
                        // A manual check may have arrived while we were reading the saved APK.
                        if (userRequested && host != null) check(false);
                    });
                    return;
                }
                GitHubUpdate release = GitHubUpdate.check(context);
                preferences(context).edit().putLong("last_success", System.currentTimeMillis()).apply();
                ui.post(() -> finishCheck(release, null, false));
            } catch (Exception failure) {
                ui.post(() -> finishCheck(null, null, true));
            }
        });
    }

    private void finishCheck(GitHubUpdate release, String saved, boolean failed) {
        checking = false;
        checkedDisk = true;
        boolean manual = userRequested;
        userRequested = false;
        if (saved != null) {
            readyVersion = saved;
            offerInstall = true;
        } else if (release != null && !release.version.equals(readyVersion)) {
            available = release;
            offerAvailable = true;
        } else if (manual && host != null) {
            if (failed) host.toast("检查更新失败，请检查网络或稍后重试");
            else if (readyVersion != null) offerInstall = true;
            else host.toast("当前已是最新版本");
        }
        presentPending();
    }

    private void presentPending() {
        if (host == null || host.isFinishing() || host.isDestroyed()) return;
        if (cancelDownload != null) {
            if (!cancelDownload.get()) showProgress();
        } else if (offerInstall) showInstall();
        else if (offerAvailable) showAvailable();
    }

    private void showAvailable() {
        closeDialog();
        offerAvailable = false;
        GitHubUpdate release = available;
        String size = Formatter.formatShortFileSize(host, release.size);
        dialog = AppDialogs.builder(host).setTitle("发现新版本 " + release.version)
                .setMessage("当前版本 " + BuildConfig.VERSION_NAME + "\n安装包 " + size + " · GitHub Releases")
                .setPositiveButton("下载更新", (d, w) -> download(release))
                .setNegativeButton("稍后", null).show();
    }

    private void download(GitHubUpdate release) {
        if (host == null || cancelDownload != null) return;
        Context context = host.getApplicationContext();
        AtomicBoolean cancelled = new AtomicBoolean();
        cancelDownload = cancelled;
        progress = 0;
        showProgress();
        worker.execute(() -> {
            boolean succeeded;
            try {
                release.download(context, cancelled, percent -> ui.post(() -> setProgress(percent)));
                succeeded = true;
            } catch (Exception failure) {
                succeeded = false;
            }
            boolean success = succeeded;
            ui.post(() -> finishDownload(release, success, cancelled.get()));
        });
    }

    private void showProgress() {
        if (progressBar != null && dialog != null && dialog.isShowing()) return;
        closeDialog();
        AtomicBoolean cancelled = cancelDownload;
        progressBar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        int sidePadding = Ui.dp(host, 24);
        progressBar.setPadding(sidePadding, 0, sidePadding, 0);
        dialog = AppDialogs.builder(host).setTitle("正在下载更新").setMessage(progressMessage())
                .setView(progressBar).setNegativeButton("取消下载", (d, w) -> cancelled.set(true)).show();
        dialog.setOnCancelListener(d -> cancelled.set(true));
        progressBar.setProgress(progress);
    }

    private void setProgress(int percent) {
        progress = percent;
        if (progressBar == null) return;
        progressBar.setProgress(percent);
        if (dialog != null) dialog.setMessage(progressMessage());
    }

    private String progressMessage() {
        return progress < 100 ? "已下载 " + progress + "%" : "正在校验安装包…";
    }

    private void finishDownload(GitHubUpdate release, boolean success, boolean cancelled) {
        cancelDownload = null;
        closeDialog();
        if (success) {
            readyVersion = release.version;
            offerInstall = true;
            presentPending();
        } else if (host != null && !cancelled) {
            dialog = AppDialogs.builder(host).setTitle("下载更新失败")
                    .setMessage("请检查网络和剩余空间后重试。安装包校验失败时也会停止更新。")
                    .setPositiveButton("重试", (d, w) -> download(release))
                    .setNegativeButton("关闭", null).show();
        }
    }

    private void showInstall() {
        closeDialog();
        offerInstall = false;
        dialog = AppDialogs.builder(host).setTitle("更新已下载")
                .setMessage("版本 " + readyVersion + " 已下载。请在 Android 安装界面确认更新。")
                .setPositiveButton("安装更新", (d, w) -> install())
                .setNeutralButton("检查新版", (d, w) -> check(true))
                .setNegativeButton("稍后", null).show();
    }

    private void install() {
        if (host == null || verifying) return;
        if (Build.VERSION.SDK_INT >= 26) { // api-guard: 26
            if (!host.getPackageManager().canRequestPackageInstalls()) {
                dialog = AppDialogs.builder(host).setTitle("允许安装更新")
                        .setMessage("请在 Android 设置中允许「本地阅览室」安装应用，返回后再点击「安装更新」。")
                        .setPositiveButton("前往设置", (d, w) -> openInstallSettings())
                        .setNegativeButton("稍后", null).show();
                return;
            }
        }
        verifying = true;
        Context context = host.getApplicationContext();
        worker.execute(() -> {
            String version = GitHubUpdate.savedVersion(context);
            ui.post(() -> launchInstaller(version));
        });
    }

    private void openInstallSettings() {
        try {
            host.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", host.getPackageName(), null)));
            offerInstall = true;
        } catch (RuntimeException unavailable) {
            host.toast("请在系统设置中允许本地阅览室安装应用");
        }
    }

    private void launchInstaller(String version) {
        verifying = false;
        readyVersion = version;
        if (host == null) {
            offerInstall = version != null;
            return;
        }
        if (version == null) {
            host.toast("安装包已失效，请重新检查更新");
            return;
        }
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(UpdateApkProvider.URI, UpdateApkProvider.MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException unavailable) {
            host.toast("无法打开系统安装程序");
        }
    }

    private void closeDialog() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        progressBar = null;
    }
}
