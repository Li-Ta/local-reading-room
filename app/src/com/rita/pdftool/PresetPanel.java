package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** 界面预设选择面板：分为「纸感经典」与「液态玻璃」两组实时预览卡片。 */
final class PresetPanel extends LinearLayout {
    PresetPanel(MainActivity host) {
        super(host);
        setOrientation(VERTICAL);
        setPadding(dp(14), dp(12), dp(14), dp(14));
        Ui.card(this, 18);
        UiPreset active = Palette.preset(host);

        List<UiPreset> paper = new ArrayList<>();
        List<UiPreset> liquid = new ArrayList<>();
        for (UiPreset p : UiPreset.values()) {
            if (p.isLiquidGlass()) liquid.add(p);
            else paper.add(p);
        }

        addGroupTitle(host, "纸感经典", false);
        addGrid(host, paper, active);

        addGroupTitle(host, "液态玻璃 · 多套配色", true);
        addGrid(host, liquid, active);

        LinearLayout sample = new LinearLayout(host);
        sample.setOrientation(VERTICAL);
        sample.setPadding(dp(12), dp(11), dp(12), dp(12));
        if (Palette.isLiquid(host)) {
            sample.setBackground(LiquidGlass.surface(host, LiquidGlass.Material.CLEAR, 18));
        } else {
            sample.setBackground(Ui.outline(host, Palette.pageBg(host), Palette.divider(host), 14));
        }
        LinearLayout sampleHeader = new LinearLayout(host);
        sampleHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView previewTag = Ui.text(host, "当前使用 · " + active.title, 12, Palette.accent(host));
        previewTag.setTypeface(Typeface.DEFAULT_BOLD);
        sampleHeader.addView(previewTag, new LayoutParams(0, -2, 1f));
        TextView sampleBtn = Ui.text(host, active.isLiquidGlass() ? "液态玻璃" : "纸感模式", 10.5f, Palette.onPrimary(host));
        sampleBtn.setGravity(Gravity.CENTER);
        sampleBtn.setPadding(dp(9), dp(4), dp(9), dp(4));
        sampleBtn.setBackground(Palette.isLiquid(host)
                ? LiquidGlass.surface(host, LiquidGlass.Material.TINTED, 12)
                : Ui.rect(Palette.primary(host), dp(10)));
        sampleHeader.addView(sampleBtn, new LayoutParams(-2, -2));
        sample.addView(sampleHeader, new LayoutParams(-1, -2));

        TextView demo = Ui.text(host, active.description(), 12.5f, Palette.textSub(host));
        demo.setPadding(0, dp(6), 0, dp(9));
        sample.addView(demo);
        PageMotion.Progress meter = new PageMotion.Progress(host, Palette.surface(host), Palette.primary(host), true);
        meter.setFraction(.68f);
        sample.addView(meter, new LayoutParams(-1, dp(Palette.isLiquid(host) ? 7 : 5)));
        meter.grow();
        addTop(sample, 12);
    }

    private void addGroupTitle(MainActivity host, String label, boolean topSpace) {
        TextView title = Ui.text(host, label, 13, Palette.textSub(host));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        if (topSpace) addTop(title, 14);
        else addView(title);
    }

    private void addGrid(MainActivity host, List<UiPreset> list, UiPreset active) {
        for (int i = 0; i < list.size(); i += 2) {
            LinearLayout line = new LinearLayout(host);
            UiPreset left = list.get(i);
            boolean hasRight = i + 1 < list.size();
            LayoutParams leftSpace = new LayoutParams(0, -1, 1f);
            if (hasRight) leftSpace.setMarginEnd(dp(10));
            line.addView(card(host, left, left == active), leftSpace);
            if (hasRight) {
                UiPreset right = list.get(i + 1);
                line.addView(card(host, right, right == active), new LayoutParams(0, -1, 1f));
            }
            addTop(line, 10);
        }
    }

    private View card(MainActivity host, UiPreset preset, boolean selected) {
        boolean isLiquidHost = Palette.isLiquid(host);
        boolean darkPreview = Palette.dark(host) && preset.isLiquidGlass();
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(8), dp(8), dp(8), dp(9));
        if (isLiquidHost) {
            card.setBackground(LiquidGlass.surface(host,
                    selected ? LiquidGlass.Material.LENS : LiquidGlass.Material.FROSTED, 18));
        } else {
            card.setBackground(Ui.outline(host, selected ? Palette.cardBg(host) : Palette.surface(host),
                    selected ? Palette.primary(host) : Palette.divider(host), 14));
        }
        card.setForeground(Ui.touch(host, Color.TRANSPARENT, Palette.press(host), isLiquidHost ? 18 : 14));
        card.setClipToOutline(true);

