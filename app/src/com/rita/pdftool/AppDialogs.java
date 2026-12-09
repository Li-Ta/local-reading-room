package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.TextView;

/** 应用弹窗统一使用当前预设的明暗调色板；保留原生列表和输入行为。 */
final class AppDialogs {
    private AppDialogs() { }

    // https://developer.android.com/reference/android/app/AlertDialog.Builder#Builder(android.content.Context,%20int)
    static AlertDialog.Builder builder(Context context) {
        UiPreset preset = Palette.preset(context);
        boolean dark = Palette.dark(context);
        int theme;
        if (preset.isLiquidGlass()) {
            theme = dark ? R.style.AppDialog_LiquidGlass_Dark : R.style.AppDialog_LiquidGlass;
        } else if (dark) {
            theme = R.style.AppDialog_Dark;
        } else if (preset == UiPreset.STUDIO) {
            theme = R.style.AppDialog_Studio;
        } else if (preset == UiPreset.MIST) {
            theme = R.style.AppDialog_Mist;
        } else {
            theme = R.style.AppDialog;
        }
        return new AlertDialog.Builder(context, theme) {
            @Override public AlertDialog show() {
                AlertDialog dialog = super.show();
                style(dialog);
                return dialog;
            }
        };
    }

    private static void style(AlertDialog dialog) {
        Context c = dialog.getContext();
        boolean liquid = Palette.isLiquid(c);
        Window window = dialog.getWindow();
        if (window != null) {
            // https://developer.android.com/reference/android/view/Window#setBackgroundDrawable(android.graphics.drawable.Drawable)
            if (liquid) {
                window.setBackgroundDrawable(new InsetDrawable(
                        LiquidGlass.surface(c, LiquidGlass.Material.CLEAR, 26),
                        Ui.dp(c, 16), Ui.dp(c, 6), Ui.dp(c, 16), Ui.dp(c, 6)));
                LiquidGlassShader.applyDialogBackdropBlur(window, Ui.dp(c, 20));
            } else {
                window.setBackgroundDrawable(new InsetDrawable(
                        Ui.outline(c, Palette.pageBg(c), Palette.divider(c), Palette.radius(c)),
                        Ui.dp(c, 20), Ui.dp(c, 6), Ui.dp(c, 20), Ui.dp(c, 6)));
            }
        }
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            message.setTextColor(Palette.textMain(c));
            message.setTextSize(14.5f);
            message.setLineSpacing(Ui.dp(c, 2), 1f);
        }
        styleButton(dialog, DialogInterface.BUTTON_NEGATIVE);
        styleButton(dialog, DialogInterface.BUTTON_NEUTRAL);
        styleButton(dialog, DialogInterface.BUTTON_POSITIVE);
    }

    private static void styleButton(AlertDialog dialog, int which) {
        Button button = dialog.getButton(which);
        if (button == null || button.getVisibility() != View.VISIBLE) return;
        Context c = dialog.getContext();
        boolean primary = which == DialogInterface.BUTTON_POSITIVE;
        boolean destructive = primary && button.getText().toString().startsWith("删除");
        // 深色下普通主题色按钮用深墨字；危险操作用独立的深红底与白字。
        int fill = destructive ? c.getResources().getColor(R.color.badge_new_bg)
                : primary ? Palette.primary(c) : Palette.tint(c);
        button.setTextColor(destructive ? android.graphics.Color.WHITE
                : primary ? Palette.onPrimary(c) : Palette.textMain(c));
        button.setAllCaps(false);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextSize(13f);
        button.setMinHeight(Ui.dp(c, 48));
        button.setMinimumHeight(Ui.dp(c, 48));
        button.setPadding(Ui.dp(c, 14), Ui.dp(c, 8), Ui.dp(c, 14), Ui.dp(c, 8));
        if (Palette.isLiquid(c)) {
            LiquidGlass.Material mat = (primary || destructive)
                    ? LiquidGlass.Material.TINTED : LiquidGlass.Material.FROSTED;
            button.setBackground(new InsetDrawable(
                    LiquidGlass.interactiveSurface(c, mat, 16, Palette.dark(c), (primary || destructive) ? fill : 0),
                    Ui.dp(c, 3), Ui.dp(c, 2), Ui.dp(c, 3), Ui.dp(c, 2)));
            LiquidGlass.bindSpringPress(button);
        } else {
            button.setBackground(new InsetDrawable(Ui.touch(c, fill, Palette.press(c), 12),
                    Ui.dp(c, 3), Ui.dp(c, 2), Ui.dp(c, 3), Ui.dp(c, 2)));
        }
    }
}
