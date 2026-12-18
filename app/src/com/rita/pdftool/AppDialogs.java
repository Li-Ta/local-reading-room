package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import java.util.function.Consumer;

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
        Window window = dialog.getWindow();
        if (window != null) stylePanel(window, c);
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

    private static void stylePanel(Window window, Context c) {
        boolean dark = Palette.dark(c);
        boolean liquid = Palette.isLiquid(c);
        GradientDrawable panel = frost(c, dark, liquid ? 26 : Palette.radius(c));
        int x = Ui.dp(c, liquid ? 16 : 20), y = Ui.dp(c, 6);
        window.setBackgroundDrawable(new InsetDrawable(panel, x, y, x, y));
        blurBehind(window, c, panel, dark);
    }

    /** 同一窗口内的浮层不能模糊宿主，直接使用磨砂弹窗的不透明底色。 */
    static GradientDrawable frost(Context c, boolean dark, int radiusDp) {
        UiPreset preset = Palette.preset(c);
        GradientDrawable panel = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                preset.dialogColors(dark, false));
        panel.setCornerRadius(Ui.dp(c, radiusDp));
        int rim = preset.isLiquidGlass() ? (dark ? 0x38ffffff : 0xeeffffff) : preset.divider(dark);
        panel.setStroke(Math.max(1, Ui.dp(c, 0.75f)), rim);
        return panel;
    }

    static void styleReaderLoading(View panel) {
        Context c = panel.getContext();
        panel.setBackground(frost(c, Palette.dark(c), 0));
        TextView message = panel.findViewById(R.id.loading_text);
        if (message != null) message.setTextColor(Palette.textSub(c));
    }

    /** 总览和大图需要完整的手势区域，背景铺满窗口，不使用普通弹窗的内缩与描边。 */
    static void styleViewer(Window window, Context c, boolean dark) {
        if (window == null) return;
        GradientDrawable panel = frost(c, dark, 0);
        panel.setStroke(0, 0);
        window.setBackgroundDrawable(panel);
        window.setDimAmount(dark ? .56f : .46f);
        blurBehind(window, c, panel, dark);
    }

    private static void blurBehind(Window window, Context c, GradientDrawable panel, boolean dark) {
        // 只模糊窗口后面的内容，前景文字、勾选框和按钮照常绘制。
        // https://source.android.com/docs/core/display/window-blurs
        if (Build.VERSION.SDK_INT < 31) return;
        UiPreset preset = Palette.preset(c);
        try {
            WindowManager.LayoutParams params = window.getAttributes();
            params.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
            // api-guard: 31
            params.setBlurBehindRadius(Math.min(30, Ui.dp(c, 8)));
            window.setAttributes(params);
            if (!preset.isLiquidGlass()) return;
            // api-guard: 31
            window.setBackgroundBlurRadius(Math.min(110, Ui.dp(c, 28)));
        } catch (RuntimeException | LinkageError unsupported) {
            return; // 底色已经不透明。
        }

        // 系统可能在弹窗显示期间关闭模糊。跟随窗口挂载状态，保留业务层的关闭回调。
        WindowManager manager = window.getWindowManager();
        View decor = window.getDecorView();
        Consumer<Boolean> update = enabled ->
                panel.setColors(preset.dialogColors(dark, Boolean.TRUE.equals(enabled)));
        View.OnAttachStateChangeListener binding = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                try {
                    // api-guard: 31
                    manager.addCrossWindowBlurEnabledListener(update);
                } catch (RuntimeException | LinkageError unsupported) {
                    update.accept(false);
                }
            }
            @Override public void onViewDetachedFromWindow(View view) {
                try {
                    // api-guard: 31
                    manager.removeCrossWindowBlurEnabledListener(update);
                } catch (RuntimeException | LinkageError ignored) { }
            }
        };
        decor.addOnAttachStateChangeListener(binding);
        if (decor.isAttachedToWindow()) binding.onViewAttachedToWindow(decor);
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
