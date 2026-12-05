package com.rita.pdftool;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;

/** System typefaces shared by the font preview and the novel body renderer. */
final class NovelTypography {
    private NovelTypography() { }

    enum Family {
        SERIF("衬线", "serif"), SANS("无衬线", "sans-serif"), MONO("等宽", "monospace"), CUSTOM("自选字体", "serif");

        final String label;
        final String systemName;
        Family(String label, String systemName) {
            this.label = label;
            this.systemName = systemName;
        }

        static Family fromKey(String key) {
            for (Family family : values()) if (family.name().equals(key)) return family;
            return SERIF;
        }
    }

    enum Weight {
        LIGHT("细体", 300), REGULAR("常规", 400), BOLD("粗体", 700);

        final String label;
        final int value;
        Weight(String label, int value) {
            this.label = label;
            this.value = value;
        }

        static Weight fromKey(String key) {
            for (Weight weight : values()) if (weight.name().equals(key)) return weight;
            return REGULAR;
        }

        Weight forApi(int api) {
            return api < 28 && this == LIGHT ? REGULAR : this;
        }
    }

    private static java.io.File cachedFile;
    private static Typeface cachedFont;

    static java.io.File fontFile(android.content.Context context, String key) {
        if (key == null || !key.matches("[0-9a-f]{64}")) return null;
        return new java.io.File(new java.io.File(context.getFilesDir(), "novel-fonts"), key + ".font");
    }

    static Typeface load(java.io.File file) throws java.io.IOException {
        // https://developer.android.com/reference/android/graphics/Typeface#createFromFile(java.io.File)
        try {
            if (Build.VERSION.SDK_INT >= 29) { // api-guard: 29
                android.graphics.fonts.Font font = new android.graphics.fonts.Font.Builder(file).build();
                android.graphics.fonts.FontFamily family = new android.graphics.fonts.FontFamily.Builder(font).build();
                return new Typeface.CustomFallbackBuilder(family).setSystemFallback("serif").build();
            }
            return Typeface.createFromFile(file);
        } catch (RuntimeException e) { throw new java.io.IOException("无法读取此字体", e); }
    }

    static void apply(Paint paint, Family family, Weight weight, java.io.File file) {
        Typeface regular = null;
        if (family == Family.CUSTOM && file != null) {
            if (!file.equals(cachedFile)) {
                try { cachedFont = load(file); } catch (java.io.IOException e) { cachedFont = null; }
                cachedFile = file;
            }
            regular = cachedFont;
        }
        if (regular == null) regular = Typeface.create(family.systemName, Typeface.NORMAL);
        // Numeric font weights require Android 9. Keep normal/bold on API 24–27.
        // https://developer.android.com/reference/android/graphics/Typeface#create(android.graphics.Typeface,int,boolean)
        boolean bold = weight == Weight.BOLD;
        Typeface face = regular;
        if (weight != Weight.REGULAR) {
            if (Build.VERSION.SDK_INT >= 28) {
                face = Typeface.create(regular, weight.value, false);
            } else if (bold) {
                face = Typeface.create(regular, Typeface.BOLD);
            }
        }
        paint.setTypeface(face);
        // Some font families do not have a bold face. Clear this flag on every change.
        // https://developer.android.com/reference/android/graphics/Paint#setFakeBoldText(boolean)
        paint.setFakeBoldText(bold && !face.isBold());
    }
}
