package com.rita.pdftool;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Common book/title treatment for all reader modes. */
final class ReaderTopBar {
    private ReaderTopBar() { }

    static void applyHeight(View bar, TextView title, TextView location, int statusHeight) {
        bar.setPadding(0, statusHeight, 0, 0);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Palette.textMain(bar.getContext()));
        location.setTextColor(Palette.textSub(bar.getContext()));
        ViewGroup.LayoutParams lp = bar.getLayoutParams();
        if (lp == null) return;
        int twoLines = lineHeight(title) + lineHeight(location) + Ui.dp(bar.getContext(), 6);
        lp.height = statusHeight + Math.max(Ui.dp(bar.getContext(), 52), twoLines);
        bar.setLayoutParams(lp);
    }

    static PageMotion.Progress addProgress(FrameLayout container, int statusHeight) {
        PageMotion.Progress strip = new PageMotion.Progress(container.getContext(), Color.TRANSPARENT,
                Palette.primary(container.getContext()), false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, Ui.dp(container.getContext(), 3), Gravity.TOP);
        lp.topMargin = statusHeight;
        container.addView(strip, lp);
        container.post(() -> PageMotion.enter(container, 0, 22, 0));
        return strip;
    }

    static void positionProgress(PageMotion.Progress strip, int top) {
        if (strip == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) strip.getLayoutParams();
        if (lp.topMargin == top) return;
        lp.topMargin = top;
        strip.setLayoutParams(lp);
    }

    static void applySurface(View bar) {
        if (bar instanceof GlassPanel) {
            GlassPanel panel = (GlassPanel) bar;
            boolean liquid = Palette.isLiquid(bar.getContext());
            panel.setTint(bar.getId() == R.id.top_bar
                    ? Palette.pageBg(bar.getContext()) : Palette.cardBg(bar.getContext()));
            panel.setCornerRadiusDp(liquid && bar.getId() != R.id.top_bar ? 22f : -1f);
            if (liquid) panel.setElevation(Ui.dp(bar.getContext(), 8));
        }
    }

    static void statusInk(Activity activity, boolean lightSurface) {
        if (Build.VERSION.SDK_INT >= 30) { // api-guard: 30
            android.view.WindowInsetsController controller = activity.getWindow().getInsetsController();
            if (controller != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                controller.setSystemBarsAppearance(lightSurface ? mask : 0, mask);
            }
        } else {
            View decor = activity.getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(lightSurface ? flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    : flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }

    static void setLocation(TextView view, String label) {
        if (!TextUtils.equals(view.getText(), label)) view.setText(label);
        view.setVisibility(TextUtils.isEmpty(label) ? View.GONE : View.VISIBLE);
    }

    private static int lineHeight(TextView view) {
        Paint.FontMetricsInt fm = view.getPaint().getFontMetricsInt();
        return fm.bottom - fm.top;
    }
}
