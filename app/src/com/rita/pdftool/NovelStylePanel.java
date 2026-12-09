package com.rita.pdftool;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;

/** The same draft controls back the inline reader panel and the default-style dialog. */
final class NovelStylePanel {
    private final Activity activity;
    private final NovelTextView reader;
    private final Runnable pickFont, finished;
    private final NovelTextView.PreviewPosition anchor;
    private final String path, initialFont;
    private final boolean override;
    private AlertDialog dialog;
    private FrameLayout inlineSlot;
    private TextView familyButton, weightButton, complete;
    private CompoundButton onlyBook;
    private View[] swatches;
    private TextView sample;
    private java.util.function.DoubleConsumer sizeControl, lineControl, gapControl;
    private float size, line, gap;
    private NovelPaper paper;
    private NovelTypography.Family family;
    private NovelTypography.Weight weight;
    private String custom;
    private boolean loading, active, brightnessChanged;
    private Float brightness;
    private final java.util.Set<File> staged = new java.util.HashSet<>();
    private final Runnable refresh = this::preview;

    NovelStylePanel(Activity activity, NovelTextView reader, String path, Runnable pickFont, Runnable finished) {
        this.activity = activity; this.reader = reader; this.pickFont = pickFont; this.finished = finished;
        this.path = path;
        override = Prefs.getNovelBookStyle(path) != null;
        Prefs.NovelStyle initial = Prefs.effectiveNovelStyle(path);
        initialFont = initial.custom;
        setDraft(initial);
        anchor = reader == null ? null : reader.previewPosition();
    }

