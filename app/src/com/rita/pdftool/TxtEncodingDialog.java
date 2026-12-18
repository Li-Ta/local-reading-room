package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.view.View;
import java.io.File;
import java.util.function.Consumer;

final class TxtEncodingDialog {
    private final NovelActivity activity;
    private final File file;
    private final TxtNovelSource.Encoding current;
    private final Consumer<TxtNovelSource.Encoding> apply;
    private final Runnable cancel;
    private AlertDialog dialog;
    private TextView preview;
    private int generation;
    private boolean accepted;

    TxtEncodingDialog(NovelActivity activity, File file, TxtNovelSource.Encoding current,
                      Consumer<TxtNovelSource.Encoding> apply, Runnable cancel) {
        this.activity = activity; this.file = file; this.current = current;
        this.apply = apply; this.cancel = cancel;
    }

    void show() {
        AlertDialog.Builder builder = AppDialogs.builder(activity).setTitle("TXT 编码");
        Context c = builder.getContext();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(c, 22), 0, Ui.dp(c, 22), 0);
        box.addView(Ui.text(c, "仅影响这本书。若只是个别字显示方框，先试试更换字体。", 14, Palette.textSub(c)));
        Spinner picker = new Spinner(c, Spinner.MODE_DROPDOWN);
        picker.setPopupBackgroundDrawable(AppDialogs.frost(c, Palette.dark(c), 16));
        TxtNovelSource.Encoding[] options = TxtNovelSource.Encoding.values();
        String[] labels = new String[options.length];
        for (int i = 0; i < labels.length; i++) labels[i] = options[i].label;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(c, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        picker.setSelection(current.ordinal());
        picker.setContentDescription("文字编码");
        box.addView(picker, new LinearLayout.LayoutParams(-1, Ui.dp(c, 48)));
        ScrollView scroll = new ScrollView(c);
        preview = Ui.text(c, "正在读取预览…", 16, Palette.textMain(c));
        scroll.addView(preview);
        box.addView(scroll, new LinearLayout.LayoutParams(-1, Ui.dp(c, 170)));
        dialog = builder.setView(box).setNegativeButton("取消", null)
                .setPositiveButton("应用", (d, w) -> {
                    accepted = true;
                    apply.accept(options[picker.getSelectedItemPosition()]);
                }).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        dialog.setOnDismissListener(d -> { generation++; if (!accepted && !activity.isFinishing() && !activity.isDestroyed()) cancel.run(); });
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> view, View row, int position, long id) {
                load(options[position]);
                scroll.scrollTo(0, 0);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
    }

    private void load(TxtNovelSource.Encoding encoding) {
        int id = ++generation;
        preview.setText("正在读取预览…");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        new Thread(() -> {
            String sample;
            boolean valid;
            try {
                sample = TxtNovelSource.preview(file, encoding);
                valid = true;
            } catch (Exception | OutOfMemoryError e) {
                sample = e.getMessage() == null ? "无法预览此文件" : e.getMessage();
                valid = false;
            }
            String message = sample.isEmpty() ? "文件开头没有可显示的内容" : sample;
            boolean enabled = valid;
            activity.runOnUiThread(() -> {
                if (id != generation || activity.isDestroyed() || !dialog.isShowing()) return;
                preview.setText(message);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(enabled);
            });
        }, "txt-preview").start();
    }
}
