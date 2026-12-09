package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.IntConsumer;

/** Shared controls across Recent pages. Only the selection capsule follows the list scroll. */
final class RecentShelfChrome extends LinearLayout {
    interface Source {
        View recentHeader();
        int[] recentCounts();
        default boolean showRecentFilters() { return true; }
    }

    private static final int HEADER_DP = 48;
    private static final int FILTER_DP = 40;
    private static final int TOP_DP = 4;
    private static final int BOTTOM_DP = 2;
    private final FrameLayout header;
    private final FilterBar filter;
    private View activeHeader;

    RecentShelfChrome(Context c, IntConsumer select, String inProgress, String finished) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.canvasBg(c));
        header = new FrameLayout(c);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, HEADER_DP)));
        filter = new FilterBar(c, select, inProgress, finished);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, FILTER_DP));
        lp.setMargins(Ui.dp(c, 20), Ui.dp(c, TOP_DP), Ui.dp(c, 20), Ui.dp(c, BOTTOM_DP));
        addView(filter, 0, lp);
        setVisibility(INVISIBLE);
    }

    static int heightPx(Context c) {
        return Ui.dp(c, HEADER_DP) + Ui.dp(c, FILTER_DP) + Ui.dp(c, TOP_DP) + Ui.dp(c, BOTTOM_DP);
    }

    void bind(Source source, int selected) {
        View next = source.recentHeader();
        if (next != activeHeader) {
            header.removeAllViews();
            activeHeader = next;
            if (next != null) {
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        Ui.dp(getContext(), 44));
                lp.setMargins(Ui.dp(getContext(), 20), Ui.dp(getContext(), 4), Ui.dp(getContext(), 20), 0);
                header.addView(next, lp);
            }
        }
        filter.setVisibility(source.showRecentFilters() ? VISIBLE : INVISIBLE);
        filter.bindLabels(source.recentCounts(), selected);
    }

    void setPosition(float position) { filter.setPosition(position); }

    private static final class FilterBar extends LinearLayout {
        private final String[] titles;
        private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextView[] labels = new TextView[ShelfSwipeOrder.RECENT_ALL + 1];
        private final float radius;
        private final boolean liquid;
        private final LiquidGlass.SurfaceDrawable trackGlass;
        private final LiquidGlass.SurfaceDrawable activeGlass;
        private float position;

        FilterBar(Context c, IntConsumer select, String inProgress, String finished) {
            super(c);
            titles = new String[]{inProgress, finished, "全部记录"};
            liquid = Palette.isLiquid(c);
            trackGlass = liquid ? LiquidGlass.surface(c, LiquidGlass.Material.FROSTED, 20) : null;
            activeGlass = liquid ? LiquidGlass.surface(c, LiquidGlass.Material.TINTED, 20) : null;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 2));
            setWillNotDraw(false);
            radius = Ui.dp(c, 20);
            for (int i = 0; i < labels.length; i++) {
                int index = i;
                TextView label = Ui.text(c, "", 12, Palette.textSub(c));
                label.setMaxLines(2);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                label.setGravity(Gravity.CENTER);
                label.setBackground(Ui.touch(c, android.graphics.Color.TRANSPARENT, Palette.press(c), 14));
                if (liquid) LiquidGlass.bindSpringPress(label);
                PageMotion.click(label, v -> select.accept(index));
                LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
                if (i + 1 < labels.length) lp.setMarginEnd(Ui.dp(c, 7));
                addView(label, lp);
                labels[i] = label;
            }
        }

        void bindLabels(int[] counts, int selected) {
            for (int i = 0; i < labels.length; i++) {
                TextView label = labels[i];
                String title = titles[i] + " " + counts[i];
                if (!title.contentEquals(label.getText())) label.setText(title);
                label.setSelected(i == selected);
                label.setTextColor(i == selected ? Palette.onPrimary(getContext()) : Palette.textMain(getContext()));
                label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            }
        }

        void setPosition(float page) {
            float next = Math.max(0, Math.min(labels.length - 1, page));
            if (position == next) return;
            position = next;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (liquid && trackGlass != null && activeGlass != null) {
                for (View chip : labels) {
                    trackGlass.setBounds(chip.getLeft(), chip.getTop(), chip.getRight(), chip.getBottom());
                    trackGlass.draw(canvas);
                }
                int from = (int) position, to = Math.min(labels.length - 1, from + 1);
                float fraction = position - from;
                View a = labels[from], b = labels[to];
                int l = Math.round(a.getLeft() + (b.getLeft() - a.getLeft()) * fraction);
                int r = Math.round(a.getRight() + (b.getRight() - a.getRight()) * fraction);
                activeGlass.setBounds(l, a.getTop(), r, a.getBottom());
                activeGlass.draw(canvas);
                return;
            }
            pill.setColor(Palette.chip(getContext()));
            for (View chip : labels) canvas.drawRoundRect(chip.getLeft(), chip.getTop(), chip.getRight(),
                    chip.getBottom(), radius, radius, pill);
            pill.setColor(Palette.primary(getContext()));
            int from = (int) position, to = Math.min(labels.length - 1, from + 1);
            float fraction = position - from;
            View a = labels[from], b = labels[to];
            // Draw under the fixed labels using the pager's actual scroll fraction, not a second animator.
            // https://developer.android.com/reference/android/graphics/Canvas#drawRoundRect(float,float,float,float,float,float,android.graphics.Paint)
            canvas.drawRoundRect(a.getLeft() + (b.getLeft() - a.getLeft()) * fraction, a.getTop(),
                    a.getRight() + (b.getRight() - a.getRight()) * fraction, a.getBottom(), radius, radius, pill);
        }
    }
}
