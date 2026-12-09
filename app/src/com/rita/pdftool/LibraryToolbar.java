package com.rita.pdftool;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** 三个「书库」页共用的本数 / 实时搜索 / 排序 / 排布工具栏。 */
final class LibraryToolbar extends LinearLayout {
    static final int STATUS_ALL = 0;
    static final int STATUS_UNREAD = 1;
    static final int STATUS_READING = 2;
    static final int STATUS_FINISHED = 3;
    private static final String[] STATUS_LABELS = {"全部", "未读", "在读", "已读"};

    private final EditText input;
    private final View focusTarget;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Consumer<String> onQuery;
    private final Runnable publish = this::publishQuery;
    private String published = "";
    private TextView[] statusChips;
    private IntConsumer statusChanged;

    static void addShelfTabs(LinearLayout parent, String[] titles, TextView[] targets, IntConsumer select) {
        Context c = parent.getContext();
        LinearLayout tabs = new LinearLayout(c);
        boolean liquid = Palette.isLiquid(c);
        tabs.setBackground(liquid
                ? LiquidGlass.surface(c, LiquidGlass.Material.FROSTED, 18)
                : Ui.rect(Palette.surface(c), Ui.dp(c, 12)));
        int padding = Ui.dp(c, liquid ? 4 : 3);
        tabs.setPadding(padding, padding, padding, padding);
        for (int i = 0; i < titles.length; i++) {
            int index = i;
            TextView tab = Ui.text(c, titles[i], 13, Palette.textSub(c));
            tab.setFocusable(true);
            tab.setMinimumHeight(Ui.dp(c, 44));
            tab.setMaxLines(2);
            tab.setEllipsize(TextUtils.TruncateAt.END);
            PageMotion.click(tab, v -> {
                PageMotion.pop(tab);
                select.accept(index);
            });
            LayoutParams item = new LayoutParams(0, -1, 1);
            if (i > 0) item.setMarginStart(padding);
            tabs.addView(tab, item);
            targets[i] = tab;
        }
        LayoutParams space = new LayoutParams(-1, -2);
        space.setMargins(Ui.dp(c, 20), Ui.dp(c, 2), Ui.dp(c, 20), Ui.dp(c, 9));
        parent.addView(tabs, space);
    }

