package com.rita.pdftool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.File;
import java.util.function.Consumer;

/** Documents can report an unknown size (distinct from an empty file). Never read the stream to measure it. */
final class VideoFileInfo {
    private VideoFileInfo() { }

    static long size(Context context, Uri uri) {
        if (VideoHistory.isLocalFile(uri)) {
            File file = new File(uri.getPath());
            return file.isFile() ? file.length() : -1;
        }
        // https://developer.android.com/reference/android/provider/OpenableColumns#SIZE
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0);
        } catch (RuntimeException ignored) { }
        return -1;
    }

    static void show(Activity host, Uri uri, String title, String detail, Consumer<AlertDialog> onShown) {
        String ext = VideoFormats.extension(title).toUpperCase(java.util.Locale.ROOT);
        String summary = "名称：" + title + "\n格式：" + (ext.isEmpty() ? "视频" : ext)
                + (detail.isEmpty() ? "" : "\n" + detail);
        AlertDialog dialog = AppDialogs.builder(host).setTitle("文件信息")
                .setMessage(summary + "\n大小：正在读取…").setPositiveButton("知道了", null).show();
        onShown.accept(dialog);
        Context app = host.getApplicationContext();
        FileMetadata.loadSize(() -> size(app, uri), bytes -> {
            if (dialog.isShowing() && !host.isDestroyed())
                dialog.setMessage(summary + "\n大小：" + (bytes < 0 ? "未知" : Util.size(bytes)));
        });
    }
}
