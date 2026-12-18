package com.rita.pdftool;

/**
 * 界面外观预设（4 套纸感经典 + 5 套液态玻璃搭配）。
 *
 * <p>原有四套纸感预设 ID 与色值保持不变；五套液态玻璃各自拥有独立的浅色、深色
 * 与三色极光光晕参数，夜间模式独立于当前预设。
 */
public enum UiPreset {
    STUDIO("studio", "雾白工作室", "雾白底 · 松绿点缀", false,
            new Colors(0xffe9ece8, 0xfff6f7f3, 0xffe4e7e1, 0xff2f332e, 0xff616a60,
                    0xffd8dcd2, 0xff5f7263, 0xff40543f, 0xffdee6da, 0xffe6e9e2, 0xff75856f, 0xffa7b39c),
            null, null),
    FOREST("forest", "林间留白", "留白底 · 鼠尾草绿", false,
            new Colors(0xfff1efe3, 0xfffcfbf2, 0xffedead9, 0xff2e352d, 0xff666c5f,
                    0xffe2dcc6, 0xff5c7a57, 0xff3e5a3c, 0xffe2ebd2, 0xffeae6d2, 0xff7a9271, 0xffb3c49e),
            null, null),
    GROVE("grove", "林间工作室", "暖纸底 · 默认预设", false,
            new Colors(0xfff2efe3, 0xfffbf9ef, 0xffefead8, 0xff2e352d, 0xff666c5f,
                    0xffe3dcc6, 0xff5c7a57, 0xff3e5a3c, 0xffdee8d1, 0xffe9e4cf, 0xff7a9271, 0xffa9bc97),
            null, null),
    MIST("mist", "青雾清单", "青灰雾面 · 深青点缀", false,
            new Colors(0xffdfe6e3, 0xffeff3f1, 0xffdce4e0, 0xff2b3331, 0xff596864,
                    0xffcbd6d1, 0xff4e6e6a, 0xff315049, 0xffcbddd8, 0xffd3ded9, 0xff5e7f7a, 0xff93afa8),
            null, null),

    // ---------- 5 套高颜值液态玻璃搭配 ----------
    LIQUID_GLASS("liquid_glass", "冰川清透", "极简水晶 · 冰湖蔚蓝", true,
            new Colors(0xffebf2fa, 0xfff8fbff, 0xffdde8f6, 0xff0e1b2a, 0xff42546b,
                    0xffc5d5e8, 0xff1565d8, 0xff0b4db0, 0xffdcebff, 0xffe1ebf8, 0xff4c8ff0, 0xff7ec4f8),
            new Colors(0xff08101c, 0xff111c2e, 0xff18263d, 0xfff2f7ff, 0xff9eb4d0,
                    0xff243652, 0xff66b3ff, 0xff98ceff, 0xff162e4e, 0xff182840, 0xff235291, 0xff4382c7),
            new Aurora(0x7056b4ff, 0x549a7cff, 0x585ce0e8, 0x4e2278ff, 0x406846ff, 0x3c1abed4, 0xff061529)),
    LIQUID_ROSE("liquid_rose", "晨露桃金", "珍珠霞粉 · 香槟杏金", true,
            new Colors(0xfffaf0f2, 0xfffffafb, 0xfff2e2e6, 0xff2a141b, 0xff6b4852,
                    0xffe6cfd6, 0xffc43b62, 0xff9e2549, 0xfffce0e8, 0xfff5e4e9, 0xffe36d8d, 0xfff5a992),
            new Colors(0xff160b11, 0xff23131c, 0xff2e1a25, 0xfffff2f5, 0xffcba6b3,
                    0xff442636, 0xffff88aa, 0xffffb2c8, 0xff401d2e, 0xff331927, 0xff8c304e, 0xffc2646d),
            new Aurora(0x6eff88ad, 0x62ffb87c, 0x50cea0ff, 0x4ad43b74, 0x3cd97a42, 0x3a8844cc, 0xff260914)),
    LIQUID_AURORA("liquid_aurora", "极光翡翠", "北欧琉璃 · 冰川湖青", true,
            new Colors(0xffeaf5f1, 0xfff7fcfa, 0xffd9ebe5, 0xff0e241e, 0xff3d5e55,
                    0xffc0dbd2, 0xff0b7a68, 0xff075d4f, 0xffd3f0e9, 0xffdcf0ea, 0xff2ea892, 0xff66c9b8),
            new Colors(0xff071411, 0xff10221d, 0xff172e28, 0xffeefaf6, 0xff98bfb4,
                    0xff23423a, 0xff5ad8bc, 0xff8eead6, 0xff143830, 0xff162f29, 0xff1b6e5e, 0xff389c8b),
            new Aurora(0x6a44d6b2, 0x5e58b8f5, 0x4c9ee888, 0x4c14b88e, 0x401e8cd6, 0x3458c466, 0xff051c17)),
    LIQUID_LAVENDER("liquid_lavender", "暮光薰衣草", "梦幻紫晶 · 虹彩流光", true,
            new Colors(0xfff1eef9, 0xfffaf9ff, 0xffe4def5, 0xff1d1530, 0xff564b73,
                    0xffd3c9eb, 0xff6941c6, 0xff512da8, 0xffe7deff, 0xffe9e3f8, 0xff8a65e8, 0xffb98cf5),
            new Colors(0xff0e0b1a, 0xff19132b, 0xff231b3b, 0xfff5f2ff, 0xffb3a6d6,
                    0xff342a54, 0xffb692ff, 0xffd0b8ff, 0xff2d2052, 0xff241b40, 0xff5733a8, 0xff895ed4),
            new Aurora(0x6e9e7aff, 0x5c66b2ff, 0x56f294d4, 0x507d46ff, 0x40347bff, 0x3cd45aa8, 0xff160b2e)),
    LIQUID_AMBER("liquid_amber", "黑曜鎏金", "暖玉琉璃 · 琥珀古铜", true,
            new Colors(0xfff8f2e8, 0xfffffcf6, 0xffeee4d3, 0xff261b0e, 0xff66513a,
                    0xffe0d1b8, 0xffa85e0b, 0xff864804, 0xfffaebce, 0xfff3e8d4, 0xffd4923a, 0xffe8bc6b),
            new Colors(0xff141009, 0xff211a10, 0xff2c2316, 0xfffff7eb, 0xffcbb99e,
                    0xff423421, 0xfff5b85b, 0xffffd38c, 0xff3e2d16, 0xff302414, 0xff8c5b1c, 0xffbd883c),
            new Aurora(0x6af5b85b, 0x5affa070, 0x56ffe28a, 0x4ad48a28, 0x3cb85224, 0x38e6b44c, 0xff241604));

