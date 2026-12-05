package com.rita.pdftool;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** A separate, initially collapsed group. Collapsing it never mutates stored records. */
final class MissingShelfGroup extends LinearLayout {
    private final TextView toggle;
    private boolean expanded;

    MissingShelfGroup(Context c, Runnable changed) {
        super(c);
        setPaddingRelative(Ui.dp(c, 16), Ui.dp(c, 4), Ui.dp(c, 16), 0);
        toggle = Ui.text(c, "", 13, Palette.accent(c));
        toggle.setMinHeight(Ui.dp(c, 48));
        toggle.setPaddingRelative(Ui.dp(c, 12), Ui.dp(c, 5), Ui.dp(c, 12), Ui.dp(c, 5));
        toggle.setBackground(Ui.touch(c, Palette.tint(c), Palette.press(c), 10));
        toggle.setFocusable(true);
        addView(toggle, new LayoutParams(-1, -2));
        toggle.setOnClickListener(v -> { expanded = !expanded; changed.run(); });
        setVisibility(GONE);
    }

    <T> List<T> arrange(List<T> source, Function<T, String> path) {
        List<T> available = new ArrayList<>(source.size());
        List<T> missing = new ArrayList<>();
        for (T row : source) {
            if (new File(path.apply(row)).exists()) available.add(row); else missing.add(row);
        }
        setVisibility(missing.isEmpty() ? GONE : VISIBLE);
        if (!missing.isEmpty()) {
            String title = "待定位 · " + missing.size() + " 本";
            toggle.setText(title + (expanded ? "   收起 ▴" : "   展开 ▾"));
            toggle.setContentDescription(title + (expanded ? "，收起" : "，展开"));
        }
        if (!expanded || missing.isEmpty()) return available;
        missing.addAll(available);
        return missing;
    }
}
