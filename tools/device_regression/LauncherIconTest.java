package com.rita.pdftool;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import java.io.File;
import java.io.FileOutputStream;

/** Read installed public icon resources under the shell UID; never opens app-private data. */
public final class LauncherIconTest {
    private static int checks;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    private static Bitmap render(Drawable icon, int size) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, size, size);
        icon.draw(new Canvas(bitmap));
        return bitmap;
    }
    private static void write(Bitmap bitmap, File file) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out), "write " + file.getName());
        }
        bitmap.recycle();
    }
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object system = activityThread.getMethod("systemMain").invoke(null);
        Context context = (Context) activityThread.getMethod("getSystemContext").invoke(system);
        ApplicationInfo app = context.getPackageManager().getApplicationInfo("com.rita.pdftool", 0);
        Drawable loaded = app.loadIcon(context.getPackageManager());
        check(loaded instanceof AdaptiveIconDrawable, "installed adaptive icon resolves");
        AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) loaded;
        Bitmap icon = render(adaptive, 512);
        check((icon.getPixel(256, 42) & 0xffffff) == 0xF4EFE3, "warm paper background");
        check(Color.alpha(icon.getPixel(0, 0)) == 0, "system mask has transparent corner");
        write(icon, new File(args[0], "android-icon.png"));
        Drawable foreground = adaptive.getForeground().mutate();
        Bitmap layer = render(foreground, 432); // 4 pixels per vector dp.
        check(Color.alpha(layer.getPixel(51*4,51*4)) == 0, "left window pane is transparent");
        check(Color.alpha(layer.getPixel(60*4,49*4)) == 0, "right window pane is transparent");
        check((layer.getPixel(56*4,50*4) & 0xffffff) == 0x326653, "pine-green cover and window divider");
        check((layer.getPixel(36*4,57*4) & 0xffffff) == 0x1F493D, "deep green binding");
        check((layer.getPixel(51*4,72*4) & 0xffffff) == 0xE9DFC3, "cream page block");
        check((layer.getPixel(65*4,75*4) & 0xffffff) == 0xDE9A65, "copper ribbon");
        layer.recycle();
        if (Build.VERSION.SDK_INT >= 33) {
            Drawable monochrome = adaptive.getMonochrome();
            check(monochrome != null, "Android 13+ monochrome layer resolves");
            Bitmap alpha = render(monochrome,432);
            check(Color.alpha(alpha.getPixel(51*4,51*4)) == 0
                    && Color.alpha(alpha.getPixel(60*4,49*4)) == 0, "themed icon preserves both window panes");
            check(Color.alpha(alpha.getPixel(56*4,50*4)) == 255, "themed window divider is opaque");
            check(Color.alpha(alpha.getPixel(65*4,75*4)) == 255
                    && Color.alpha(alpha.getPixel(66*4,78*4)) == 0, "themed ribbon preserves its notch");
            alpha.recycle();
            Bitmap themed = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(themed);
            canvas.clipPath(adaptive.getIconMask());
            canvas.drawColor(0xFFDAE8DC);
            monochrome = monochrome.mutate();
            monochrome.setColorFilter(new PorterDuffColorFilter(0xFF254B3E,PorterDuff.Mode.SRC_IN));
            // AdaptiveIconDrawable expands each 108dp layer around the 72dp viewport.
            monochrome.setBounds(-128,-128,640,640);
            monochrome.draw(canvas);
            write(themed,new File(args[0],"android-themed.png"));
        }
        System.out.println("LAUNCHER ICON COMPLETE: " + checks + " checks");
    }
}
