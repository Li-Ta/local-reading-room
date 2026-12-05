package com.rita.pdftool;

import android.content.Context;
import java.io.File;

/** Shared bookshelf copy and metadata; a missing file has no usable size or timestamp. */
final class ShelfText {
    static final String MISSING = "待定位 · 点按重新定位";

    private ShelfText() { }

    static String withSize(File file, String detail) {
        FileStatCache.Stat s = FileStatCache.of(file);
        if (!s.isFile) return detail;
        return Util.size(s.length) + (detail == null || detail.isEmpty() ? "" : " · " + detail);
    }

    static void bindGridSize(android.widget.TextView label, File file) {
        if (!FileStatCache.of(file).isFile) return;
        boolean hasDetail = label.getVisibility() == android.view.View.VISIBLE;
        label.setText(withSize(file, hasDetail ? label.getText().toString() : ""));
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (!hasDetail) label.setTextColor(Palette.textSub(label.getContext()));
        label.setVisibility(android.view.View.VISIBLE);
    }

    static String location(File file, String format) {
        File parent = file.getParentFile();
        return parent == null || parent.getName().isEmpty() ? format : format + " · " + parent.getName();
    }

    static String recent(File file, String format, String progress) {
        if (!FileStatCache.of(file).exists) return MISSING;
        return withSize(file, progress != null && !progress.isEmpty() ? progress : location(file, format));
    }

    static String pageProgress(String path) {
        if (!Prefs.isShowProgress()) return null;
        Prefs.Progress progress = Prefs.getProgress(path);
        return progress == null ? null : progress.label();
    }

    static String novelProgress(String path) {
        if (!Prefs.isShowProgress()) return null;
        Prefs.NovelPosition progress = Prefs.getNovelPosition(path);
        return progress == null ? null : progress.label();
    }

    static void fileDetails(Context context, File file) {
        if (file.isDirectory()) {
            android.app.AlertDialog dialog = AppDialogs.builder(context).setTitle("文件信息")
                    .setMessage("正在读取图片大小…").setPositiveButton("知道了", null).show();
            FileMetadata.loadSize(() -> ImageFolder.totalBytes(file), bytes -> {
                String detail = "名称：" + file.getName() + "\n类型：图片漫画目录\n大小："
                        + (bytes < 0 ? "未知" : Util.size(bytes) + "（本卷图片合计）")
                        + "\n\n路径：\n" + file.getAbsolutePath();
                if (dialog.isShowing()) dialog.setMessage(detail);
            });
            return;
        }

        String info = "名称：" + file.getName();
        if (!file.exists()) info += "\n状态：待定位";
        else {
            if (file.isFile()) info += "\n大小：" + Util.size(file.length());

            if (file.lastModified() > 0) info += "\n修改：" + Util.time(file.lastModified());
        }
        AppDialogs.builder(context).setTitle("文件信息")
                .setMessage(info + "\n\n路径：\n" + file.getAbsolutePath())
                .setPositiveButton("知道了", null).show();
    }
}