    LibraryToolbar(Context c, View focusTarget, TextView count, TextView sort,
                   TextView layout, TextView select, Consumer<String> onQuery) {
        super(c);
        this.focusTarget = focusTarget;
        this.onQuery = onQuery;
        focusTarget.setFocusableInTouchMode(true);
        setOrientation(VERTICAL);
        setPadding(Ui.dp(c, 2), 0, Ui.dp(c, 2), 0);
        LinearLayout searchRow = new LinearLayout(c);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        addView(searchRow, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 48)));

        count.setMaxLines(c.getResources().getConfiguration().fontScale >= 1.5f ? 2 : 1);
        count.setTextSize(12f);
        count.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        count.setEllipsize(TextUtils.TruncateAt.END);
        count.setPadding(Ui.dp(c, 8), 0, 0, 0);

        LinearLayout search = new LinearLayout(c);
        search.setGravity(Gravity.CENTER_VERTICAL);
        boolean liquid = Palette.isLiquid(c);
        search.setBackground(liquid
                ? LiquidGlass.surface(c, LiquidGlass.Material.CLEAR, 22)
                : Ui.outline(c, Palette.cardBg(c), Palette.divider(c), 12));
        if (liquid) search.setElevation(Ui.dp(c, 2.5f));
        search.setPadding(Ui.dp(c, liquid ? 10 : 7), 0, liquid ? Ui.dp(c, 4) : 0, 0);
        // 计数与操作键按需要测宽，搜索框占剩余宽度。
        // https://developer.android.com/develop/ui/views/layout/linear#layout-weight
        LayoutParams searchParams = new LayoutParams(0, Ui.dp(c, 44), 1f);
        searchParams.setMarginStart(Ui.dp(c, 6));
        searchParams.setMarginEnd(Ui.dp(c, 2));
        searchRow.addView(search, searchParams);
        ImageView icon = new ImageView(c);
        icon.setImageResource(R.drawable.ic_search);
        icon.setColorFilter(Palette.textSub(c));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        search.addView(icon, new LayoutParams(Ui.dp(c, 22), Ui.dp(c, 36)));


        input = new EditText(c);
        input.setSingleLine(true);
        input.setHint("搜索书名");
        input.setContentDescription("搜索书名");
        input.setTextSize(13);
        input.setTextColor(Palette.textMain(c));
        input.setHintTextColor(Palette.textSub(c));
        input.setBackground(null);
        input.setPadding(Ui.dp(c, 4), 0, Ui.dp(c, 3), 0);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.addView(input, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

        TextView clear = Ui.text(c, "×", 18, Palette.textSub(c));
        clear.setGravity(Gravity.CENTER);
        clear.setContentDescription("清空搜索");
        clear.setBackground(liquid
                ? LiquidGlass.interactiveSurface(c, LiquidGlass.Material.LENS, 15, Palette.dark(c), 0)
                : Ui.touch(c, Color.TRANSPARENT, Palette.press(c), 12));
        clear.setVisibility(GONE);
        clear.setOnClickListener(v -> clearSearch());
        LayoutParams clearLp = new LayoutParams(Ui.dp(c, liquid ? 30 : 29), liquid ? Ui.dp(c, 30) : LayoutParams.MATCH_PARENT);
        search.addView(clear, clearLp);
        // https://developer.android.com/reference/android/widget/TextView#addTextChangedListener(android.text.TextWatcher)
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                boolean show = s.length() > 0;
                if (liquid && PageMotion.animatorsEnabled(c)) {
                    if (show && clear.getVisibility() != VISIBLE) {
                        clear.setVisibility(VISIBLE);
                        clear.setScaleX(0.3f);
                        clear.setScaleY(0.3f);
                        clear.setAlpha(0f);
                        clear.animate().scaleX(1f).scaleY(1f).alpha(1f)
                                .setDuration(240).setInterpolator(Glass.spring()).start();
                    } else if (!show && clear.getVisibility() == VISIBLE) {
                        clear.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f)
                                .setDuration(140).withEndAction(() -> {
                                    if (input.length() == 0) clear.setVisibility(GONE);
                                }).start();
                    }
                } else {
                    clear.setVisibility(show ? VISIBLE : GONE);
                }
                // 合并连打的字；清空和搜索键立即生效。
                // https://developer.android.com/reference/android/os/Handler#postDelayed(java.lang.Runnable,long)
                handler.removeCallbacks(publish);
                if (s.length() == 0) publishQuery();
                else handler.postDelayed(publish, 120);
            }
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            finishEditing();
            return true;
        });

        LinearLayout actions = new LinearLayout(c);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        int actionHeight = c.getResources().getConfiguration().fontScale >= 1.5f ? 56 : 48;
        addView(actions, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, actionHeight)));
        actions.addView(count, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        actions.addView(sort, actionParams(c, sort, 12.5f, 5));
        actions.addView(layout, actionParams(c, layout, 18f, 0));
        layout.setMinWidth(Ui.dp(c, 48));
        if (select != null) actions.addView(select, actionParams(c, select, 12.5f, 5));
    }

    /** 书库阅读状态筛选条：全部 / 未读 / 在读 / 已读。 */
    void addStatusFilter(IntSupplier current, IntConsumer changed) {
        Context c = getContext();
        statusChanged = changed;
        LinearLayout bar = new LinearLayout(c);
        boolean liquid = Palette.isLiquid(c);
        bar.setBackground(liquid
                ? LiquidGlass.surface(c, LiquidGlass.Material.FROSTED, 16)
                : Ui.rect(Palette.surface(c), Ui.dp(c, 10)));
        int pad = Ui.dp(c, 3);
        bar.setPadding(pad, pad, pad, pad);
        statusChips = new TextView[STATUS_LABELS.length];
        int active = current.getAsInt();
        for (int i = 0; i < STATUS_LABELS.length; i++) {
            final int status = i;
            TextView chip = Ui.text(c, STATUS_LABELS[i], 12f, Palette.textSub(c));
            chip.setFocusable(true);
            chip.setSingleLine(true);
            chip.setMinimumHeight(Ui.dp(c, 32));
            Ui.pill(c, chip, i == active);
            PageMotion.click(chip, v -> {
                if (current.getAsInt() == status) return;
                paintStatus(status);
                changed.accept(status);
            });
            LayoutParams lp = new LayoutParams(0, Ui.dp(c, 32), 1f);
            if (i > 0) lp.setMarginStart(pad);
            bar.addView(chip, lp);
            statusChips[i] = chip;
        }
        LayoutParams row = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        row.topMargin = Ui.dp(c, 2);
        row.bottomMargin = Ui.dp(c, 4);
        addView(bar, row);
    }

    void resetStatusFilter() {
        if (statusChips == null || statusChanged == null) return;
        paintStatus(STATUS_ALL);
        statusChanged.accept(STATUS_ALL);
    }

    private void paintStatus(int selected) {
        if (statusChips == null) return;
        Context c = getContext();
        for (int i = 0; i < statusChips.length; i++) {
            Ui.pill(c, statusChips[i], i == selected);
        }
    }

    static boolean matchesProgress(Prefs.Progress p, int status) {
        if (status == STATUS_ALL) return true;
        boolean started = p != null && p.started();
        boolean finished = p != null && p.finished();
        if (status == STATUS_UNREAD) return !started;
        if (status == STATUS_READING) return started && !finished;
        return finished;
    }

    static boolean matchesNovel(Prefs.NovelPosition p, int status) {
        if (status == STATUS_ALL) return true;
        if (status == STATUS_UNREAD) return p == null;
        if (status == STATUS_READING) return p != null && !p.finished;
        return p != null && p.finished;
    }

    private static LayoutParams actionParams(Context c, TextView v, float sp, int pad) {
        v.setTextSize(sp);
        v.setSingleLine(true);
        v.setGravity(Gravity.CENTER);
        v.setPadding(Ui.dp(c, pad), 0, Ui.dp(c, pad), 0);
        v.setBackground(Ui.touch(c, Color.TRANSPARENT, Palette.press(c), 8));
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
    }

    static LayoutParams rowParams(Context c) {
        LayoutParams p = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        p.setMargins(Ui.dp(c, 16), Ui.dp(c, 4), Ui.dp(c, 16), 0);
        return p;
    }

    static void updateLayoutButton(TextView button, boolean grid) {
        button.setText(grid ? "☰" : "▦");
        button.setContentDescription(grid ? "切换为列表" : "切换为九宫格");
    }

    static void bindSort(TextView button, String[] labels, IntSupplier current, IntConsumer changed) {
        button.setText("排序：" + labels[sortIndex(labels, current)]);
        PageMotion.click(button, v -> AppDialogs.builder(button.getContext())
                .setTitle("排序方式")
                .setSingleChoiceItems(labels, sortIndex(labels, current), (d, which) -> {
                    changed.accept(which);
                    button.setText("排序：" + labels[which]);
                    d.dismiss();
                    PageMotion.tapAfterLayout(button);
                })
                .setNegativeButton("取消", null)
                .show());
    }

    private static int sortIndex(String[] labels, IntSupplier current) {
        int i = current.getAsInt();
        return i >= 0 && i < labels.length ? i : 0;
    }

    private void publishQuery() {
        String query = input.getText().toString().trim();
        if (query.equals(published)) return;
        published = query;
        onQuery.accept(query);
    }

    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(publish);
        super.onDetachedFromWindow();
    }

    boolean hasInput() { return input.length() > 0; }

    void setSearchHint(String hint) {
        input.setHint(hint);
        input.setContentDescription(hint);
    }

    void clearSearch() {
        finishEditing();
        input.setText("");
    }

    void finishEditing() {
        handler.removeCallbacks(publish);
        publishQuery();
        if (!input.hasFocus()) return;
        InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(input.getWindowToken(), 0);
        focusTarget.requestFocus();
    }
}
