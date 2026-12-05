package com.rita.pdftool;

import android.app.Activity;
import android.widget.ImageView;
import android.widget.Toast;

/** The reader and bookshelf share the same per-shelf favorite record. */
final class ReaderFavorite {
    private final Activity host;
    private final ImageView star;
    private final PageMotion.Favorite pulse;
    private String path;
    private int scope;

    ReaderFavorite(Activity host) {
        this.host = host;
        star = host.findViewById(R.id.btn_favorite);
        pulse = new PageMotion.Favorite(star, Palette.preset(host).primary(true), true);
        star.setOnClickListener(v -> {
            if (path == null) return;
            if (Prefs.isTransientPath(path)) {
                Toast.makeText(host, "临时副本不能收藏，请从书架打开本地原文件。", Toast.LENGTH_SHORT).show();
                return;
            }
            boolean added = Prefs.toggleFav(scope, path);
            refresh();
            if (added) pulse.play(); else pulse.stop();
            Toast.makeText(host, added ? "已加入收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
        });
        refresh();
    }

    void bind(String path, int scope) {
        pulse.stop();
        this.path = path;
        this.scope = scope;
        refresh();
    }

    void refresh() {
        boolean selected = path != null && Prefs.isFav(scope, path);
        star.setEnabled(path != null);
        star.setFocusable(path != null);
        star.setAlpha(path == null ? .35f : 1f);
        star.setSelected(selected);
        star.setImageResource(selected ? R.drawable.reader_star_filled : R.drawable.reader_star);
        star.setContentDescription(selected ? "取消收藏" : "加入收藏");
    }
}
