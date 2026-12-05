package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Two-by-two preset previews using the exact palette each card applies. */
final class PresetPanel extends LinearLayout {
    PresetPanel(MainActivity host) {
        super(host);
        setOrientation(VERTICAL);
        setPadding(dp(14), dp(12), dp(14), dp(14));
        Ui.card(this, 18);
        UiPreset active = Palette.preset(host);
        TextView title = Ui.text(host, "界面预设", 13, Palette.textSub(host));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        addView(title);
        UiPreset[] presets = UiPreset.values();
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(host);
            for (int col = 0; col < 2; col++) {
                UiPreset preset = presets[row * 2 + col];
                boolean selected = preset == active;
                LayoutParams space = new LayoutParams(0, -1, 1f);
                if (col == 0) space.setMarginEnd(dp(10));
                line.addView(card(host, preset, selected), space);
            }
            addTop(line, 10);
        }
        LinearLayout sample = new LinearLayout(host);
        sample.setOrientation(VERTICAL);
        sample.setPadding(dp(11), dp(11), dp(11), dp(11));
        sample.setBackground(Ui.outline(host, Palette.pageBg(host), Palette.divider(host), 14));
        sample.addView(Ui.text(host, "实时预览 · " + active.title, 12, Palette.accent(host)));
        TextView demo = Ui.text(host, "接着看", 14, Palette.textMain(host));
        demo.setTypeface(Typeface.DEFAULT_BOLD);
        demo.setPadding(0, dp(8), 0, dp(9));
        sample.addView(demo);
        PageMotion.Progress meter = new PageMotion.Progress(host, Palette.surface(host), Palette.primary(host), true);
        meter.setFraction(.68f);
        sample.addView(meter, new LayoutParams(-1, dp(5)));
        meter.grow();
        addTop(sample, 12);
    }

    private View card(MainActivity host, UiPreset preset, boolean selected) {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(8), dp(8), dp(8), dp(9));
        card.setBackground(Ui.outline(host, selected ? Palette.cardBg(host) : Palette.surface(host),
                selected ? Palette.primary(host) : Palette.divider(host), 14));
        card.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), 14));
        card.setClipToOutline(true);
        FrameLayout swatch = new FrameLayout(host);
        swatch.setBackground(Ui.rect(preset.background(false), dp(9)));
        swatch.setClipToOutline(true);
        swatch.addView(new Swatch(host, preset), new FrameLayout.LayoutParams(-1, -1));
        if (selected) {
            TextView tag = Ui.text(host, "使用中", 10, Palette.onPrimary(host));
            tag.setGravity(Gravity.CENTER);
            tag.setPadding(dp(6), dp(3), dp(6), dp(3));
            tag.setBackground(Ui.rect(Palette.primary(host), dp(10)));
            FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            position.setMarginEnd(dp(4));
            position.topMargin = dp(4);
            swatch.addView(tag, position);
        }
        card.addView(swatch, new LayoutParams(-1, dp(54)));
        TextView name = Ui.text(host, preset.title, 13.5f, Palette.textMain(host));
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(0, dp(7), 0, 0);
        card.addView(name);
        TextView hint = Ui.text(host, preset.description(), 11, Palette.textSub(host));
        hint.setPadding(0, dp(4), 0, 0);
        card.addView(hint);
        card.setSelected(selected);
        card.setFocusable(true);
        card.setContentDescription(preset.title + (selected ? "，使用中" : "，应用界面预设"));
        PageMotion.coverHover(card, 0);
        PageMotion.click(card, v -> {
            if (selected) return;
            Prefs.setUiPreset(preset.id);
            host.recreateAppearance();
        });
        return card;
    }

    private void addTop(View view, int top) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        addView(view, lp);
    }

    private int dp(float value) { return Ui.dp(getContext(), value); }

    private static final class Swatch extends View {
        private final UiPreset preset;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Swatch(Context context, UiPreset preset) { super(context); this.preset = preset; }

        @Override protected void onDraw(Canvas canvas) {
            float x = Ui.dp(getContext(), 8);
            float radius = Ui.dp(getContext(), 4);
            paint.setColor(preset.primary(false));
            canvas.drawRoundRect(x, x, getWidth() * .47f, Ui.dp(getContext(), 15), radius, radius, paint);
            paint.setColor(preset.card(false));
            canvas.drawRoundRect(x, Ui.dp(getContext(), 21), getWidth() * .78f, Ui.dp(getContext(), 40), radius, radius, paint);
            paint.setColor(preset.primary(false));
            canvas.drawRoundRect(getWidth() - Ui.dp(getContext(), 35), getHeight() - Ui.dp(getContext(), 16),
                    getWidth() - x, getHeight() - Ui.dp(getContext(), 6), radius, radius, paint);
        }
    }
}
