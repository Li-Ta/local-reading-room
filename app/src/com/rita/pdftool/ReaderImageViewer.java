package com.rita.pdftool;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Supplier;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.*;

/** Dedicated image gestures: the reading page beneath this window never receives them. */
final class ReaderImageViewer {
    private ReaderImageViewer() { }
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final java.util.concurrent.Executor DECODE = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "image-viewer-decode");
        t.setDaemon(true);
        return t;
    });
    private static float cachedBadgeDensity = -1f;
    private static float cachedGifBadgeWidth;
    private static float cachedWebpBadgeWidth;

    static void drawBadge(Canvas canvas, Paint paint, float x, float y, float density) {
        drawBadge(canvas, paint, x, y, density, "GIF");
    }

    static void drawBadge(Canvas canvas, Paint paint, float x, float y, float density, String label) {
        if (label == null || label.isEmpty()) return;
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(11f * density);
        float pad = 5f * density;
        if (density != cachedBadgeDensity) {
            cachedBadgeDensity = density;
            cachedGifBadgeWidth = paint.measureText("GIF") + 2f * pad;
            cachedWebpBadgeWidth = paint.measureText("WEBP") + 2f * pad;
        }
        float width;
        if ("GIF".equals(label)) width = cachedGifBadgeWidth;
        else if ("WEBP".equals(label)) width = cachedWebpBadgeWidth;
        else width = paint.measureText(label) + 2f * pad;
        paint.setColor(0xCC211B16);
        canvas.drawRoundRect(x, y, x + width, y + 19f * density, pad, pad, paint);
        paint.setColor(Color.WHITE);
        canvas.drawText(label, x + pad, y + 13.5f * density, paint);
    }

    static boolean isGif(byte[] data) {
        return ImageHeaderProbe.isGif(data);
    }

    static boolean isAnimatedWebp(byte[] data) {
        return ImageHeaderProbe.isAnimatedWebp(data);
    }

    static boolean isAnimated(byte[] data) {
        return ImageHeaderProbe.isAnimated(data);
    }

    static void decodeAsync(Runnable task) {
        if (task != null) DECODE.execute(task);
    }

    static byte[] readLimited(InputStream input, long length) throws IOException {
        if (length > MAX_BYTES) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (out.size() > MAX_BYTES - count) return null;
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    static void show(Activity activity, byte[] bytes) { show(activity, null, () -> bytes, null); }

    static void show(Activity activity, Supplier<byte[]> bytes) { show(activity, null, bytes, null); }

    static void show(Activity activity, String suggestedName, Supplier<byte[]> bytes) {
        show(activity, suggestedName, bytes, null);
    }

    static void show(Activity activity, String suggestedName, Supplier<byte[]> bytes, Runnable onDismiss) {
        Dialog dialog = new Dialog(activity, R.style.AppViewer_Image);
        FrameLayout frame = new FrameLayout(activity);
        ZoomImage image = new ZoomImage(activity);
        frame.addView(image, new FrameLayout.LayoutParams(-1, -1));
        TextView status = Ui.text(activity, "正在加载大图…", 15, Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setBackground(AppDialogs.frost(activity, true, 16));
        int pad = Ui.dp(activity, 12);
        status.setPadding(pad, pad, pad, pad);
        frame.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(AppDialogs.frost(activity, true, 22));
        Button togglePlay = new Button(activity);
        togglePlay.setText("暂停");
        togglePlay.setVisibility(View.GONE);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(-2, -2);
        playLp.rightMargin = Ui.dp(activity, 8);
        bar.addView(togglePlay, playLp);

        Button save = new Button(activity);
        save.setText("保存到手机");
        save.setEnabled(false);
        save.setVisibility(View.GONE);
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-2, -2);
        saveLp.rightMargin = Ui.dp(activity, 8);
        bar.addView(save, saveLp);

        Button close = new Button(activity);
        close.setText("关闭大图");
        for (Button key : new Button[]{togglePlay, save, close}) {
            key.setTextColor(Palette.preset(activity).text(true));
            key.setBackground(Ui.touch(activity, Color.TRANSPARENT, 0x30ffffff, 22));
            key.setPadding(pad, 0, pad, 0);
            key.setMinHeight(Ui.dp(activity, 48));
        }
        bar.addView(close, new LinearLayout.LayoutParams(-2, -2));

        FrameLayout.LayoutParams button = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        button.topMargin = Ui.dp(activity, 8);
        button.rightMargin = Ui.dp(activity, 8);
        frame.addView(bar, button);
        close.setOnClickListener(v -> dialog.dismiss());

        TextView metaPill = Ui.text(activity, "", 12, Color.WHITE);
        metaPill.setBackground(AppDialogs.frost(activity, true, 16));
        metaPill.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 6), Ui.dp(activity, 12), Ui.dp(activity, 6));
        metaPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams metaLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        metaLp.bottomMargin = Ui.dp(activity, 16);
        frame.addView(metaPill, metaLp);

        final boolean[] chromeVisible = {true};
        final String[] baseMeta = {""};
        image.setOnSingleTap(() -> {
            chromeVisible[0] = !chromeVisible[0];
            int vis = chromeVisible[0] ? View.VISIBLE : View.GONE;
            bar.setVisibility(vis);
            metaPill.setVisibility(chromeVisible[0] && !baseMeta[0].isEmpty() ? View.VISIBLE : View.GONE);
        });
        image.setOnZoomChanged(z -> {
            if (baseMeta[0].isEmpty()) return;
            String text = z > 1.02f
                    ? baseMeta[0] + " · " + String.format(java.util.Locale.US, "%.1f×", z)
                    : baseMeta[0];
            metaPill.setText(text);
        });
        togglePlay.setOnClickListener(v -> {
            boolean paused = image.togglePaused();
            togglePlay.setText(paused ? "播放" : "暂停");
        });

        final byte[][] loadedBytes = {null};
        final boolean[] saving = {false};
        save.setOnClickListener(v -> {
            byte[] raw = loadedBytes[0];
            if (raw == null || raw.length == 0 || saving[0]) return;
            saving[0] = true;
            save.setEnabled(false);
            save.setText("保存中…");
            Context app = activity.getApplicationContext();
            DECODE.execute(() -> {
                ImageExport.Result res = ImageExport.saveToGallery(app, suggestedName, raw);
                activity.runOnUiThread(() -> {
                    saving[0] = false;
                    if (!activity.isDestroyed()) {
                        Toast.makeText(activity, res.message, Toast.LENGTH_SHORT).show();
                        if (dialog.isShowing()) {
                            save.setEnabled(true);
                            save.setText(res.ok ? "已保存" : "保存到手机");
                        }
                    }
                });
            });
        });

        dialog.setContentView(frame);
        AppDialogs.styleViewer(dialog.getWindow(), activity, true);
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        dialog.setOnDismissListener(d -> {
            image.setImage(null);
            if (onDismiss != null) onDismiss.run();
        });
        DECODE.execute(() -> {
            if (activity.isDestroyed()) return;
            byte[] raw = null;
            Drawable decoded = null;
            try {
                raw = bytes.get();
                decoded = decode(activity, raw);
            } catch (RuntimeException | OutOfMemoryError ignored) { }
            final byte[] finalRaw = raw;
            final Drawable result = decoded;
            final String metaText = buildMetaText(finalRaw, result);
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || activity.isDestroyed()) return;
                if (result == null) status.setText("这张图片无法显示");
                else {
                    loadedBytes[0] = finalRaw;
                    status.setVisibility(View.GONE);
                    image.setImage(result);
                    if (result instanceof Animatable) {
                        togglePlay.setText("暂停");
                        togglePlay.setVisibility(View.VISIBLE);
                    }
                    if (metaText != null && !metaText.isEmpty()) {
                        baseMeta[0] = metaText;
                        metaPill.setText(metaText);
                        if (chromeVisible[0]) metaPill.setVisibility(View.VISIBLE);
                    }
                    if (finalRaw != null && finalRaw.length > 0) {
                        save.setVisibility(View.VISIBLE);
                        save.setEnabled(true);
                    }
                }
            });
        });
    }

    /** 解码 GIF / 动图 WebP 为系统可播放 Drawable（Android 9+）；不支持或失败返回 null。 */
    static Drawable decodeAnimatedDrawable(byte[] bytes, int maxEdge) {
        if (bytes == null || bytes.length > MAX_BYTES || !isAnimated(bytes) || Build.VERSION.SDK_INT < 28) {
            return null;
        }
        final int cap = Math.max(256, maxEdge);
        try {
            // api-guard: 28 — https://developer.android.com/reference/android/graphics/ImageDecoder
            return android.graphics.ImageDecoder.decodeDrawable(
                    android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)),
                    (decoder, info, source) -> {
                        int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                        if (Math.max(width, height) > cap) {
                            double scale = (double) cap / Math.max(width, height);
                            decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
                        }
                    });
        } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
            return null;
        }
    }

    private static String buildMetaText(byte[] raw, Drawable decoded) {
        if (raw == null || raw.length == 0 || decoded == null) return "";
        byte anim = ImageHeaderProbe.detectAnimated(raw);
        String fmt;
        if (anim == ImageHeaderProbe.ANIM_WEBP) fmt = "WEBP 动图";
        else if (anim == ImageHeaderProbe.ANIM_GIF) fmt = "GIF 动图";
        else {
            String ext = ImageExport.detectFormat(raw).ext;
            if (".png".equals(ext)) fmt = "PNG";
            else if (".webp".equals(ext)) fmt = "WEBP";
            else if (".bmp".equals(ext)) fmt = "BMP";
            else if (".gif".equals(ext)) fmt = "GIF";
            else fmt = "JPEG";
        }
        ImageHeaderProbe.Info info = ImageHeaderProbe.probe(new java.io.ByteArrayInputStream(raw));
        int w = info != null ? info.width : decoded.getIntrinsicWidth();
        int h = info != null ? info.height : decoded.getIntrinsicHeight();
        String sizeStr = raw.length >= 1024 * 1024
                ? String.format(java.util.Locale.US, "%.2f MB", raw.length / (1024.0 * 1024.0))
                : String.format(java.util.Locale.US, "%.0f KB", Math.max(1.0, raw.length / 1024.0));
        if (w > 0 && h > 0) return fmt + " · " + w + "×" + h + " · " + sizeStr;
        return fmt + " · " + sizeStr;
    }

    private static Drawable decode(Context context, byte[] bytes) {
        if (bytes == null || bytes.length > MAX_BYTES) return null;
        Drawable animated = decodeAnimatedDrawable(bytes, 1600);
        if (animated != null) return animated;
        Bitmap bitmap = ThumbLoader.decodeEpubImage(bytes, 4096);
        return bitmap == null ? null : new BitmapDrawable(context.getResources(), bitmap);
    }

    private static final class ZoomImage extends View {
        private Drawable image;
        private final ScaleGestureDetector pinch;
        private final GestureDetector gestures;
        private float zoom = 1f, x, y;
        private boolean userPaused = false;
        private Runnable onSingleTap;
        private java.util.function.Consumer<Float> onZoomChanged;
        ZoomImage(Context context) {
            super(context);
            setContentDescription("图片预览，轻点隐藏或显示按钮，双指缩放，双击放大或还原");
            // https://developer.android.com/reference/android/view/ScaleGestureDetector
            pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    scale(zoom * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                    return true;
                }
            });
            gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (onSingleTap != null) onSingleTap.run();
                    return true;
                }
                @Override public boolean onDoubleTap(MotionEvent e) {
                    scale(zoom > 1f ? 1f : 2.5f, e.getX(), e.getY()); return true;
                }
                @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                    if (!pinch.isInProgress() && b.getPointerCount() == 1) { x -= dx; y -= dy; clamp(); invalidate(); }
                    return true;
                }
            });
        }
        void setOnSingleTap(Runnable r) { onSingleTap = r; }
        void setOnZoomChanged(java.util.function.Consumer<Float> c) { onZoomChanged = c; }
        boolean togglePaused() {
            if (!(image instanceof Animatable)) return false;
            userPaused = !userPaused;
            updateAnimation();
            return userPaused;
        }
        private void scale(float next, float fx, float fy) {
            next = Math.max(1f, Math.min(6f, next));
            float ratio = next / zoom;
            x = fx - getWidth() / 2f - (fx - getWidth() / 2f - x) * ratio;
            y = fy - getHeight() / 2f - (fy - getHeight() / 2f - y) * ratio;
            zoom = next; clamp(); invalidate();
            if (onZoomChanged != null) onZoomChanged.accept(zoom);
        }
        void setImage(Drawable next) {
            if (image != null) {
                if (image instanceof Animatable) ((Animatable) image).stop();
                unscheduleDrawable(image);
                image.setCallback(null);
            }
            image = next;
            userPaused = false;
            zoom = 1f; x = 0f; y = 0f;
            if (next != null) {
                next.setCallback(this);
                next.setBounds(0, 0, next.getIntrinsicWidth(), next.getIntrinsicHeight());
                updateAnimation();
            }
            if (onZoomChanged != null) onZoomChanged.accept(zoom);
            invalidate();
        }
        private void updateAnimation() {
            if (!(image instanceof Animatable)) return;
            if (!userPaused && isAttachedToWindow() && getWindowVisibility() == VISIBLE) ((Animatable) image).start();
            else ((Animatable) image).stop();
        }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updateAnimation();
        }
        @Override protected void onDetachedFromWindow() {
            setImage(null);
            super.onDetachedFromWindow();
        }
        @Override protected boolean verifyDrawable(Drawable who) { return who == image || super.verifyDrawable(who); }
        private float fit() { return Math.min((float)getWidth() / image.getIntrinsicWidth(), (float)getHeight() / image.getIntrinsicHeight()); }
        private void clamp() {
            if (image == null) return;
            float maxX = Math.max(0, (image.getIntrinsicWidth() * fit() * zoom - getWidth()) / 2);
            float maxY = Math.max(0, (image.getIntrinsicHeight() * fit() * zoom - getHeight()) / 2);
            x = Math.max(-maxX, Math.min(maxX, x)); y = Math.max(-maxY, Math.min(maxY, y));
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { clamp(); }
        @Override protected void onDraw(Canvas canvas) {
            if (image == null) return;
            float w = image.getIntrinsicWidth() * fit() * zoom, h = image.getIntrinsicHeight() * fit() * zoom;
            float left = (getWidth() - w) / 2 + x, top = (getHeight() - h) / 2 + y;
            int save = canvas.save();
            canvas.translate(left, top);
            float scale = fit() * zoom;
            canvas.scale(scale, scale);
            image.draw(canvas);
            canvas.restoreToCount(save);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            pinch.onTouchEvent(e); gestures.onTouchEvent(e); return true;
        }
    }
}
