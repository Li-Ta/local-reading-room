package com.rita.pdftool;

import android.os.Build;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowInsets;
import android.widget.TextView;

/** Shared bottom-bar interactions and safe padding for all three readers. */
final class ReaderBottomBar {
    private ReaderBottomBar() { }

    static void applyInsets(View bar) {
        // Keep tap targets clear of the navigation bar and landscape cutouts.
        // https://developer.android.com/develop/ui/views/layout/edge-to-edge
        bar.setOnApplyWindowInsetsListener((v, insets) -> {
            int left = 0, right = 0, bottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.navigationBars()
                        | WindowInsets.Type.displayCutout());
                left = safe.left;
                right = safe.right;
                bottom = Math.max(safe.bottom, insets.getInsets(WindowInsets.Type.systemGestures()).bottom);
            }
            if (left != v.getPaddingLeft() || right != v.getPaddingRight()
                    || bottom != v.getPaddingBottom()) v.setPadding(left, 0, right, bottom);
            return insets;
        });
        bar.requestApplyInsets();
    }

    static void bind(View bar, Runnable location, Runnable mode, Runnable brightness,
                     Runnable presentation, Runnable auto, Runnable lock, boolean novel) {
        styleChrome(bar);
        TextView style = bar.findViewById(R.id.btn_presentation);
        if (novel) {
            style.setText("排版");
            style.setContentDescription("小说排版");
            describe(bar, R.id.btn_first, "本章开头");
            describe(bar, R.id.btn_prev, "上一屏");
            describe(bar, R.id.btn_next, "下一屏");
            describe(bar, R.id.btn_last, "本章末尾");
        }
        int[] actions = {R.id.btn_location, R.id.btn_mode, R.id.btn_dim, R.id.btn_presentation, R.id.btn_auto, R.id.btn_lock};
        int[] icons = {R.drawable.ic_location, R.drawable.ic_layout_direction, R.drawable.ic_sun,
                novel ? R.drawable.ic_typography : R.drawable.ic_tune, R.drawable.ic_reader_auto, R.drawable.reader_lock};
        for (int i = 0; i < actions.length; i++) {
            TextView key = bar.findViewById(actions[i]);
            android.content.Context c = key.getContext();
            android.graphics.drawable.Drawable icon = c.getDrawable(icons[i]).mutate();
            android.content.res.ColorStateList ink = new android.content.res.ColorStateList(
                    new int[][]{{android.R.attr.state_selected}, {}},
                    new int[]{Palette.accent(c), Palette.textSub(c)});
            icon.setTintList(ink);
            key.setTextColor(ink);
            int size = Ui.dp(c, 20);
            icon.setBounds(0, 0, size, size);
            key.setCompoundDrawables(null, icon, null, null);
            key.setCompoundDrawablePadding(Ui.dp(c, 3));
            key.setPadding(0, Ui.dp(c, 5), 0, Ui.dp(c, 4));
            key.setTextSize(11);
        }
        View page = bar.findViewById(R.id.page_info);
        page.setBackground(null); // Read-only; no false press affordance.
        bind(bar, R.id.btn_location, location);
        bind(bar, R.id.btn_mode, mode);
        bind(bar, R.id.btn_dim, brightness);
        bind(bar, R.id.btn_presentation, presentation);
        bind(bar, R.id.btn_auto, auto);
        bind(bar, R.id.btn_lock, lock);
        for (int id : new int[]{R.id.btn_first, R.id.btn_prev, R.id.btn_next, R.id.btn_last}) {
            View key = bar.findViewById(id);
            key.setFocusable(true);
            Anim.bindPress(key);
        }
    }

    /** The controls share the app palette even when the document has its own paper color. */
    private static void styleChrome(View bar) {
        android.content.Context c = bar.getContext();
        android.widget.SeekBar progress = bar.findViewById(R.id.progress_bar);
        Ui.styleSlider(progress, Palette.primary(c), Palette.surface(c));
        TextView page = bar.findViewById(R.id.page_info);
        page.setTextColor(Palette.textSub(c));
        for (int id : new int[]{R.id.reader_progress_location, R.id.reader_progress_percent}) {
            TextView label = bar.findViewById(id);
            label.setTextColor(Palette.textSub(c));
            label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        }
        View divider = bar.findViewById(R.id.reader_bar_divider);
        if (divider != null) divider.setBackgroundColor(Palette.divider(c));
        for (int id : new int[]{R.id.btn_first, R.id.btn_prev, R.id.btn_next, R.id.btn_last,
                R.id.btn_location, R.id.btn_mode, R.id.btn_dim, R.id.btn_presentation, R.id.btn_auto, R.id.btn_lock,
                R.id.btn_back, R.id.btn_menu, R.id.btn_favorite}) {
            View key = bar.getRootView().findViewById(id);
            if (key == null) continue;
            if (key instanceof TextView) ((TextView) key).setTextColor(Palette.textMain(c));
            if (key instanceof android.widget.ImageView) ((android.widget.ImageView) key).setImageTintList(
                    android.content.res.ColorStateList.valueOf(Palette.textMain(c)));
            boolean top = id == R.id.btn_back || id == R.id.btn_favorite || id == R.id.btn_menu;
            boolean liquid = Palette.isLiquid(c);
            if (!top) {
                key.setBackground(Ui.touch(c, android.graphics.Color.TRANSPARENT, Palette.press(c), liquid ? 16 : 12));
                continue;
            }
            int radius = 24;
            if (liquid) {
                android.graphics.drawable.Drawable glassKey = LiquidGlass.interactiveSurface(
                        c, LiquidGlass.Material.CLEAR, radius, Palette.dark(c), 0);
                key.setBackground(new android.graphics.drawable.InsetDrawable(glassKey, Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3)));
                LiquidGlass.bindSpringPress(key);
            } else {
                android.graphics.drawable.Drawable fill = Ui.outline(c, Palette.cardBg(c), Palette.divider(c), radius);
                android.graphics.drawable.RippleDrawable ripple = new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(Palette.press(c)), fill,
                        Ui.rect(android.graphics.Color.WHITE, Ui.dp(c, radius)));
                key.setBackground(new android.graphics.drawable.InsetDrawable(ripple, Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3)));
            }
        }
    }

    static void updateProgressLabels(View bar, String location, int percent) {
        setIfChanged(bar.findViewById(R.id.reader_progress_location), location);
        setIfChanged(bar.findViewById(R.id.reader_progress_percent), percent < 0 ? "" : percent + "%");
    }

    private static void setIfChanged(TextView label, String text) {
        if (!TextUtils.equals(label.getText(), text)) label.setText(text);
    }

    private static void describe(View bar, int id, String label) {
        bar.findViewById(id).setContentDescription(label);
    }

    private static void bind(View bar, int id, Runnable action) {
        View key = bar.findViewById(id);
        click(key, v -> action.run());
        key.setFocusable(true);
        Anim.bindPress(key);
    }

    static void click(View key, View.OnClickListener action) {
        PageMotion.click(key, Palette.primary(key.getContext()), action);
    }

    static boolean containsY(View bar, float y) {
        if (bar.getVisibility() != View.VISIBLE) return false;
        int[] location = new int[2];
        bar.getLocationInWindow(location);
        return y >= location[1] && y < location[1] + bar.getHeight();
    }
}
