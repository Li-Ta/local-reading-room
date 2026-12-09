package com.rita.pdftool;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.Window;
import android.view.WindowManager;

/** Activity 基类：统一边距与状态栏处理 */
public class BaseActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.init(this);
        applyTheme();
        // 内容延伸到状态栏下方
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    }

    protected void applyTheme() {
        UiPreset preset = Palette.preset(this);
        boolean dark = isDarkNow();
        int theme;
        if (preset.isLiquidGlass()) {
            theme = dark ? R.style.AppTheme_LiquidGlass_Dark : R.style.AppTheme_LiquidGlass;
        } else if (dark) {
            theme = R.style.AppTheme_Dark;
        } else if (preset == UiPreset.STUDIO) {
            theme = R.style.AppTheme_Studio;
        } else if (preset == UiPreset.MIST) {
            theme = R.style.AppTheme_Mist;
        } else {
            theme = R.style.AppTheme;
        }
        setTheme(theme);
        getWindow().setNavigationBarColor(Palette.pageBg(this));
    }

    /**
     * 当前是否该用深色。
     *
     * <p>「夜间模式跟随系统」开启时以系统 uiMode 为准，否则用手动开关。
     * 这是两者的唯一判定入口，避免多处各写一份口径不一致。
     */
    protected boolean isDarkNow() {
        if (Prefs.isAutoNight()) {
            int mode = getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
            return mode == Configuration.UI_MODE_NIGHT_YES;
        }
        return Prefs.isDark();
    }

    /**
     * 系统日夜切换时实时响应。
     *
     * <p>清单里声明了 `uiMode` 属于自行处理的配置变更（不重建 Activity），
     * 所以系统切深浅色时**不会**走 onCreate —— 必须在这里手动 recreate，
     * 否则「夜间模式跟随系统」只是个摆设（设了也不会变）。
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!Prefs.isAutoNight()) return;
        boolean dark = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark != lastAutoNight) {
            lastAutoNight = dark;
            recreate();
        }
    }

    /** 上一次按「跟随系统」判定的结果，用来识别日夜真的翻转了 */
    private boolean lastAutoNight = false;

    @Override
    protected void onResume() {
        super.onResume();
        lastAutoNight = isDarkNow();
    }

    protected int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    protected void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
