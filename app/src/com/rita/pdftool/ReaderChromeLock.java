package com.rita.pdftool;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.Toast;

/** Per-reader session lock. It only controls chrome, never the document's touch handling. */
final class ReaderChromeLock {
    private static final String STATE_LOCKED = "reader_chrome_locked";
    private final ImageButton unlock;
    private final Runnable onLockChanged;
    private boolean locked;

    ReaderChromeLock(FrameLayout root, Bundle state, Runnable onLockChanged) {
        this(root, state, 0, onLockChanged);
    }

    ReaderChromeLock(FrameLayout root, Bundle state, int footerClearance, Runnable onLockChanged) {
        this.onLockChanged = onLockChanged;
        locked = state != null && state.getBoolean(STATE_LOCKED);
        Context context = root.getContext();
        int size = Ui.dp(context, 48);
        int gap = Ui.dp(context, 12);
        unlock = new ImageButton(context);
        unlock.setContentDescription("解锁阅读界面");
        unlock.setImageResource(R.drawable.reader_lock);
        unlock.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        unlock.setPadding(0, 0, 0, 0);
        unlock.setBackground(new android.graphics.drawable.InsetDrawable(
                Ui.touch(context, 0xc9232920, 0x4dffffff, 22), Ui.dp(context, 4)));
        unlock.setColorFilter(0xfff2efdf);
        unlock.setElevation(Ui.dp(context, 8));
        unlock.setFocusable(true);
        unlock.setOnClickListener(v -> {
            locked = false;
            updateButton();
            this.onLockChanged.run();
        });
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(size, size,
                Gravity.END | Gravity.BOTTOM);
        position.setMarginEnd(gap);
        int bottomGap = gap + footerClearance;
        position.bottomMargin = bottomGap;
        // Keep the escape control out of the system back/home gesture regions.
        // https://developer.android.com/develop/ui/views/layout/edge-to-edge#system-gesture-insets
        unlock.setOnApplyWindowInsetsListener((view, insets) -> {
            int end = 0;
            int bottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {   // api-guard: 30
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemGestures()
                        | WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
                end = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? safe.left : safe.right;
                bottom = safe.bottom;
            }
            if (position.getMarginEnd() != gap + end || position.bottomMargin != bottomGap + bottom) {
                position.setMarginEnd(gap + end);
                position.bottomMargin = bottomGap + bottom;
                view.setLayoutParams(position);
            }
            return insets;
        });
        root.addView(unlock, position);
        updateButton();
    }

    boolean isLocked() { return locked; }

    void lock() {
        if (locked) return;
        locked = true;
        updateButton();
        onLockChanged.run();
        Toast.makeText(unlock.getContext(), "阅读界面已锁定，点右下角小锁解锁", Toast.LENGTH_SHORT).show();
    }

    void save(Bundle state) {
        // https://developer.android.com/reference/android/app/Activity#onSaveInstanceState(android.os.Bundle)
        state.putBoolean(STATE_LOCKED, locked);
    }

    private void updateButton() {
        unlock.setVisibility(locked ? View.VISIBLE : View.GONE);
        if (locked) unlock.requestApplyInsets();
    }
}