        FrameLayout swatch = new FrameLayout(host);
        swatch.setBackground(Ui.rect(preset.background(darkPreview), dp(preset.isLiquidGlass() ? 12 : 9)));
        swatch.setClipToOutline(true);
        swatch.addView(new Swatch(host, preset, darkPreview), new FrameLayout.LayoutParams(-1, -1));
        if (selected) {
            TextView tag = Ui.text(host, "使用中", 10, Palette.onPrimary(host));
            tag.setGravity(Gravity.CENTER);
            tag.setPadding(dp(6), dp(3), dp(6), dp(3));
            tag.setBackground(isLiquidHost
                    ? LiquidGlass.surface(host, LiquidGlass.Material.TINTED, 10)
                    : Ui.rect(Palette.primary(host), dp(10)));
            FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            position.setMarginEnd(dp(4));
            position.topMargin = dp(4);
            swatch.addView(tag, position);
        }
        card.addView(swatch, new LayoutParams(-1, dp(preset.isLiquidGlass() ? 64 : 54)));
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
        private final boolean dark;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Swatch(Context context, UiPreset preset, boolean dark) {
            super(context);
            this.preset = preset;
            this.dark = dark;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (preset.isLiquidGlass()) {
                float w = getWidth(), h = getHeight();
                drawOrb(canvas, preset.orb1(dark), w * .18f, h * .22f, Math.max(1f, w * .56f));
                drawOrb(canvas, preset.orb2(dark), w * .84f, h * .76f, Math.max(1f, w * .52f));
                int o3 = preset.orb3(dark);
                if (o3 != 0) drawOrb(canvas, o3, w * .76f, h * .18f, Math.max(1f, w * .42f));
                paint.setShader(null);

                float pad = Ui.dp(getContext(), 8);
                float r = Ui.dp(getContext(), 10);
                // 晶透卡片本体
                paint.setColor(dark ? LiquidGlass.withAlpha(preset.card(true), 0xB8) : 0xBCFFFFFF);
                canvas.drawRoundRect(pad, Ui.dp(getContext(), 8), w * .68f, h - Ui.dp(getContext(), 22), r, r, paint);
                // 顶部水晶发丝高光边
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Ui.dp(getContext(), 1));
                paint.setColor(dark ? LiquidGlass.withAlpha(preset.primary(true), 0x88) : 0xF0FFFFFF);
                canvas.drawRoundRect(pad, Ui.dp(getContext(), 8), w * .68f, h - Ui.dp(getContext(), 22), r, r, paint);
                paint.setStyle(Paint.Style.FILL);
                // 卡片内强调条
                paint.setColor(preset.primary(dark));
                canvas.drawRoundRect(pad + Ui.dp(getContext(), 7), Ui.dp(getContext(), 15),
                        w * .44f, Ui.dp(getContext(), 20), Ui.dp(getContext(), 3), Ui.dp(getContext(), 3), paint);
                // 底部悬浮液态胶囊底栏 + 透镜指示块
                float pillH = Ui.dp(getContext(), 14);
                float pillR = pillH * .5f;
                float py = h - pillH - Ui.dp(getContext(), 5);
                paint.setColor(dark ? LiquidGlass.withAlpha(preset.card(true), 0xCC) : 0xCEFFFFFF);
                canvas.drawRoundRect(pad, py, w - pad, py + pillH, pillR, pillR, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(dark ? 0x60FFFFFF : 0xF0FFFFFF);
                canvas.drawRoundRect(pad, py, w - pad, py + pillH, pillR, pillR, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(preset.primary(dark));
                canvas.drawRoundRect(pad + Ui.dp(getContext(), 3), py + Ui.dp(getContext(), 2.5f),
                        pad + Ui.dp(getContext(), 30), py + pillH - Ui.dp(getContext(), 2.5f), pillR, pillR, paint);
                return;
            }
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

        private void drawOrb(Canvas canvas, int color, float cx, float cy, float radius) {
            paint.setShader(new RadialGradient(cx, cy, radius, color, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, radius, paint);
        }
    }
}
