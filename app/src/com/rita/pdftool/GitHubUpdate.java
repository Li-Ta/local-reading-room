package com.rita.pdftool;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the public release and stages only a verified upgrade for the installed app. */
final class GitHubUpdate {
    private static final String REPO = "RitaLosveth/local-reading-room";
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String RELEASES = "https://github.com/" + REPO + "/releases/download/";
    private static final String VERSION_PART = "(0|[1-9][0-9]{0,8})";
    private static final Pattern VERSION = Pattern.compile(VERSION_PART + "\\." + VERSION_PART + "\\." + VERSION_PART);
    private static final long MAX_APK_BYTES = 256L * 1024 * 1024;

    final String version;
    final long size;
    private final URL downloadUrl;
    private final String digest;

    private GitHubUpdate(String version, long size, URL downloadUrl, String digest) {
        this.version = version;
        this.size = size;
        this.downloadUrl = downloadUrl;
        this.digest = digest;
    }

    static GitHubUpdate check(Context context) throws Exception {
        String installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        HttpURLConnection connection = connect(new URL(LATEST));
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("GitHub release request failed");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] bytes = new byte[8192];
                int count;
                while ((count = input.read(bytes)) != -1) {
                    if (buffer.size() + count > 1024 * 1024) throw new IOException("GitHub release is too large");
                    buffer.write(bytes, 0, count);
                }
                return parse(new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8)), installed);
            }
        } finally {
            connection.disconnect();
        }
    }

    static GitHubUpdate parse(JSONObject release, String installed) throws IOException {
        String tag = release.optString("tag_name");
        if (release.optBoolean("draft") || release.optBoolean("prerelease") || !tag.startsWith("v")) {
            throw new IOException("Unexpected GitHub release");
        }
        String version = tag.substring(1);
        if (compareVersions(version, installed) <= 0) return null;
        String fileName = "local-reading-room-" + tag + ".apk";
        String expectedUrl = RELEASES + tag + "/" + fileName;
        JSONArray assets = release.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null || !fileName.equals(asset.optString("name"))
                    || !"uploaded".equals(asset.optString("state"))
                    || !expectedUrl.equals(asset.optString("browser_download_url"))) continue;
            long size = asset.optLong("size", -1);
            String digest = asset.isNull("digest") ? "" : asset.optString("digest");
            if (size > 0 && size <= MAX_APK_BYTES && (digest.isEmpty() || digest.matches("sha256:[a-fA-F0-9]{64}"))) {
                return new GitHubUpdate(version, size, new URL(expectedUrl), digest);
            }
        }
        throw new IOException("GitHub has no usable APK asset for " + tag);
    }

    static int compareVersions(String left, String right) throws IOException {
        Matcher a = VERSION.matcher(left == null ? "" : left);
        Matcher b = VERSION.matcher(right == null ? "" : right);
        if (!a.matches() || !b.matches()) throw new IOException("Invalid app version");
        for (int part = 1; part <= 3; part++) {
            int result = Integer.compare(Integer.parseInt(a.group(part)), Integer.parseInt(b.group(part)));
            if (result != 0) return result;
        }
        return 0;
    }

    void download(Context context, AtomicBoolean cancelled, IntConsumer progress) throws Exception {
        File target = apk(context);
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create update directory");
        File temp = new File(dir, "pending.apk");
        try {
            downloadTo(temp, cancelled, progress);
            if (!version.equals(verifyApk(context, temp))) throw new IOException("APK version does not match release");
            checkCancelled(cancelled);
            if (!Util.moveAtomically(temp, target)) throw new IOException("Cannot save update APK");
        } finally {
            temp.delete();
        }
    }

    private void downloadTo(File temp, AtomicBoolean cancelled, IntConsumer progress) throws Exception {
        HttpURLConnection connection = openAsset(cancelled);
        try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(temp)) {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long total = 0;
            int shown = 0;
            byte[] bytes = new byte[64 * 1024];
            int count;
            while ((count = input.read(bytes)) != -1) {
                checkCancelled(cancelled);
                total += count;
                if (total > size) throw new IOException("APK is larger than the release asset");
                sha256.update(bytes, 0, count);
                output.write(bytes, 0, count);
                int percent = (int) (total * 100 / size);
                if (percent != shown) {
                    shown = percent;
                    progress.accept(percent);
                }
            }
            if (total != size) throw new IOException("Incomplete APK");
            if (!digest.isEmpty()) {
                StringBuilder actual = new StringBuilder("sha256:");
                for (byte b : sha256.digest()) {
                    actual.append(Character.forDigit((b & 0xff) >>> 4, 16));
                    actual.append(Character.forDigit(b & 0xf, 16));
                }
                if (!digest.equalsIgnoreCase(actual.toString())) throw new IOException("APK checksum mismatch");
            }
            output.getFD().sync();
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection openAsset(AtomicBoolean cancelled) throws IOException {
        URL url = downloadUrl;
        for (int redirects = 0; redirects <= 5; redirects++) {
            checkCancelled(cancelled);
            String host = url.getHost();
            if (!"https".equals(url.getProtocol()) || url.getPort() != -1 || url.getUserInfo() != null
                    || !("github.com".equals(host) || "release-assets.githubusercontent.com".equals(host)
                    || "objects.githubusercontent.com".equals(host))) throw new IOException("Invalid release download URL");
            HttpURLConnection connection = connect(url);
            boolean open = false;
            try {
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_OK) {
                    open = true;
                    return connection;
                }
                String next = connection.getHeaderField("Location");
                if (status < 300 || status >= 400 || next == null) throw new IOException("GitHub APK download failed");
                url = new URL(url, next);
            } finally {
                if (!open) connection.disconnect();
            }
        }
        throw new IOException("Too many download redirects");
    }

    private static HttpURLConnection connect(URL url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("User-Agent", "LocalReadingRoom/" + BuildConfig.VERSION_NAME);
        return connection;
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws InterruptedIOException {
        if (cancelled.get()) throw new InterruptedIOException("Update download cancelled");
    }

    static File apk(Context context) {
        return new File(context.getFilesDir(), "updates/update.apk");
    }

    static String savedVersion(Context context) {
        File target = apk(context);
        new File(target.getParentFile(), "pending.apk").delete();
        if (!target.isFile()) return null;
        try {
            return verifyApk(context, target);
        } catch (Exception invalid) {
            target.delete();
            return null;
        }
    }

    static String verifyApk(Context context, File file) throws Exception {
        PackageManager pm = context.getPackageManager();
        int flags = PackageManager.GET_SIGNATURES;
        if (Build.VERSION.SDK_INT >= 28) { // api-guard: 28
            flags = PackageManager.GET_SIGNING_CERTIFICATES;
        }
        PackageInfo installed = pm.getPackageInfo(context.getPackageName(), flags);
        PackageInfo update = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (update == null || !installed.packageName.equals(update.packageName)
                || versionCode(update) <= versionCode(installed) || compareVersions(update.versionName, installed.versionName) <= 0) {
            throw new IOException("APK is not a newer build of the installed app");
        }
        Signature[] current = signers(installed);
        Signature[] candidate = signers(update);
        if (current == null || current.length == 0 || candidate == null
                || !new HashSet<>(Arrays.asList(current)).equals(new HashSet<>(Arrays.asList(candidate)))) {
            throw new IOException("APK signer does not match installed app");
        }
        return update.versionName;
    }

    private static Signature[] signers(PackageInfo pkg) {
        if (Build.VERSION.SDK_INT >= 28) { // api-guard: 28
            return pkg.signingInfo == null ? null : pkg.signingInfo.getApkContentsSigners();
        }
        return pkg.signatures;
    }

    private static long versionCode(PackageInfo pkg) {
        if (Build.VERSION.SDK_INT >= 28) { // api-guard: 28
            return pkg.getLongVersionCode();
        }
        return pkg.versionCode;
    }
}
