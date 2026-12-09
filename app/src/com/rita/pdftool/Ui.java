package com.rita.pdftool;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/** 原生 View 的轻量视觉规范；只负责外观，不持有业务状态。 */
final class Ui {
    private Ui() { }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable rect(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    static GradientDrawable outline(Context c, int fill, int stroke, float radiusDp) {
        GradientDrawable d = rect(fill, dp(c, radiusDp));
        d.setStroke(dp(c, 0.75f), stroke);
        return d;
    }

    /** minSdk24 可直接使用 Ripple；实体背景与按压色不会再互相覆盖。 */
    static RippleDrawable touch(Context c, int fill, int pressed, float radiusDp) {
        GradientDrawable content = rect(fill, dp(c, radiusDp));
        return new RippleDrawable(ColorStateList.valueOf(pressed), content,
                rect(Color.WHITE, dp(c, radiusDp)));
    }

    static void styleSlider(SeekBar slider, int fill, int track) {
        Context c = slider.getContext();
        if (Palette.isLiquid(c)) {
            boolean dark = Palette.dark(c) || (Color.alpha(track) < 160 && Color.red(track) < 200);
            LiquidGlass.styleSlider(slider, fill, track, dark);
            return;
        }
        int height = dp(c, 5);
        LayerDrawable rail = new LayerDrawable(new Drawable[]{
                rect(track, height / 2f),
                new ClipDrawable(rect(fill, height / 2f), Gravity.START, ClipDrawable.HORIZONTAL)});
        rail.setId(0, android.R.id.background);
        rail.setId(1, android.R.id.progress);
        for (int i = 0; i < rail.getNumberOfLayers(); i++) {
            rail.setLayerHeight(i, height);
            rail.setLayerGravity(i, Gravity.FILL_HORIZONTAL | Gravity.CENTER_VERTICAL);
        }
        slider.setProgressDrawable(rail);
        GradientDrawable thumb = rect(fill, dp(c, 7));
        thumb.setSize(dp(c, 12), dp(c, 12));
        slider.setThumb(thumb);
        slider.setSplitTrack(false);
    }

    static void card(View view, float radius) {
        Context c = view.getContext();
        if (Palette.isLiquid(c)) {
            float r = Math.max(radius, 18f);
            view.setBackground(LiquidGlass.surface(c, LiquidGlass.Material.FROSTED, r));
            view.setElevation(dp(c, 1.5f));
            view.setClipToOutline(true);
            return;
        }
        view.setBackground(outline(c, Palette.cardBg(c), Palette.divider(c), radius));
        view.setClipToOutline(true);
    }

    static void shelfCard(View view, boolean selected, float radius) {
        Context c = view.getContext();
        if (Palette.isLiquid(c)) {
            float r = Math.max(radius, 18f);
            view.setBackground(LiquidGlass.surface(c,
                    selected ? LiquidGlass.Material.LENS : LiquidGlass.Material.FROSTED, r));
            view.setForeground(touch(c, Color.TRANSPARENT, Palette.press(c), r));
            view.setElevation(dp(c, selected ? 2.5f : 1.5f));
            view.setClipToOutline(true);
            return;
        }
        view.setBackground(outline(c, selected ? Palette.selRowBg(c) : Palette.cardBg(c), Palette.divider(c), radius));
        view.setForeground(touch(c, Color.TRANSPARENT, Palette.press(c), radius));
        view.setClipToOutline(true);
    }

    static void addShelfProgress(android.widget.LinearLayout column) {
        Context c = column.getContext();
        PageMotion.Progress bar = new PageMotion.Progress(c, Palette.surface(c), Palette.primary(c), false);
        bar.setId(R.id.shelf_progress_bar);
        bar.setVisibility(View.GONE);
        android.widget.LinearLayout.LayoutParams lp =
                new android.widget.LinearLayout.LayoutParams(-1, dp(c, 5));
        lp.topMargin = dp(c, 7);
        column.addView(bar, lp);
    }

    static void bindShelfProgress(View row, int percent) {
        PageMotion.Progress bar = row.findViewById(R.id.shelf_progress_bar);
        if (bar == null) return;
        bar.setVisibility(percent >= 0 ? View.VISIBLE : View.GONE);
        bar.setFraction(Math.max(0, percent) / 100f);
    }

    static ImageView icon(Context c, int drawable, int color, int size, int box) {
        ImageView icon = new ImageView(c);
        icon.setImageResource(drawable);
        icon.setColorFilter(color);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset = dp(c, Math.max(0, box - size) / 2f);
        icon.setPadding(inset, inset, inset, inset);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    static ImageView iconButton(Context c, int drawable, String label, Runnable action) {
        ImageView button = icon(c, drawable, Palette.textMain(c), 21, 48);
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setContentDescription(label);
        button.setFocusable(true);
        if (Palette.isLiquid(c)) {
            button.setBackground(LiquidGlass.interactiveSurface(c, LiquidGlass.Material.CLEAR, 24, Palette.dark(c), 0));
            button.setElevation(dp(c, 3));
            LiquidGlass.bindSpringPress(button);
        } else {
            button.setBackground(outline(c, Palette.cardBg(c), Palette.divider(c), 24));
            button.setForeground(touch(c, Color.TRANSPARENT, Palette.press(c), 24));
        }
        PageMotion.click(button, v -> {
            PageMotion.rotate(button);
            action.run();
        });
        return button;
    }

    static TextView text(Context c, String value, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView title(Context c, String value, float sp) {
        TextView t = text(c, value, sp, Palette.textMain(c));
        t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return t;
    }

    /** 胶囊选项：仍由现有 TextView 承担点击与回调。 */
    static void pill(Context c, TextView t, boolean selected) {
        t.setGravity(Gravity.CENTER);
        t.setTextSize(13);
        t.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setTextColor(selected ? Palette.accent(c) : Palette.textSub(c));
        t.setSelected(selected);
        if (Palette.isLiquid(c)) {
            t.setBackground(selected
                    ? LiquidGlass.interactiveSurface(c, LiquidGlass.Material.LENS, 14, Palette.dark(c), 0)
                    : touch(c, Color.TRANSPARENT, Palette.press(c), 14));
            t.setElevation(selected ? dp(c, 2.5f) : 0);
            LiquidGlass.bindSpringPress(t);
        } else {
            t.setBackground(touch(c, selected ? Palette.cardBg(c) : Color.TRANSPARENT, Palette.press(c), 9));
            t.setElevation(selected ? dp(c, 1) : 0);
        }
    }

    /**
     * 「新」角标（1.22.0）：红底白字小胶囊，默认 GONE。
     *
     * <p>只造视图不绑数据：调用方把它叠进封面容器的左上角，
     * 绑定时机用 {@link #bindNewBadge}（列表复用条目时必须每次重绑）。
     */
    static TextView newBadge(Context c) {
        TextView b = new TextView(c);
        b.setText("新");
        b.setTextSize(9.5f);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setBackground(Palette.isLiquid(c)
                ? LiquidGlass.surface(c, LiquidGlass.Material.TINTED, 9, Palette.dark(c), Palette.badgeBg(c))
                : rect(Palette.badgeBg(c), dp(c, 8)));
        b.setPadding(dp(c, 5), dp(c, 2), dp(c, 5), dp(c, 2));
        b.setVisibility(android.view.View.GONE);
        return b;
    }

    /**
     * 按当前状态绑定「新」角标。
     *
     * <p>⚠️ ListView/GridView 会复用条目：旧条目残留的 VISIBLE 状态不会自己消失，
     * 每次绑定数据时都要走到这里（状态不对也照写，别做「没变就不写」的优化）。
     */
    static void bindNewBadge(View badge, java.io.File f) {
        if (badge == null) return;
        boolean isNew = f != null && !Prefs.isRead(f.getAbsolutePath())
                && FileStatCache.of(f).changedAfter(Prefs.getSeenAt());
        bindNewBadge(badge, isNew);
    }

    static void bindNewBadge(View badge, boolean isNew) {
        badge.setVisibility(isNew ? View.VISIBLE : View.GONE);
    }

    /** 系统 Switch 只换轨道与拇指配色，保留原生触摸、动画和无障碍语义。 */
    static Switch toggle(Context c, boolean checked, CompoundButton.OnCheckedChangeListener cb) {
        if (Palette.isLiquid(c)) return LiquidGlass.toggle(c, checked, cb);
        Switch s = new Switch(c);
        StateListDrawable track = new StateListDrawable();
        GradientDrawable on = rect(Palette.primary(c), dp(c, 15));
        on.setSize(dp(c, 52), dp(c, 30));
        GradientDrawable off = rect(Palette.chip(c), dp(c, 15));
        off.setSize(dp(c, 52), dp(c, 30));
        track.addState(new int[]{android.R.attr.state_checked}, on);
        track.addState(new int[0], off);
        s.setTrackDrawable(track);
        GradientDrawable thumb = rect(0xfffffdf6, dp(c, 12));
        thumb.setSize(dp(c, 24), dp(c, 24));
        s.setThumbDrawable(new android.graphics.drawable.InsetDrawable(thumb, dp(c, 3)));
        s.setShowText(false);
        s.setSplitTrack(false);
        s.setSwitchMinWidth(dp(c, 52));
        s.setChecked(checked);
        s.setOnCheckedChangeListener(cb);
        return s;
    }
}
