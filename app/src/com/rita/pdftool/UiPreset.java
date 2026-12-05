package com.rita.pdftool;

/** The four palettes use stable preference IDs. Night mode is independent of the selected palette. */
public enum UiPreset {
    STUDIO("studio", "雾白工作室", "雾白底 · 松绿点缀",
            new Colors(0xffe9ece8, 0xfff6f7f3, 0xffe4e7e1, 0xff2f332e, 0xff616a60,
                    0xffd8dcd2, 0xff5f7263, 0xff40543f, 0xffdee6da, 0xffe6e9e2, 0xff75856f, 0xffa7b39c)),
    FOREST("forest", "林间留白", "留白底 · 鼠尾草绿",
            new Colors(0xfff1efe3, 0xfffcfbf2, 0xffedead9, 0xff2e352d, 0xff666c5f,
                    0xffe2dcc6, 0xff5c7a57, 0xff3e5a3c, 0xffe2ebd2, 0xffeae6d2, 0xff7a9271, 0xffb3c49e)),
    GROVE("grove", "林间工作室", "暖纸底 · 默认预设",
            new Colors(0xfff2efe3, 0xfffbf9ef, 0xffefead8, 0xff2e352d, 0xff666c5f,
                    0xffe3dcc6, 0xff5c7a57, 0xff3e5a3c, 0xffdee8d1, 0xffe9e4cf, 0xff7a9271, 0xffa9bc97)),
    MIST("mist", "青雾清单", "青灰雾面 · 深青点缀",
            new Colors(0xffdfe6e3, 0xffeff3f1, 0xffdce4e0, 0xff2b3331, 0xff596864,
                    0xffcbd6d1, 0xff4e6e6a, 0xff315049, 0xffcbddd8, 0xffd3ded9, 0xff5e7f7a, 0xff93afa8));

    private static final Colors NIGHT = new Colors(0xff1d211d, 0xff262b25, 0xff2e332d, 0xffdce1d2, 0xff98a08e,
            0xff383d35, 0xff9dbe93, 0xffc2dcb8, 0xff33402f, 0xff31382f, 0xff4c5f49, 0xff647a5e);
    public final String id, title;
    private final String description;
    private final Colors light;

    UiPreset(String id, String title, String description, Colors light) {
        this.id = id;
        this.title = title;
        this.description = description;
        this.light = light;
    }

    private static final class Colors {
        final int background, card, surface, text, secondary, divider;
        final int primary, strong, tint, chip, coverStart, coverEnd;

        Colors(int background, int card, int surface, int text, int secondary, int divider,
                int primary, int strong, int tint, int chip, int coverStart, int coverEnd) {
            this.background = background;
            this.card = card;
            this.surface = surface;
            this.text = text;
            this.secondary = secondary;
            this.divider = divider;
            this.primary = primary;
            this.strong = strong;
            this.tint = tint;
            this.chip = chip;
            this.coverStart = coverStart;
            this.coverEnd = coverEnd;
        }
    }

    public static UiPreset fromId(String id) {
        for (UiPreset p : values()) if (p.id.equals(id)) return p;
        return GROVE;
    }

    public String description() { return description; }
    private Colors colors(boolean dark) { return dark ? NIGHT : light; }
    public int background(boolean dark) { return colors(dark).background; }
    public int card(boolean dark) { return colors(dark).card; }
    public int surface(boolean dark) { return colors(dark).surface; }
    public int primary(boolean dark) { return colors(dark).primary; }
    public int strong(boolean dark) { return colors(dark).strong; }
    public int text(boolean dark) { return colors(dark).text; }
    public int secondary(boolean dark) { return colors(dark).secondary; }
    public int divider(boolean dark) { return colors(dark).divider; }
    public int tint(boolean dark) { return colors(dark).tint; }
    public int chip(boolean dark) { return colors(dark).chip; }
    public int coverStart(boolean dark) { return colors(dark).coverStart; }
    public int coverEnd(boolean dark) { return colors(dark).coverEnd; }
    public int navigation(boolean dark) { return dark ? 0xff222622 : light.card; }
    public int onPrimary(boolean dark) { return dark ? 0xff1e241c : 0xfffdfcf3; }

    /** Stable logical routes keep older saved pages and the three shortcuts accessible. */
    public String normalizeRoute(String route) {
        if (route == null) return "home";
        switch (route) {
            case "pdf": case "manga": case "novel": case "video":
            case "favorites": case "files": case "library": case "settings":
                return route;
            default:
                return "home";
        }
    }
}
