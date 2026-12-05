package com.rita.pdftool;

/** 小说专用纯色纸面；枚举名是持久化键，选项可重新排序。 */
enum NovelPaper {
    AUTO("跟随应用", 0, 0, 0, false),
    WARM_WHITE("暖白", 0xFFFBF7EA, 0xFF333A30, 0xFF625B50, false),
    SEPIA("米黄", 0xFFF3E9CF, 0xFF3A3527, 0xFF65543F, false),
    SAGE("浅绿", 0xFFDCE8CE, 0xFF2F3A2C, 0xFF4C5E4F, false),
    MIST("雾灰", 0xFFE2E4DF, 0xFF31352F, 0xFF525E67, false),
    NIGHT("深灰", 0xFF333833, 0xFFD8DCD2, 0xFFAAA8A2, true);

    final String label;
    final int background;
    final int text;
    final int secondary;
    final boolean dark;

    NovelPaper(String label, int background, int text, int secondary, boolean dark) {
        this.label = label;
        this.background = background;
        this.text = text;
        this.secondary = secondary;
        this.dark = dark;
    }

    static NovelPaper fromKey(String key) {
        if (key != null) for (NovelPaper paper : values()) {
            if (paper.name().equals(key)) return paper;
        }
        return AUTO;
    }
}
