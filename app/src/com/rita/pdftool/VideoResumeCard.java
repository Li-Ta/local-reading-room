package com.rita.pdftool;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Same compact Recent header slot as ResumeCard, using a video URI and timestamp. */
final class VideoResumeCard extends LinearLayout {
    private final VideoPrefs settings;
    private final ImageView cover;
    private final TextView name, subtitle;
    private VideoHistory.Entry entry;

    VideoResumeCard(Activity context, VideoPrefs settings) {
        super(context);
        this.settings = settings;
        setGravity(Gravity.CENTER_VERTICAL);
        setPaddingRelative(dp(7), 0, dp(8), 0);
        setBackground(Ui.touch(context, Palette.cardBg(context), Palette.press(context), 10));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setOnClickListener(v -> { if (entry != null) VideoActivity.open(context, entry.uri, entry.parent); });
        setFocusable(true);

        FrameLayout artwork = new FrameLayout(context);
        artwork.setBackground(Ui.rect(Palette.tint(context), dp(4)));
        artwork.setClipToOutline(true);
        artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LayoutParams thumb = new LayoutParams(dp(48), dp(32));
        thumb.setMarginEnd(dp(7));
        addView(artwork, thumb);
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ic_video);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setColorFilter(Palette.accent(context));
        artwork.addView(icon, new FrameLayout.LayoutParams(-1, -1));
        cover = new ImageView(context);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artwork.addView(cover, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout text = new LinearLayout(context);
        text.setOrientation(VERTICAL);
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(text, new LayoutParams(0, -2, 1f));
        name = Ui.title(context, "", 13);
        subtitle = Ui.text(context, "", 10.5f, Palette.accent(context));
        for (TextView line : new TextView[]{name, subtitle}) {
            line.setSingleLine(true);
            line.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(line, new LayoutParams(-1, -2));
        }
    }

    boolean bind(VideoHistory.Entry next) {
        entry = settings.resume() ? next : null;
        setVisibility(entry == null ? GONE : VISIBLE);
        VideoThumbnails.bind(cover, entry == null ? null : entry.uri, 0, settings.thumbnails());
        if (entry == null) return false;
        String progress = VideoHistory.time(entry.position);
        name.setText(entry.title);
        subtitle.setText("继续观看 · " + progress);
        setContentDescription("继续观看，" + entry.title + "，" + progress);
        return true;
    }

    private int dp(float value) { return Ui.dp(getContext(), value); }
}
