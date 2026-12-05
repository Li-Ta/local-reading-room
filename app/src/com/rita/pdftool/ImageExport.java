package com.rita.pdftool;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 将 EPUB 插图、漫画原页或 GIF 保存到手机相册（Pictures/本地阅览室）。
 *
 * <p>Android 10+ 走 MediaStore 无需额外存储权限；Android 7~9 优先写公共相册并触发媒体扫描，
 * 无权限时自动回退应用外部图片目录。
 */
final class ImageExport {

    private static final String ALBUM_DIR = "本地阅览室";

    static final class Format {
        final String ext;
        final String mime;
        Format(String ext, String mime) { this.ext = ext; this.mime = mime; }
    }

    static final class Result {
        final boolean ok;
        final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    private ImageExport() { }

    static Format detectFormat(byte[] data) {
        if (data != null && data.length >= 12) {
            if (data[0] == (byte) 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
                return new Format(".png", "image/png");
            }
            if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8') {
                return new Format(".gif", "image/gif");
            }
            if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
                return new Format(".webp", "image/webp");
            }
            if (data[0] == 'B' && data[1] == 'M') {
                return new Format(".bmp", "image/bmp");
            }
        }
        return new Format(".jpg", "image/jpeg");
    }

    static String buildFileName(String hint, byte[] data) {
        Format fmt = detectFormat(data);
        String base = sanitizeBase(hint);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        return base + "_" + stamp + fmt.ext;
    }

    private static String sanitizeBase(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "image";
        String name = raw.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 40; i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|' || c < 32) {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "image" : out;
    }

    static Result saveToGallery(Context context, String nameHint, byte[] data) {
        if (context == null || data == null || data.length == 0) {
            return new Result(false, "图片数据为空，无法保存");
        }
        Format fmt = detectFormat(data);
        String fileName = buildFileName(nameHint, data);
        if (Build.VERSION.SDK_INT >= 29) {
            return saveApi29(context.getApplicationContext(), fileName, fmt.mime, data);
        }
        return saveLegacy(context.getApplicationContext(), fileName, fmt.mime, data);
    }

    private static Result saveApi29(Context app, String fileName, String mime, byte[] data) {
        ContentResolver resolver = app.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, mime);
        // api-guard: 29
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM_DIR);
        // api-guard: 29
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = null;
        try {
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return new Result(false, "创建相册条目失败");
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("无法打开相册输出流");
                out.write(data);
                out.flush();
            }
            ContentValues done = new ContentValues();
            // api-guard: 29
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return new Result(true, "已保存到相册（Pictures/" + ALBUM_DIR + "）");
        } catch (Throwable t) {
            if (uri != null) {
                try { resolver.delete(uri, null, null); } catch (Throwable ignored) { }
            }
            return new Result(false, "保存失败：" + t.getMessage());
        }
    }

    private static Result saveLegacy(Context app, String fileName, String mime, byte[] data) {
        File publicPictures = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM_DIR);
        if (writeFile(publicPictures, fileName, data)) {
            File target = new File(publicPictures, fileName);
            try {
                MediaScannerConnection.scanFile(app, new String[]{target.getAbsolutePath()}, new String[]{mime}, null);
            } catch (Throwable ignored) { }
            return new Result(true, "已保存到相册（Pictures/" + ALBUM_DIR + "）");
        }
        File fallbackBase = app.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (fallbackBase != null) {
            File dir = new File(fallbackBase, ALBUM_DIR);
            if (writeFile(dir, fileName, data)) {
                return new Result(true, "已保存到：" + new File(dir, fileName).getAbsolutePath());
            }
        }
        return new Result(false, "保存失败，请检查存储权限或剩余空间");
    }

    private static boolean writeFile(File dir, String fileName, byte[] data) {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            File dst = new File(dir, fileName);
            try (FileOutputStream out = new FileOutputStream(dst)) {
                out.write(data);
                out.flush();
            }
            return dst.isFile() && dst.length() == data.length;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
