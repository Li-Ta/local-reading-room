package com.rita.pdftool;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.function.Consumer;

/** A compact, whole-row shortcut in the existing Recent header. */
final class ResumeCard extends LinearLayout {
    private final int scope;
    private final Consumer<File> open;
    private final ImageView cover;
    private final TextView mark, name, subtitle;
    private File book;
    private long coverSize, coverModified;
    private int coverRequest;
    private TextView fallback;
    private String recent;

    static ResumeCard addTo(LinearLayout header, int scope, Consumer<File> open) {
        Context c = header.getContext();
        ResumeCard card = new ResumeCard(c, scope, open);
        // Share the weighted slot with the normal title; exactly one is visible.
        LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        lp.setMarginEnd(Ui.dp(c, 4));
        header.addView(card, lp);
        return card;
    }

    private ResumeCard(Context c, int scope, Consumer<File> open) {
        super(c);
        this.scope = scope;
        this.open = open;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPaddingRelative(Ui.dp(c, 7), 0, Ui.dp(c, 8), 0);
        if (Palette.isLiquid(c)) {
            setBackground(LiquidGlass.interactiveSurface(c, LiquidGlass.Material.FROSTED, 14, Palette.dark(c), 0));
            setElevation(Ui.dp(c, 2));
            LiquidGlass.bindSpringPress(this);
        } else {
            setBackground(Ui.touch(c, Palette.cardBg(c), Palette.press(c), 10));
        }
        setVisibility(GONE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setOnClickListener(v -> { if (book != null) this.open.accept(book); });
        setFocusable(true);
        // https://developer.android.com/reference/android/view/View#setOnLongClickListener(android.view.View.OnLongClickListener)
        setOnLongClickListener(v -> showPinMenu());

        FrameLayout artwork = new FrameLayout(c);
        artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        artwork.setBackground(Ui.rect(Palette.tint(c), Ui.dp(c, 4)));
        artwork.setClipToOutline(true);
        LayoutParams thumb = new LayoutParams(Ui.dp(c, 26), Ui.dp(c, 34));
        thumb.setMarginEnd(Ui.dp(c, 7));
        addView(artwork, thumb);
        cover = new ImageView(c);
        artwork.addView(cover, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        mark = Ui.text(c, "", 8, Palette.accent(c));
        mark.setGravity(Gravity.CENTER);
        mark.setTypeface(Typeface.DEFAULT_BOLD);
        artwork.addView(mark, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout text = new LinearLayout(c);
        text.setOrientation(VERTICAL);
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(text, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        name = Ui.text(c, "", 13, Palette.textMain(c));
        name.setTypeface(Typeface.DEFAULT_BOLD);
        subtitle = Ui.text(c, "", 10.5f, Palette.accent(c));
        for (TextView line : new TextView[]{name, subtitle}) {
            line.setSingleLine(true);
            line.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(line, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
    }

    void bind(TextView fallback, String recent) { bind(fallback, recent, false, false); }

    void bind(TextView fallback, String recent, boolean selecting) { bind(fallback, recent, selecting, false); }

    void bind(TextView fallback, String recent, boolean selecting, boolean suppress) {
        this.fallback = fallback;
        this.recent = recent;
        String pin = Prefs.resumePin(scope);
        java.util.Set<String> paths = new java.util.LinkedHashSet<>();
        if (!selecting && !suppress) {
            if (!pin.isEmpty()) paths.add(pin);
            paths.addAll(Prefs.splitPathList(recent));
        }
        String kind = scope == Prefs.SCOPE_COMIC ? "comic" : scope == Prefs.SCOPE_NOVEL ? "novel" : null;
        for (String path : paths) {
            if (Prefs.isTransientPath(path) || Prefs.isExcluded(path, scope)) continue;
            String progress = progress(path);
            if (progress == null) continue;
            File file = new File(path);
            if (!file.canRead() || !ScanCache.matchesKind(file, kind)
                    || (file.isDirectory() && !ImageFolder.isComicFolder(file))) continue;
            String title = Util.displayName(path).replace('\n', ' ').replace('\r', ' ');
            boolean pinned = pin.equals(path);
            String detail = (pinned ? "已固定 · " : "继续阅读 · ") + progress;
            name.setText(title);
            subtitle.setText(detail);
            setContentDescription("继续阅读，" + title + "，" + progress + (pinned ? "，已固定" : ""));
            bindCover(file);
            fallback.setVisibility(GONE);
            setVisibility(VISIBLE);
            return;
        }
        if (book != null) {
            book = null;
            coverRequest++;
            cover.setImageDrawable(null);
        }
        setVisibility(GONE);
        fallback.setVisibility(VISIBLE);
    }

    private boolean showPinMenu() {
        if (book == null) return false;
        String path = book.getAbsolutePath();
        String pin = Prefs.resumePin(scope);
        boolean pinned = path.equals(pin);
        String[] actions = pinned ? new String[]{"取消固定"} : pin.isEmpty()
                ? new String[]{"固定这本书"} : new String[]{"改为固定这本书", "取消原来的固定"};
        AppDialogs.builder(getContext()).setTitle(Util.displayName(path)).setItems(actions, (d, which) -> {
            Prefs.setResumePin(scope, pinned || which == 1 ? null : path);
            bind(fallback, recent);
        }).setNegativeButton("取消", null).show();
        return true;
    }

    private String progress(String path) {
        if (scope == Prefs.SCOPE_NOVEL) {
            Prefs.NovelPosition p = Prefs.getNovelPosition(path);
            if (p == null || p.finished) return null;
            return p.percent() >= 0 ? p.percent() + "%" : "第 " + (p.chapter + 1) + " 章";
        }
        Prefs.Progress p = Prefs.getProgress(path);
        if (p == null || !p.started() || p.finished()) return null;
        return p.total > 0 ? p.percent() + "%" : "第 " + (p.page + 1) + " 页";
    }

    private void bindCover(File file) {
        long size = file.length(), modified = file.lastModified();
        if (file.equals(book) && size == coverSize && modified == coverModified) return;
        book = file;
        coverSize = size;
        coverModified = modified;
        int request = ++coverRequest;
        Context c = getContext();
        cover.setImageDrawable(null);
        cover.setVisibility(View.GONE);
        mark.setVisibility(View.GONE);
        if (scope == Prefs.SCOPE_NOVEL) {
            boolean epub = !NovelSource.isTxt(file.getName());
            mark.setText(epub ? "EPUB" : "TXT");
            mark.setVisibility(VISIBLE);
            if (!epub) return; // TXT has no embedded cover; use the same fallback as the list.
        } else {
            cover.setImageResource(scope == Prefs.SCOPE_PDF ? R.drawable.ic_doc : R.drawable.ic_comic);
            cover.setColorFilter(Palette.accent(c));
            cover.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            cover.setVisibility(VISIBLE);
        }
        // Use the same size bucket as list rows to share their warm and on-disk thumbnails.
        ThumbLoader.loadVisible(file.getAbsolutePath(), Ui.dp(c, 120), (path, bitmap) -> {
            if (request != coverRequest || bitmap == null) return;
            cover.clearColorFilter();
            cover.setScaleType(scope == Prefs.SCOPE_PDF ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            cover.setImageBitmap(bitmap);
            cover.setVisibility(VISIBLE);
            mark.setVisibility(View.GONE);
        });
    }
}
