package com.rita.pdftool;

import android.content.Context;
import android.content.res.Configuration;

/** Shared preset colors. Paper, image pixels and playback state are not changed here. */
public final class Palette {
    private Palette() { }
    public static UiPreset preset(Context c) { Prefs.init(c); return UiPreset.fromId(Prefs.getUiPreset()); }
    public static boolean isLiquid(Context c) { return c != null && preset(c).isLiquidGlass(); }
    public static boolean dark(Context c) {
        if (c == null) return false;
        Prefs.init(c);
        if (Prefs.isAutoNight()) return (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return Prefs.isDark();
    }
    public static int pageBg(Context c) { return preset(c).background(dark(c)); }
    /** 主壳内容容器底色：纸感预设为不透明 pageBg，液态玻璃模式下透明以透出底层极光光晕。 */
    public static int canvasBg(Context c) { return isLiquid(c) ? 0x00000000 : pageBg(c); }
    public static int cardBg(Context c) { return preset(c).card(dark(c)); }
    public static int surface(Context c) { return preset(c).surface(dark(c)); }
    public static int chip(Context c) { return preset(c).chip(dark(c)); }
    public static int navigation(Context c) { return preset(c).navigation(dark(c)); }
    public static int rowBg(Context c) { return cardBg(c); }
    public static int selRowBg(Context c) { return tint(c); }
    public static int divider(Context c) { return preset(c).divider(dark(c)); }
    public static int textMain(Context c) { return preset(c).text(dark(c)); }
    public static int textSub(Context c) { return preset(c).secondary(dark(c)); }
    public static int tint(Context c) { return preset(c).tint(dark(c)); }
    public static int primary(Context c) { return preset(c).primary(dark(c)); }
    public static int accent(Context c) { return preset(c).strong(dark(c)); }
    public static int press(Context c) {
        if (isLiquid(c)) {
            int p = preset(c).primary(dark(c));
            return (dark(c) ? 0x36000000 : 0x1E000000) | (p & 0x00FFFFFF);
        }
        return dark(c) ? 0x22FFFFFF : 0x14000000;
    }
    public static int thumbBg(Context c) { return tint(c); }
    public static int iconPlaceholder(Context c) { return textSub(c); }
    public static int onPrimary(Context c) { return preset(c).onPrimary(dark(c)); }
    public static int badgeBg(Context c) { return 0xFFB03A28; }
    public static int radius(Context c) { return isLiquid(c) ? 22 : 18; }
    public static int controlRadius(Context c) { return isLiquid(c) ? 16 : 12; }

    private static final int[] MEDIA_BACKGROUND = {0xfff0ddd2, 0xffdde7ce, 0xffefe3c8, 0xffd8e2e4};
    private static final int[] MEDIA_TEXT = {0xff9a5b3c, 0xff55704e, 0xff8a6a2f, 0xff49696e};
    private static final int[] NIGHT_MEDIA_BACKGROUND = {0xff3d2f28, 0xff2f3d2b, 0xff3a3222, 0xff28373a};
    private static final int[] NIGHT_MEDIA_TEXT = {0xffd8a582, 0xffa9c79b, 0xffd9be7e, 0xff9cc0c6};
    static int mediaBackground(Context c, int kind) { return (dark(c) ? NIGHT_MEDIA_BACKGROUND : MEDIA_BACKGROUND)[kind]; }
    static int mediaText(Context c, int kind) { return (dark(c) ? NIGHT_MEDIA_TEXT : MEDIA_TEXT)[kind]; }
}
