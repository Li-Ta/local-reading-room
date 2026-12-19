package com.rita.pdftool;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;

/**
 * TXT 小说正文净化规则管理弹窗。
 *
 * <p>仅对阅读与正文搜索即时生效，不修改磁盘原 TXT 文件；配置存入 {@link Prefs} 并随备份导出导入。
 */
final class NovelCleanerDialog {

    private final NovelActivity host;
    private final String sampleRaw;
    private final Runnable onChanged;

    NovelCleanerDialog(NovelActivity host, String sampleRaw, Runnable onChanged) {
        this.host = host;
        this.sampleRaw = sampleRaw == null ? "" : sampleRaw;
        this.onChanged = onChanged;
    }

    void show() {
        NovelTextCleaner.Config cfg = NovelTextCleaner.parse(Prefs.getNovelTxtCleaner());
        openMainDialog(cfg);
    }

    private void openMainDialog(NovelTextCleaner.Config cfg) {
        int pad = Ui.dp(host, 16);
        ScrollView scroll = new ScrollView(host);
        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Ui.dp(host, 8), pad, Ui.dp(host, 8));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        TextView hint = Ui.text(host, "净化只影响展示与搜索，不改动手机上的原 TXT 文件。", 12.5f, Palette.textSub(host));
        root.addView(hint, lpBottom(Ui.dp(host, 10)));

        Switch swEnabled = addSwitchRow(root, "启用 TXT 正文净化", cfg.enabled);
        Switch swBlank = addSwitchRow(root, "合并连续多余空行", cfg.collapseBlankLines);
        Switch swTrim = addSwitchRow(root, "去除行首尾多余空白", cfg.trimLineSpaces);

        TextView secTitle = Ui.title(host, "自定义替换规则（" + cfg.rules.size() + " / " + NovelTextCleaner.MAX_RULES + "）", 14);
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(-1, -2);
        secLp.topMargin = Ui.dp(host, 12);
        secLp.bottomMargin = Ui.dp(host, 6);
        root.addView(secTitle, secLp);

        LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(-1, -2));

        final AlertDialog[] holder = {null};
        Runnable persist = () -> {
            cfg.enabled = swEnabled.isChecked();
            cfg.collapseBlankLines = swBlank.isChecked();
            cfg.trimLineSpaces = swTrim.isChecked();
            Prefs.setNovelTxtCleaner(NovelTextCleaner.serialize(cfg));
            if (onChanged != null) onChanged.run();
        };

        swEnabled.setOnCheckedChangeListener((b, v) -> persist.run());
        swBlank.setOnCheckedChangeListener((b, v) -> persist.run());
        swTrim.setOnCheckedChangeListener((b, v) -> persist.run());

        Runnable rebuildList = new Runnable() {
            @Override public void run() {
                secTitle.setText("自定义替换规则（" + cfg.rules.size() + " / " + NovelTextCleaner.MAX_RULES + "）");
                listBox.removeAllViews();
                if (cfg.rules.isEmpty()) {
                    TextView empty = Ui.text(host, "暂无自定义规则，可点下方「新增规则」或「常用模板」快速添加。", 13, Palette.textSub(host));
                    empty.setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6));
                    listBox.addView(empty);
                    return;
                }
                for (int i = 0; i < cfg.rules.size(); i++) {
                    final int idx = i;
                    NovelTextCleaner.Rule r = cfg.rules.get(i);
                    LinearLayout row = new LinearLayout(host);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Ui.dp(host, 10), Ui.dp(host, 8), Ui.dp(host, 10), Ui.dp(host, 8));
                    row.setBackground(Ui.touch(host, Palette.cardBg(host), Palette.press(host), 10));

                    LinearLayout info = new LinearLayout(host);
                    info.setOrientation(LinearLayout.VERTICAL);
                    String tag = r.regex ? "正则" : "文本";
                    String status = r.enabled ? "已启用" : "已停用";
                    TextView nameTv = Ui.title(host, r.displayName() + "  [" + tag + " · " + status + "]", 13.5f);
                    String sub = r.replacement.isEmpty()
                            ? "删除：" + r.pattern
                            : "「" + r.pattern + "」→「" + r.replacement + "」";
                    TextView subTv = Ui.text(host, sub, 12, Palette.textSub(host));
                    subTv.setMaxLines(2);
                    info.addView(nameTv);
                    info.addView(subTv);
                    row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

                    row.setOnClickListener(v -> {
                        cfg.rules.set(idx, r.withEnabled(!r.enabled));
                        persist.run();
                        this.run();
                    });
                    row.setOnLongClickListener(v -> {
                        AppDialogs.builder(host).setTitle(r.displayName())
                                .setItems(new String[]{r.enabled ? "停用规则" : "启用规则", "编辑规则", "删除规则"}, (d, which) -> {
                                    if (which == 0) {
                                        cfg.rules.set(idx, r.withEnabled(!r.enabled));
                                        persist.run();
                                        this.run();
                                    } else if (which == 1) {
                                        openEditRuleDialog(cfg, idx, () -> { persist.run(); this.run(); });
                                    } else {
                                        cfg.rules.remove(idx);
                                        persist.run();
                                        this.run();
                                    }
                                }).setNegativeButton("取消", null).show();
                        return true;
                    });
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                    rlp.bottomMargin = Ui.dp(host, 6);
                    listBox.addView(row, rlp);
                }
            }
        };
        rebuildList.run();

        AlertDialog dialog = AppDialogs.builder(host)
                .setTitle("TXT 正文净化规则")
                .setView(scroll)
                .setPositiveButton("完成", (d, w) -> persist.run())
                .setNeutralButton("新增规则", null)
                .setNegativeButton("常用模板", null)
                .create();
        holder[0] = dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (cfg.rules.size() >= NovelTextCleaner.MAX_RULES) {
                host.toast("最多保留 " + NovelTextCleaner.MAX_RULES + " 条净化规则");
                return;
            }
            openEditRuleDialog(cfg, -1, () -> { persist.run(); rebuildList.run(); });
        });
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v ->
                openPresetsDialog(cfg, () -> { persist.run(); rebuildList.run(); }));
    }

    private void openPresetsDialog(NovelTextCleaner.Config cfg, Runnable refresh) {
        List<NovelTextCleaner.Rule> presets = NovelTextCleaner.builtinPresets();
        String[] labels = new String[presets.size()];
        for (int i = 0; i < presets.size(); i++) labels[i] = presets.get(i).name;
        AppDialogs.builder(host)
                .setTitle("添加常用净化模板")
                .setItems(labels, (d, which) -> {
                    NovelTextCleaner.Rule chosen = presets.get(which);
                    for (NovelTextCleaner.Rule existing : cfg.rules) {
                        if (existing.pattern.equals(chosen.pattern) && existing.regex == chosen.regex) {
                            host.toast("该模板已存在");
                            return;
                        }
                    }
                    if (cfg.rules.size() >= NovelTextCleaner.MAX_RULES) {
                        host.toast("规则数量已达上限");
                        return;
                    }
                    cfg.enabled = true;
                    cfg.rules.add(chosen);
                    refresh.run();
                    host.toast("已添加「" + chosen.name + "」");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openEditRuleDialog(NovelTextCleaner.Config cfg, int editIndex, Runnable refresh) {
        NovelTextCleaner.Rule orig = editIndex >= 0 ? cfg.rules.get(editIndex) : null;
        int pad = Ui.dp(host, 16);
        ScrollView scroll = new ScrollView(host);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Ui.dp(host, 8), pad, Ui.dp(host, 8));
        scroll.addView(box, new ViewGroup.LayoutParams(-1, -2));

        EditText nameInput = makeInput("规则名称（可选，如：去网址水印）", orig == null ? "" : orig.name);
        EditText patInput = makeInput("匹配内容（必填）", orig == null ? "" : orig.pattern);
        EditText repInput = makeInput("替换为（留空表示删除）", orig == null ? "" : orig.replacement);
        CheckBox regexBox = new CheckBox(host);
        regexBox.setText("使用正则表达式");
        regexBox.setTextColor(Palette.textMain(host));
        regexBox.setChecked(orig != null && orig.regex);

        TextView previewTitle = Ui.text(host, "当前章首段预览：", 12, Palette.textSub(host));
        TextView previewText = Ui.text(host, "", 12.5f, Palette.textMain(host));
        previewText.setMaxLines(5);
        previewText.setPadding(Ui.dp(host, 10), Ui.dp(host, 8), Ui.dp(host, 10), Ui.dp(host, 8));
        previewText.setBackground(Ui.rect(Palette.cardBg(host), Ui.dp(host, 8)));

        box.addView(nameInput, lpBottom(Ui.dp(host, 8)));
        box.addView(patInput, lpBottom(Ui.dp(host, 8)));
        box.addView(repInput, lpBottom(Ui.dp(host, 8)));
        box.addView(regexBox, lpBottom(Ui.dp(host, 8)));
        box.addView(previewTitle, lpBottom(Ui.dp(host, 4)));
        box.addView(previewText, new LinearLayout.LayoutParams(-1, -2));

        String snippet = sampleRaw.length() > 260 ? sampleRaw.substring(0, 260) : sampleRaw;
        Runnable updatePreview = () -> {
            String pat = patInput.getText().toString();
            String rep = repInput.getText().toString();
            boolean isRegex = regexBox.isChecked();
            String err = NovelTextCleaner.validatePattern(pat, isRegex);
            if (err != null) {
                previewText.setText(err);
                return;
            }
            if (snippet.isEmpty()) {
                previewText.setText("当前章节为空，保存后即生效。");
                return;
            }
            NovelTextCleaner.Config temp = cfg.copy();
            temp.enabled = true;
            NovelTextCleaner.Rule cand = new NovelTextCleaner.Rule(
                    nameInput.getText().toString(), pat, rep, isRegex, true);
            if (editIndex >= 0 && editIndex < temp.rules.size()) temp.rules.set(editIndex, cand);
            else temp.rules.add(cand);
            String cleaned = NovelTextCleaner.compile(temp).clean(snippet);
            previewText.setText(cleaned.equals(snippet) ? "（本段未命中此规则）\n" + cleaned : cleaned);
        };
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { updatePreview.run(); }
        };
        patInput.addTextChangedListener(watcher);
        repInput.addTextChangedListener(watcher);
        regexBox.setOnCheckedChangeListener((b, c) -> updatePreview.run());
        updatePreview.run();

        AlertDialog dlg = AppDialogs.builder(host)
                .setTitle(orig == null ? "新增净化规则" : "编辑净化规则")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pat = patInput.getText().toString();
            String rep = repInput.getText().toString();
            boolean isRegex = regexBox.isChecked();
            String err = NovelTextCleaner.validatePattern(pat, isRegex);
            if (err != null) {
                host.toast(err);
                return;
            }
            NovelTextCleaner.Rule next = new NovelTextCleaner.Rule(
                    nameInput.getText().toString(), pat, rep, isRegex, orig == null || orig.enabled);
            if (editIndex >= 0 && editIndex < cfg.rules.size()) cfg.rules.set(editIndex, next);
            else cfg.rules.add(next);
            cfg.enabled = true;
            refresh.run();
            dlg.dismiss();
        });
    }

    private EditText makeInput(String hint, String value) {
        EditText et = new EditText(host);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(Palette.textMain(host));
        et.setHintTextColor(Palette.textSub(host));
        et.setSingleLine(true);
        return et;
    }

    private Switch addSwitchRow(LinearLayout parent, String label, boolean checked) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6));
        TextView tv = Ui.text(host, label, 14, Palette.textMain(host));
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(host);
        sw.setChecked(checked);
        row.addView(sw, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return sw;
    }

    private LinearLayout.LayoutParams lpBottom(int margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = margin;
        return lp;
    }
}