    private static final Colors NIGHT = new Colors(0xff1d211d, 0xff262b25, 0xff2e332d, 0xffdce1d2, 0xff98a08e,
            0xff383d35, 0xff9dbe93, 0xffc2dcb8, 0xff33402f, 0xff31382f, 0xff4c5f49, 0xff647a5e);

    public final String id, title;
    private final String description;
    private final boolean liquid;
    private final Colors light;
    private final Colors night;
    private final Aurora aurora;

    UiPreset(String id, String title, String description, boolean liquid,
             Colors light, Colors night, Aurora aurora) {
        this.id = id;
        this.title = title;
        this.description = description;
        this.liquid = liquid;
        this.light = light;
        this.night = night;
        this.aurora = aurora;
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

    private static final class Aurora {
        final int lightOrb1, lightOrb2, lightOrb3;
        final int darkOrb1, darkOrb2, darkOrb3;
        final int darkOnPrimary;

        Aurora(int l1, int l2, int l3, int d1, int d2, int d3, int darkOnPrimary) {
            this.lightOrb1 = l1;
            this.lightOrb2 = l2;
            this.lightOrb3 = l3;
            this.darkOrb1 = d1;
            this.darkOrb2 = d2;
            this.darkOrb3 = d3;
            this.darkOnPrimary = darkOnPrimary;
        }
    }

    public static UiPreset fromId(String id) {
        for (UiPreset p : values()) if (p.id.equals(id)) return p;
        return GROVE;
    }

    public String description() { return description; }
    public boolean isLiquidGlass() { return liquid; }
    private Colors colors(boolean dark) { return dark ? (night != null ? night : NIGHT) : light; }
    public int background(boolean dark) { return colors(dark).background; }
    public int card(boolean dark) { return colors(dark).card; }
    /** 弹窗默认完全遮住后面的字。只在系统已模糊背景时，让玻璃透出少量环境色。 */
    int[] dialogColors(boolean dark, boolean blurred) {
        int top = dark ? surface(true) : card(false);
        int bottom = dark ? card(true) : background(false);
        if (liquid && blurred) {
            top = (top & 0x00ffffff) | (dark ? 0xf8000000 : 0xf6000000);
            bottom = (bottom & 0x00ffffff) | (dark ? 0xf4000000 : 0xf0000000);
        }
        return new int[]{top, bottom};
    }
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
    public int navigation(boolean dark) {
        if (liquid) return colors(dark).card;
        return dark ? 0xff222622 : light.card;
    }
    public int onPrimary(boolean dark) {
        if (liquid && aurora != null) return dark ? aurora.darkOnPrimary : 0xffffffff;
        return dark ? 0xff1e241c : 0xfffdfcf3;
    }

    /** 液态玻璃专属三色环境极光光球（仅液态预设返回有效 ARGB）。 */
    public int orb1(boolean dark) {
        if (aurora == null) return dark ? 0x20647a5e : 0x49b7c9a2;
        return dark ? aurora.darkOrb1 : aurora.lightOrb1;
    }
    public int orb2(boolean dark) {
        if (aurora == null) return dark ? 0x146c6749 : 0x43e4d3a8;
        return dark ? aurora.darkOrb2 : aurora.lightOrb2;
    }
    public int orb3(boolean dark) {
        if (aurora == null) return 0;
        return dark ? aurora.darkOrb3 : aurora.lightOrb3;
    }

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
