package com.rita.pdftool;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.widget.ImageView;
import android.view.View;
import android.view.ViewOutlineProvider;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件夹封面「微缩拼贴」（1.23.0）。
 *
 * <p>为什么需要它：1.22.0 把文件夹行改成纯图标块，区分度够了，但**看不到里面有什么**。
 * 主人反馈「文件夹上能显示一些微缩图更好」——这个视图负责那件事。
 *
 * <h3>画法</h3>
 * 一张主图铺满（组内第一个文件的首屏缩略图），右上角竖排两张小图（第 2、3 个文件），
 * 左下角一枚深色文件夹徽章。所以它既「有内容」又「一眼是文件夹」——
 * 而文件条目是单一封面、无拼贴、无徽章。
 *
 * <h3>为什么自己 draw 而不是堆 ImageView</h3>
 * 堆四个 ImageView 要处理各自的复用 tag、圆角裁切、层次遮挡，还要在 onSizeChanged
 * 里重排；直接 onDraw 一次画完，复用只需换 {@link #setGroup} 里那三个 Bitmap，
 * 没有残留状态问题。缩略图仍走 {@link ThumbLoader} 的三级缓存。
 *
 * <h3>为什么继承 ImageView</h3>
 * 两个页面的封面槽位原本就是 {@code ImageView}（还带 setColorFilter / setScaleType /
 * setImageResource 等调用）。继承它可以让这些槽位的**类型和既有调用零改动**，
 * 只需在文件夹分支换成 setGroup()；文件分支照旧走 ImageView 那套。
 * 自己绘制时忽略 super 的 drawable，所以 setImageBitmap(null) 之类不会干扰。
 */
final class FolderThumb extends ImageView {

    /** 主图缩略图档位：固定值，避免不同密度屏把缓存拆成多份（与 ThumbLoader.sizeBucket 同口径）。 */
    private static final int TARGET_W = 256;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    /** 小图描边用的半透明黑，和绘制位图的 paint 分开（见 onDraw 里的注释） */
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final RectF r1 = new RectF();
    private final RectF r2 = new RectF();
    private final RectF rBadge = new RectF();
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int gap;
    private final int badgeSize;
    private final float radius;

    private Bitmap mainBm, sub1Bm, sub2Bm;
    /** 每张图各自的 tag：回调时必须核对，否则复用条目会画错（同 ThumbLoader 的约定） */
    private String mainTag, sub1Tag, sub2Tag;
    /** 无封面可渲染时退化成纯图标 */
    private boolean iconOnly;
    /**
     * 是否处于拼贴模式。
     *
     * <p>⚠️ 必须显式分流：这个类同时被文件夹分支（要拼贴）和文件分支（要普通封面）
     * 复用同一个槽位。非拼贴模式必须走 {@code super.onDraw}，否则文件的封面
     * 会被我们自己的 onDraw 完全盖掉（实测表现为「文件格一片空白」）。
     */
    private boolean collageMode;

    FolderThumb(Context c) {
        super(c);
        gap = Ui.dp(c, 2);
        badgeSize = Ui.dp(c, 16);
        radius = Ui.dp(c, 8);
        setWillNotDraw(false);
        setClipToOutline(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        badgePaint.setColor(0x99000000);
        shadePaint.setColor(0x33000000);
        iconPaint.setColor(Palette.accent(c));
    }

    /**
     * 文件条目复用同一个槽位时会走 ImageView 那套（setImageResource/setColorFilter），
     * 这里把「拼贴状态」清掉，保证之后 setGroup(null) 不会画出上一条的拼贴。
     *
     * <p>⚠️ 不清 super 的 drawable：文件分支要靠它显示封面/图标。
     */
    @Override
    public void setImageResource(int resId) {
        clearTiles();
        super.setImageResource(resId);
        invalidate();
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        clearTiles();
        super.setImageBitmap(bm);
        invalidate();
    }

    private void clearTiles() {
        mainBm = sub1Bm = sub2Bm = null;
        mainTag = sub1Tag = sub2Tag = null;
        iconOnly = false;
        collageMode = false;      // 交回 ImageView 自己画
    }

    /**
     * 绑定一个文件夹组。
     *
     * @param g       分组（null = 退化成纯图标）
     * @param bgFallback 没有封面时的底色
     */
    void setGroup(PdfGrouping.Group g, int bgFallback) {
        // 先清干净：复用条目上一条的拼贴不能留下来
        mainBm = sub1Bm = sub2Bm = null;
        mainTag = sub1Tag = sub2Tag = null;
        iconOnly = false;
        collageMode = true;               // 从这里起由 onDraw 自己画
        super.setImageDrawable(null);     // 别让上一条的 drawable 透上来
        iconPaint.setColor(Palette.accent(getContext()));

        List<String> covers = coversOf(g);
        if (covers.isEmpty()) {
            iconOnly = true;
            setBackgroundColor(bgFallback);
            invalidate();
            return;
        }
        setBackgroundColor(Palette.thumbBg(getContext()));
        // 倒序投递：LIFO 队列下主封面（slot 0）排在最前，先出主图再补右上两张小图
        if (covers.size() > 2) bindSlot(2, covers.get(2));
        if (covers.size() > 1) bindSlot(1, covers.get(1));
        bindSlot(0, covers.get(0));
        invalidate();
    }

    /**
     * 组内前三个「可当封面」的路径；一个 200 本的文件夹没必要全遍历。
     *
     * <p>⚠️ 必须有「目录型书」这一支：图片文件夹聚合出来的漫画书本身就是目录，
     * 它不带 PDF/压缩包扩展名。漏了它，纯目录型文件夹组的拼贴只会出主图、
     * 右上两张永远空着（真机实测踩到）。
     */
    private static List<String> coversOf(PdfGrouping.Group g) {
        List<String> out = new ArrayList<>(3);
        if (g == null) return out;
        for (File f : g.files) {
            String p = f.getAbsolutePath();
            if (Util.isPdfName(p) || Util.isComicContainerName(p)
                    || ImageFolder.isImageName(p) || f.isDirectory()) {
                out.add(p);
                if (out.size() >= 3) break;
            }
        }
        if (out.isEmpty() && g.cover != null) out.add(g.cover);
        return out;
    }

    private void bindSlot(final int slot, final String path) {
        String tag = path;
        if (slot == 0) mainTag = tag;
        else if (slot == 1) sub1Tag = tag;
        else sub2Tag = tag;

        Bitmap hit = ThumbLoader.peek(path, TARGET_W);
        if (hit != null) {
            put(slot, hit);
            return;
        }
        ThumbLoader.load(path, TARGET_W, (p, bm) -> {
            // 复用核对：这一格可能已经被换成别的文件夹了
            String expect = (slot == 0) ? mainTag : (slot == 1) ? sub1Tag : sub2Tag;
            if (bm == null || expect == null || !expect.equals(p)) return;
            put(slot, bm);
        });
    }

    private void put(int slot, Bitmap bm) {
        if (slot == 0) mainBm = bm;
        else if (slot == 1) sub1Bm = bm;
        else sub2Bm = bm;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 非拼贴模式（正在当文件条目用）：交给 ImageView 画自己的 drawable
        if (!collageMode) {
            super.onDraw(canvas);
            return;
        }

        if (iconOnly || mainBm == null) {
            // 还没加载出主图（或压根没有）：先给图标占位，避免一片空白
            float cx = w / 2f, cy = h / 2f;
            float s = Math.min(w, h) * 0.22f;
            drawFolderIcon(canvas, cx - s, cy - s * 0.8f, s * 2, s * 1.6f);
            return;
        }

        // ---- 主图：铺满，等比裁切 ----
        if (mainBm != null) {
            dst.set(0, 0, w, h);
            resetDrawPaint();
            drawCropped(canvas, mainBm, dst);
        }

        // 右上角小图：两张竖排，各占 38% 宽；没加载好的那张不画
        // ⚠️ 深色描边单独用一个 Paint：共用 paint 会把「半透明黑」带到随后的
        // drawCropped 上，小图会被一层黑影糊住（1.23.0 实测踩到）。
        float side = Math.max(Ui.dp(getContext(), 22), w * 0.38f);
        float x = w - side - gap;
        r1.set(x, gap, w - gap, gap + side);
        r2.set(x, gap * 2 + side, w - gap, gap * 2 + side * 2);
        if (sub1Bm != null) {
            canvas.drawRect(r1, shadePaint);
            resetDrawPaint();
            drawCropped(canvas, sub1Bm, r1);
        }
        if (sub2Bm != null) {
            canvas.drawRect(r2, shadePaint);
            resetDrawPaint();
            drawCropped(canvas, sub2Bm, r2);
        }

        // 左下角文件夹徽章：深色圆角底 + 白色文件夹图标
        rBadge.set(gap, h - badgeSize - gap, gap + badgeSize, h - gap);
        canvas.drawRoundRect(rBadge, Ui.dp(getContext(), 4), Ui.dp(getContext(), 4), badgePaint);
        drawFolderIcon(canvas, rBadge.left + badgeSize * 0.18f,
                rBadge.top + badgeSize * 0.26f, badgeSize * 0.64f, badgeSize * 0.5f);
    }

    /**
     * 把绘制位图的 Paint 复位成「原色、不透明」。
     *
     * <p>⚠️ paint 是个复用字段：只要有一处 setColor/setAlpha 没清干净，
     * 后面所有 drawBitmap 都会带上那个滤镜。分开 shadePaint 之外再复位一次，
     * 是给「以后有人又往 paint 上加属性」留一道保险。
     */
    private void resetDrawPaint() {
        paint.setColor(0xFFFFFFFF);
        paint.setAlpha(255);
        paint.setXfermode(null);
    }

    /** 等比裁切绘制（CENTER_CROP 语义） */
    private void drawCropped(Canvas canvas, Bitmap bm, RectF box) {
        int bw = bm.getWidth(), bh = bm.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float boxRatio = box.width() / Math.max(1f, box.height());
        float bmRatio = bw / (float) bh;
        if (bmRatio > boxRatio) {
            int cw = (int) (bh * boxRatio);
            int left = (bw - cw) / 2;
            src.set(left, 0, left + cw, bh);
        } else {
            int ch = (int) (bw / boxRatio);
            int top = (bh - ch) / 2;
            src.set(0, top, bw, top + ch);
        }
        canvas.drawBitmap(bm, src, box, paint);
    }

    /** 手绘文件夹图形（不依赖资源密度，任何尺寸都清晰） */
    private void drawFolderIcon(Canvas canvas, float left, float top, float w, float h) {
        float tab = h * 0.26f;
        float r = Math.max(1f, w * 0.08f);
        r1.set(left, top + tab, left + w, top + h);
        canvas.drawRoundRect(r1, r, r, iconPaint);
        r2.set(left, top, left + w * 0.46f, top + tab * 1.6f);
        canvas.drawRoundRect(r2, r, r, iconPaint);
    }
}