    void show() {
        AlertDialog.Builder builder = AppDialogs.builder(activity).setTitle("小说排版（默认）");
        Context context = builder.getContext();
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), Ui.dp(context, 8));
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        sample = Ui.text(context, "风从窗边经过，纸页翻到下一章。", size, Palette.textMain(context));
        int inset = Ui.dp(context, 13);
        sample.setPadding(inset, inset, inset, inset);
        content.addView(sample, new LinearLayout.LayoutParams(-1, -2));
        preview();
        section(content, "常用排版");
        addSizeAndLineControls(content);
        gapControl = addSlider(content, "段距", 0, 250, 5, gap, this::changeGap);
        section(content, "字体与纸面");
        familyButton = option(content, "字体：" + family.label, this::chooseFamily);
        weightButton = option(content, "粗细：" + weight.label, this::chooseWeight);
        option(content, "导入字体", () -> { if (!loading) pickFont.run(); });
        addPaperOptions(content);
        section(content, "预设");
        option(content, "排版预设", this::presets);
        dialog = builder.setView(panel).setNegativeButton("取消", null)
                .setPositiveButton("应用", (d, w) -> commit()).show();
        active = true;
        complete = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        dialog.getWindow().setDimAmount(.18f);
        // Place controls at the bottom so the current page remains visible above them.
        dialog.getWindow().setGravity(android.view.Gravity.BOTTOM);
        int maxHeight = (int)(context.getResources().getDisplayMetrics().heightPixels * .66f);
        dialog.getWindow().setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, maxHeight);
        dialog.setOnDismissListener(d -> finish());
    }

    void showInline(FrameLayout slot, float initialBrightness, java.util.function.Consumer<Float> paintBrightness) {
        inlineSlot = slot;
        active = true;
        Context c = slot.getContext();
        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPaddingRelative(Ui.dp(c, 16), Ui.dp(c, 4), Ui.dp(c, 16), Ui.dp(c, 4));
        View divider = new View(c);
        divider.setBackgroundColor(Palette.divider(c));
        content.addView(divider, new LinearLayout.LayoutParams(-1, Ui.dp(c, 1)));
        addSizeAndLineControls(content);
        java.util.function.DoubleConsumer light = addSlider(content, "亮度", 20, 100, 1, initialBrightness, value -> {
            brightness = value;
            brightnessChanged = true;
            paintBrightness.accept(value);
        });
        addPaperOptions(content);

        LinearLayout font = row(content);
        addLabel(font, "字体");
        familyButton = pill(font, family.label, this::chooseFamily);
        pill(font, "导入字体", () -> { if (!loading) pickFont.run(); });
        if (Prefs.canSaveNovelBookStyle(path)) {
            onlyBook = Ui.toggle(c, override, null);
            onlyBook.setText("仅本书");
            onlyBook.setTextSize(11.5f);
            onlyBook.setTextColor(Palette.textMain(c));
            onlyBook.setContentDescription("排版仅本书");
            LinearLayout.LayoutParams toggle = new LinearLayout.LayoutParams(-2, Ui.dp(c, 44));
            toggle.setMarginStart(Ui.dp(c, 8));
            font.addView(onlyBook, toggle);
        }

        LinearLayout advanced = new LinearLayout(c);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(View.GONE);
        content.addView(advanced);
        gapControl = addSlider(advanced, "段距", 0, 250, 5, gap, this::changeGap);
        weightButton = option(advanced, "粗细：" + weight.label, this::chooseWeight);
        option(advanced, "排版预设", this::presets);
        option(advanced, "亮度跟随全局", () -> {
            brightness = null;
            brightnessChanged = true;
            light.accept(Prefs.getBrightness());
            paintBrightness.accept(Prefs.getBrightness());
        });
        if (override) option(advanced, "恢复本书默认排版", () -> {
            Prefs.saveNovelBookStyle(path, null);
            dismiss();
        });
        LinearLayout actions = row(content);
        pill(actions, "更多排版", () -> {
            boolean expand = advanced.getVisibility() != View.VISIBLE;
            advanced.setVisibility(expand ? View.VISIBLE : View.GONE);
            if (expand) PageMotion.enter(advanced, 0, 8, 0);
        });
        pill(actions, "取消", this::dismiss);
        complete = pill(actions, "应用", () -> {
            if (!loading && commit()) dismiss();
        });
        complete.setTextColor(Palette.onPrimary(c));
        complete.setBackground(Palette.isLiquid(c)
                ? LiquidGlass.interactiveSurface(c, LiquidGlass.Material.TINTED, 20, Palette.dark(c), 0)
                : Ui.touch(c, Palette.primary(c), Palette.press(c), 20));
        if (Palette.isLiquid(c)) LiquidGlass.bindSpringPress(complete);

        ScrollView scroll = new ScrollView(c) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int limit = (int) (getResources().getDisplayMetrics().heightPixels * .47f);
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        slot.addView(scroll, new FrameLayout.LayoutParams(-1, -2));
        slot.setVisibility(View.VISIBLE);
        PageMotion.enter(content, 0, 12, 0);
    }

    private void addSizeAndLineControls(LinearLayout content) {
        sizeControl = addSlider(content, "字号", 1300, 3000, 50, size, value -> { size = value; queuePreview(); });
        lineControl = addSlider(content, "行距", 20, 160, 5, line, value -> { line = value; queuePreview(); });
    }

    private void changeGap(float value) {
        gap = value;
        queuePreview();
    }

    private boolean commit() {
        if (onlyBook != null && onlyBook.isChecked()) {
            if (!Prefs.saveNovelBookStyle(path, draft())) {
                Toast.makeText(activity, "未能保存本书排版", Toast.LENGTH_SHORT).show();
                return false;
            }
        } else {
            Prefs.saveNovelStyle(size, line, gap, paper, family, weight, custom);
            if (override) Prefs.saveNovelBookStyle(path, null);
        }
        if (brightnessChanged) {
            if (brightness == null) Prefs.clearBrightnessFor(path);
            else Prefs.setBrightnessFor(path, brightness);
        }
        return true;
    }

    private void finish() {
        if (!active) return;
        active = false;
        if (inlineSlot != null) {
            inlineSlot.removeAllViews();
            inlineSlot.setVisibility(View.GONE);
        }
        if (reader != null) {
            reader.removeCallbacks(refresh);
            reader.applyTextStyle(Prefs.effectiveNovelStyle(path));
            reader.previewStyle(anchor);
        }
        for (File file : staged) deleteUnusedFont(file);
        deleteUnusedFont(NovelTypography.fontFile(activity, initialFont));
        finished.run();
    }

    private Prefs.NovelStyle draft() { return new Prefs.NovelStyle(size, line, gap, paper, family, weight, custom); }

    private void setDraft(Prefs.NovelStyle style) {
        size = style.size; line = style.line; gap = style.gap; paper = style.paper;
        family = style.family; weight = style.weight; custom = style.custom;
        File font = NovelTypography.fontFile(activity, custom);
        if (font == null || !font.isFile()) {
            custom = "";
            if (family == NovelTypography.Family.CUSTOM) family = NovelTypography.Family.SERIF;
        }
    }

    void dismiss() {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        else finish();
    }

    private interface Value { void set(float value); }
    private java.util.function.DoubleConsumer addSlider(LinearLayout content, String name, int min, int max, int step, float value, Value setter) {
        Context c = content.getContext();
        LinearLayout line = row(content);
        addLabel(line, name);
        TextView label = Ui.text(c, sliderLabel(name, value), 11.5f, Palette.textSub(c));
        label.setGravity(Gravity.END);
        SeekBar slider = new SeekBar(c);
        Ui.styleSlider(slider, Palette.primary(c), Palette.surface(c));
        slider.setPaddingRelative(Ui.dp(c, 10), 0, Ui.dp(c, 10), 0);
        slider.setContentDescription(name);
        slider.setMax((max - min) / step);
        slider.setProgress(Math.round((value * 100 - min) / step));
        line.addView(slider, new LinearLayout.LayoutParams(0, Ui.dp(c, 44), 1));
        line.addView(label, new LinearLayout.LayoutParams(Ui.dp(c, 48), -2));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (!user) return;
                float next = (min + progress * step) / 100f;
                setter.set(next);
                label.setText(sliderLabel(name, next));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        return v -> {
            slider.setProgress((int) Math.round((v * 100 - min) / step));
            label.setText(sliderLabel(name, (float) v));
        };
    }
    private static String sliderLabel(String name, float value) {
        if (name.equals("亮度")) return Math.round(value * 100) + "%";
        if (name.equals("字号")) return (value == (int) value ? Integer.toString((int) value) : Float.toString(value)) + " sp";
        return String.format(Locale.US, "%.2f", name.equals("行距") ? 1f + value : value);
    }

    private LinearLayout row(LinearLayout content) {
        LinearLayout row = new LinearLayout(content.getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void addLabel(LinearLayout row, String name) {
        Context c = row.getContext();
        TextView label = Ui.text(c, name, 12.5f, Palette.textMain(c));
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        row.addView(label, new LinearLayout.LayoutParams(Ui.dp(c, 44), -2));
    }

    private TextView pill(LinearLayout row, String text, Runnable action) {
        Context c = row.getContext();
        TextView pill = Ui.text(c, text, 12, Palette.accent(c));
        pill.setGravity(Gravity.CENTER);
        pill.setMinHeight(Ui.dp(c, 44));
        pill.setMaxLines(2);
        pill.setPaddingRelative(Ui.dp(c, 4), Ui.dp(c, 3), Ui.dp(c, 4), Ui.dp(c, 3));
        if (Palette.isLiquid(c)) {
            pill.setBackground(LiquidGlass.interactiveSurface(c, LiquidGlass.Material.FROSTED, 20, Palette.dark(c), 0));
            LiquidGlass.bindSpringPress(pill);
        } else {
            pill.setBackground(Ui.touch(c, Palette.chip(c), Palette.press(c), 20));
        }
        pill.setFocusable(true);
        PageMotion.click(pill, v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginEnd(Ui.dp(c, 4));
        row.addView(pill, params);
        return pill;
    }
    private void section(LinearLayout content, String title) {
        Context context = content.getContext();
        TextView label = Ui.text(context, title, 12, Palette.textSub(context));
        label.setPadding(0, Ui.dp(context, 10), 0, Ui.dp(context, 4));
        if (android.os.Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        content.addView(label);
    }

    private TextView option(LinearLayout content, String title, Runnable action) {
        Context context = content.getContext();
        TextView button = Ui.text(context, title, 14, Palette.textMain(context));
        button.setMinHeight(Ui.dp(context, 48));
        button.setGravity(android.view.Gravity.CENTER_VERTICAL);
        button.setPaddingRelative(Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 4));
        if (Palette.isLiquid(context)) {
            button.setBackground(LiquidGlass.interactiveSurface(context, LiquidGlass.Material.FROSTED, 14, Palette.dark(context), 0));
            LiquidGlass.bindSpringPress(button);
        } else {
            button.setBackground(Ui.touch(context, Palette.tint(context), Palette.press(context), 10));
        }
        button.setFocusable(true);
        PageMotion.click(button, v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = Ui.dp(context, 4);
        content.addView(button, params);
        return button;
    }
    private void presets() {
        if (loading) return;
        org.json.JSONObject presets = Prefs.novelPresets();
        java.util.List<String> names = new java.util.ArrayList<>();
        presets.keys().forEachRemaining(names::add);
        java.util.Collections.sort(names);
        AlertDialog.Builder builder = AppDialogs.builder(activity).setTitle("排版预设")
                .setNegativeButton("返回", null).setPositiveButton("保存当前排版", (d, w) -> namePreset());
        if (names.isEmpty()) builder.setMessage("还没有预设。保存当前草稿，之后可快速切换。保存预设不会应用到正文。");
        else builder.setItems(names.toArray(new String[0]), (d, w) -> presetActions(names.get(w)));
        builder.show();
    }

    private void namePreset() {
        AlertDialog.Builder builder = AppDialogs.builder(activity).setTitle("保存当前排版");
        EditText name = new EditText(builder.getContext());
        name.setSingleLine(true);
        name.setHint("预设名称（最多 24 字）");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        AlertDialog input = builder.setView(name).setNegativeButton("取消", null)
                .setPositiveButton("保存", null).show();
        input.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String key = name.getText().toString().trim();
            org.json.JSONObject all = Prefs.novelPresets();
            if (key.isEmpty()) { name.setError("请输入预设名称"); return; }
            if (all.has(key)) { name.setError("已有同名预设，请换一个名称"); return; }
            if (all.length() >= 20) { name.setError("最多保存 20 套，请先删除不用的预设"); return; }
            try {
                org.json.JSONObject entry = new org.json.JSONObject().put("size", size).put("line", line)
                        .put("gap", gap).put("paper", paper.name()).put("family", family.name())
                        .put("weight", weight.name()).put("custom", family == NovelTypography.Family.CUSTOM ? custom : "");
                all.put(key, entry);
                Prefs.saveNovelPresets(all);
                input.dismiss();
                Toast.makeText(activity, "已保存预设：" + key, Toast.LENGTH_SHORT).show();
            } catch (org.json.JSONException e) { name.setError("未能保存预设"); }
        });
    }

    private void presetActions(String key) {
        AppDialogs.builder(activity).setTitle(key).setMessage("载入仅预览，点「应用」才会修改正在使用的排版。")
                .setNegativeButton("取消", null).setPositiveButton("载入预览", (d, w) -> loadPreset(key))
                .setNeutralButton("删除", (d, w) -> AppDialogs.builder(activity).setTitle("删除预设？")
                        .setMessage(key).setNegativeButton("取消", null).setPositiveButton("删除", (dd, ww) -> {
                            org.json.JSONObject all = Prefs.novelPresets();
                            org.json.JSONObject removed = all.optJSONObject(key);
                            all.remove(key);
                            Prefs.saveNovelPresets(all);
                            if (removed != null && !custom.equals(removed.optString("custom")))
                                deleteUnusedFont(NovelTypography.fontFile(activity, removed.optString("custom")));
                        }).show()).show();
    }

    private void loadPreset(String key) {
        org.json.JSONObject entry = Prefs.novelPresets().optJSONObject(key);
        if (entry == null) return;
        size = (float) entry.optDouble("size", 18);
        line = (float) entry.optDouble("line", .75);
        gap = (float) entry.optDouble("gap", 1.75);
        paper = NovelPaper.fromKey(entry.optString("paper"));
        family = NovelTypography.Family.fromKey(entry.optString("family"));
        weight = NovelTypography.Weight.fromKey(entry.optString("weight")).forApi(android.os.Build.VERSION.SDK_INT);
        if (family == NovelTypography.Family.CUSTOM) {
            String id = entry.optString("custom");
            File font = NovelTypography.fontFile(activity, id);
            if (font != null && font.isFile()) custom = id;
            else {
                family = NovelTypography.Family.SERIF;
                Toast.makeText(activity, "预设的自选字体已不可用，改用系统字体", Toast.LENGTH_LONG).show();
            }
        }
        sizeControl.accept(size); lineControl.accept(line); gapControl.accept(gap);
        updateFamilyLabel();
        weightButton.setText("粗细：" + weight.label);
        updatePaperOptions();
        queuePreview();
    }

    private void deleteUnusedFont(File file) {
        if (file == null || file.equals(NovelTypography.fontFile(activity, Prefs.getNovelCustomFont()))) return;
        String id = file.getName().replace(".font", "");
        if (Prefs.bookStyleUsesFont(id)) return;
        org.json.JSONObject all = Prefs.novelPresets();
        for (java.util.Iterator<String> keys = all.keys(); keys.hasNext();) {
            org.json.JSONObject entry = all.optJSONObject(keys.next());
            if (entry != null && file.equals(NovelTypography.fontFile(activity, entry.optString("custom")))) return;
        }
        file.delete();
    }

    private void chooseFamily() {
        NovelTypography.Family[] options = NovelTypography.Family.values();
        String[] names = new String[custom.isEmpty() ? 3 : options.length];
        for (int i = 0; i < names.length; i++) names[i] = options[i].label;
        AppDialogs.builder(activity).setTitle("字体").setSingleChoiceItems(names, family.ordinal(), (d, w) -> {
            family = options[w];
            updateFamilyLabel();
            queuePreview();
            d.dismiss();
        }).setNeutralButton("导入字体", (d, w) -> { if (!loading) pickFont.run(); })
                .setNegativeButton("取消", null).show();
    }
    private void chooseWeight() {
        NovelTypography.Weight[] options = android.os.Build.VERSION.SDK_INT >= 28 ? NovelTypography.Weight.values()
                : new NovelTypography.Weight[]{NovelTypography.Weight.REGULAR, NovelTypography.Weight.BOLD};
        String[] names = new String[options.length];
        int current = 0;
        for (int i = 0; i < names.length; i++) { names[i] = options[i].label; if (options[i] == weight) current = i; }
        AppDialogs.builder(activity).setTitle("粗细").setSingleChoiceItems(names, current, (d, w) -> {
            weight = options[w]; weightButton.setText("粗细：" + weight.label); queuePreview(); d.dismiss();
        }).setNegativeButton("取消", null).show();
    }
    private void addPaperOptions(LinearLayout content) {
        Context context = content.getContext();
        NovelPaper[] options = NovelPaper.values();
        LinearLayout choices = row(content);
        addLabel(choices, "纸色");
        swatches = new View[options.length];
        for (int i = 0; i < options.length; i++) {
            NovelPaper option = options[i];
            FrameLayout cell = new FrameLayout(context);
            View shade = new View(context);
            cell.addView(shade, new FrameLayout.LayoutParams(Ui.dp(context, 34), Ui.dp(context, 34), Gravity.CENTER));
            cell.setContentDescription(option.label + "纸色");
            cell.setFocusable(true);
            cell.setBackground(Ui.touch(context, 0, Palette.press(context), 20));
            PageMotion.click(cell, v -> {
                paper = option;
                updatePaperOptions();
                if (reader == null) preview();
                else reader.applyPaper(paper);
            });
            choices.addView(cell, new LinearLayout.LayoutParams(0, Ui.dp(context, 48), 1));
            swatches[i] = shade;
        }
        updatePaperOptions();
    }

    private void updatePaperOptions() {
        NovelPaper[] options = NovelPaper.values();
        for (int i = 0; i < options.length; i++) {
            NovelPaper option = options[i];
            Context c = swatches[i].getContext();
            int background = option == NovelPaper.AUTO ? Palette.pageBg(c) : option.background;
            android.graphics.drawable.GradientDrawable disc = Ui.rect(background, Ui.dp(c, 17));
            disc.setStroke(Ui.dp(c, option == paper ? 2 : 1),
                    option == paper ? Palette.primary(c) : Palette.divider(c));
            swatches[i].setBackground(disc);
            ((View) swatches[i].getParent()).setSelected(option == paper);
        }
    }

    private void updateFamilyLabel() {
        familyButton.setText((inlineSlot == null ? "字体：" : "") + family.label);
    }
    private void queuePreview() {
        if (reader == null) {
            preview();
            return;
        }
        reader.removeCallbacks(refresh);
        reader.postDelayed(refresh, 100);
    }
    private void preview() {
        if (reader == null) {
            sample.setTextSize(size);
            NovelTypography.apply(sample.getPaint(), family, weight, NovelTypography.fontFile(activity, custom));
            sample.setLineSpacing(Ui.dp(activity, gap), 1f + line * .45f);
            sample.setTextColor(paper == NovelPaper.AUTO ? Palette.textMain(activity) : paper.text);
            sample.setBackground(Ui.rect(paper == NovelPaper.AUTO ? Palette.surface(activity) : paper.background,
                    Ui.dp(activity, 12)));
            sample.requestLayout();
            sample.invalidate();
            return;
        }
        reader.applyTextStyle(size, line, gap, paper, family, weight, NovelTypography.fontFile(activity, custom));
        reader.previewStyle(anchor);
    }

    void importFont(Uri uri) {
        if (loading || !active) return;
        loading = true;
        complete.setEnabled(false);
        new Thread(() -> {
            File tmp = null, created = null;
            String key = null, failure = null;
            try {
                File dir = new File(activity.getFilesDir(), "novel-fonts");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建字体目录");
                tmp = File.createTempFile("import-", ".tmp", dir);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (InputStream in = activity.getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("无法打开所选文件");
                    byte[] bytes = new byte[8192];
                    int n, total = 0;
                    while ((n = in.read(bytes)) > 0) {
                        if ((total += n) > 32 * 1024 * 1024) throw new IOException("字体文件超过 32 MB");
                        out.write(bytes, 0, n); digest.update(bytes, 0, n);
                    }
                }
                try (DataInputStream in = new DataInputStream(new FileInputStream(tmp))) {
                    int signature = in.readInt();
                    if (signature != 0x00010000 && signature != 0x4f54544f && signature != 0x74727565)
                        throw new IOException("请选择有效的 TTF 或 OTF 文件");
                }
                NovelTypography.load(tmp);
                StringBuilder hash = new StringBuilder();
                for (byte x : digest.digest()) hash.append(String.format(Locale.US, "%02x", x & 255));
                key = hash.toString();
                File target = NovelTypography.fontFile(activity, key);
                if (!target.exists()) {
                    if (!tmp.renameTo(target)) throw new IOException("无法保存字体");
                    created = target;
                }
            } catch (Exception | OutOfMemoryError e) { failure = e.getMessage() == null ? "无法导入字体" : e.getMessage(); }
            finally { if (tmp != null) tmp.delete(); }
            String id = key, error = failure;
            File added = created;
            activity.runOnUiThread(() -> {
                loading = false;
                if (activity.isDestroyed() || !active) { if (added != null) added.delete(); return; }
                complete.setEnabled(true);
                if (error != null) { Toast.makeText(activity, error, Toast.LENGTH_LONG).show(); return; }
                if (added != null) staged.add(added);
                custom = id; family = NovelTypography.Family.CUSTOM;
                updateFamilyLabel();
                queuePreview();
            });
        }, "novel-font-import").start();
    }
}
