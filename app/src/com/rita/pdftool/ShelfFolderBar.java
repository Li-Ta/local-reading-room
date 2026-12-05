package com.rita.pdftool;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One explicit up action and a read-only breadcrumb, shared by all four libraries. */
final class ShelfFolderBar extends LinearLayout {
    private final TextView path;

    ShelfFolderBar(Context context, Runnable up) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackgroundColor(Palette.cardBg(context));
        setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 16), 0);
        TextView back = Ui.text(context, "‹ 返回上一级", 13, Palette.accent(context));
        back.setContentDescription("返回上一级");
        back.setGravity(Gravity.CENTER);
        back.setPadding(Ui.dp(context, 9), 0, Ui.dp(context, 9), 0);
        back.setBackground(Ui.touch(context, 0, Palette.press(context), 12));
        back.setFocusable(true);
        PageMotion.click(back, view -> up.run());
        addView(back, new LayoutParams(-2, Ui.dp(context, 48)));
        path = Ui.text(context, "", 12.5f, Palette.textSub(context));
        path.setSingleLine(true);
        path.setEllipsize(TextUtils.TruncateAt.START);
        LayoutParams label = new LayoutParams(0, -2, 1f);
        label.setMarginStart(Ui.dp(context, 8));
        addView(path, label);
        show(null);
    }

    void show(String breadcrumb) {
        path.setText(breadcrumb);
        setVisibility(breadcrumb == null ? GONE : VISIBLE);
    }
}
