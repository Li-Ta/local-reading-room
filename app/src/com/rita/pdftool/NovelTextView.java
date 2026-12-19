package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

/** 小说正文：共用文字排版，支持连续滚动与左右按屏翻页。 */
public class NovelTextView extends View {

    interface Listener {
        void onPageChanged(int page, int total);
        void onLayoutDone(int total);
        void onCenterTap();
        void onIllustrationTap(String path);
        default void onParagraphLongPress(String paragraph) { }
        void onNextPage();
        void onPrevPage();
        void onChapterAutoSwitched(int chapter);
        void onManualScroll();
        void onChapterScrolled();
        void onScrollReachedBookEnd();
    }

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stickyPaint = new Paint();
    private final Paint stickyText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint gifBadge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.util.LruCache<String, Byte> animatedImages = new android.util.LruCache<>(256);
    private final java.util.List<VisibleImage> visibleImages = new java.util.ArrayList<>();
    private final android.graphics.RectF imageBounds = new android.graphics.RectF();
    private final android.os.Handler imageUi = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.concurrent.Executor ILLUSTRATION_LOADER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "epub-illustration");
                t.setDaemon(true);
                return t;
            });
    private final android.util.LruCache<String, android.graphics.Bitmap> illustrations =
            new android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024 * 1024) {
                @Override protected int sizeOf(String key, android.graphics.Bitmap value) {
                    return value.getAllocationByteCount();
                }
            };
    private final android.util.LruCache<String, Boolean> failedIllustrations = new android.util.LruCache<>(128);
    private final java.util.Set<String> pendingIllustrations = new java.util.HashSet<>();
    private int paperColor;
    private float lineGap, paragraphGap;
    private boolean darkPaper;

    private Listener listener;

    /** 当前章 */
    private NovelSource source;
    private int chapter = 0;

    /** 排版结果 */
    private NovelPagerLayout.Result layout;
    /** 当前虚拟屏号（由滚动位置反查，供进度条与「已读」用） */
    private int page = 0;
    /** 重排前的字符偏移（用来在重排后定位回原处） */
    private int anchorChar = 0;

    // ---- 滚动状态 ----
    /** 当前滚动位置（浮点；内容顶部 = 0） */
    private float scrollY = 0f;
    /** 正文起始的画布 y（章标题占位之后） */
    private float bodyTop = 0f;

    private boolean horizontal;
    private boolean bookEnd;
    private boolean pendingEnd;
    // Keep source offsets until the first layout can map text and inline images to pages.
    private int pendingCharacter = -1, pendingIllustration = -1, pendingPage = -1;
    private float pendingRatio;
    private int scrollerY;
    private float lastTouchY;
    private final android.util.LruCache<Integer, NovelPagerLayout.Result> layouts =
            new android.util.LruCache<>(24);
    private final NovelChapterFlow.Heights heights = this::chapterHeight;

    private final OverScroller scroller;
    private VelocityTracker velocity;
    private final int touchSlop;
    private final int minFlingVelocity;
    private final int maxFlingVelocity;

    /** 拖动状态 */
    private boolean dragging = false;
    private float downX, downY;
    private boolean startedAtBookStart;
    /** 是否已经因为我们自己接管了手势而取消掉单击判定 */
    private boolean gestureCancelled = false;
    private final GestureDetector gestures;

    /**
     * ⚠️ 两个构造器都必须有：布局 XML 里写 {@code <com.rita.pdftool.NovelTextView>}
     * 时，LayoutInflater 走的是 {@code (Context, AttributeSet)} 那条。
     * 只留单参版本会在真机上一开书就崩 —— {@code NoSuchMethodException} 包在
     * {@code InflateException} 里，堆栈指向布局第 N 行，看不出是这个原因。
     * 与 {@link PdfView} 保持同一写法：单参委托双参，公共初始化只写一遍。
     */
    public NovelTextView(Context c) { this(c, null); }

    public NovelTextView(Context c, AttributeSet a) {
        super(c, a);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        updateReadingDescription();
        titlePaint.setTypeface(Typeface.create("serif", Typeface.BOLD));
        stickyText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        applyTextStyle();

        scroller = new OverScroller(c);
        ViewConfiguration vc = ViewConfiguration.get(c);
        touchSlop = vc.getScaledTouchSlop();
        minFlingVelocity = vc.getScaledMinimumFlingVelocity();
        maxFlingVelocity = vc.getScaledMaximumFlingVelocity();

        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                // ⚠️ 必须返回 true，否则 GestureDetector 后面的单击/双击都不会派发
                return true;
            }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                // 拖动过（哪怕是回弹）就当没点：否则「拖一点松手」会顺带切栏
                if (gestureCancelled) { gestureCancelled = false; return true; }
                // ⚠️ 用「确认单击」而不是「抬起」：后者在双击的第一下就会触发，
                // 双击时工具栏会闪一下（README 第 29 条同一个坑）
                if (listener != null) {
                    for (VisibleImage image : visibleImages) {
                        if (image.bounds.contains(e.getX(), e.getY())) {
                            listener.onIllustrationTap(image.path);
                            return true;
                        }
                    }
                }
                float w = getWidth();
                float x = e.getX();
                float y = e.getY();
                float h = getHeight();
                if (!horizontal) {
                    if (y < h / 6f) { requestPrev(); return true; }
                    if (y > h * 5f / 6f) { requestNext(); return true; }
                }
                if (x < w * 0.18f || x > w * 0.82f) {
                    boolean right = x > w * 0.82f;
                    if (right != (horizontal && Prefs.isRtlPage())) requestNext();
                    else requestPrev();
                    return true;
                }
                if (listener != null) listener.onCenterTap();
                return true;
            }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2,
                                            float vx, float vy) {
                // 甩动统一由 onTouchEvent 里的 VelocityTracker + OverScroller 处理，
                // 这里只负责「吃掉」这个手势，避免它被误派成单击。
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                if (gestureCancelled || listener == null) return;
                for (VisibleImage image : visibleImages) {
                    if (image.bounds.contains(e.getX(), e.getY())) {
                        listener.onIllustrationTap(image.path);
                        return;
                    }
                }
                String para = paragraphAt(e.getY());
                if (para != null && !para.isEmpty()) {
                    listener.onParagraphLongPress(para);
                } else {
                    listener.onCenterTap();
                }
            }
        });
    }

    private void requestNext() {
        if (listener != null) listener.onNextPage(); else nextPage();
    }

    private void requestPrev() {
        if (listener != null) listener.onPrevPage(); else prevPage();
    }

    /** 根据触摸纵坐标找到对应的整段正文文本（供长按复制用）。 */
    private String paragraphAt(float touchY) {
        if (source == null || layout == null) return null;
        final float top = getPaddingTop();
        if (horizontal) {
            if (page < 0 || page >= layout.pages.size()) return null;
            NovelPagerLayout.Page p = layout.pages.get(page);
            float baseY = top + (page == 0 ? bodyTop : 0f) - layout.lineTop(p.lineFirst);
            int lineIdx = layout.lineAtY(touchY - baseY);
            lineIdx = Math.max(p.lineFirst, Math.min(p.lineLast, lineIdx));
            return extractParagraph(chapter, layout, lineIdx);
        }
        int index = chapter;
        float offset = -scrollY;
        while (offset > 0 && index > 0) {
            offset -= NovelChapterFlow.span(chapterHeight(--index), chapterGap());
        }
        while (index < chapterCount() && offset < viewportHeight()) {
            NovelPagerLayout.Result part = layoutFor(index);
            String title = source.title(index);
            float bodyY = top + offset + titleHeightOf(title);
            if (touchY >= bodyY && touchY <= bodyY + part.height) {
                int lineIdx = part.lineAtY(touchY - bodyY);
                return extractParagraph(index, part, lineIdx);
            }
            offset += NovelChapterFlow.span(titleHeightOf(title) + part.height, chapterGap());
            index++;
        }
        return null;
    }

    private String extractParagraph(int ch, NovelPagerLayout.Result part, int lineIdx) {
        if (part == null || part.lines == null || part.lines.isEmpty()) return null;
        int idx = Math.max(0, Math.min(part.lines.size() - 1, lineIdx));
        if (part.imageAtLine(idx) >= 0) return null;
        String text = part.illustrated == null ? source.text(ch) : part.illustrated.text;
        if (text == null || text.isEmpty()) return null;
        int[] line = part.line(idx);
        int pos = Math.max(0, Math.min(text.length() - 1, line[0]));
        int start = pos;
        while (start > 0 && text.charAt(start - 1) != '\n') start--;
        int end = Math.max(pos, Math.min(text.length(), line[1]));
        while (end < text.length() && text.charAt(end) != '\n') end++;
        String raw = text.substring(start, end).replace("\uFFFC", "").trim();
        return raw.isEmpty() ? null : raw;
    }

    void setListener(Listener l) { this.listener = l; }

    /** 跳章或换书。翻到相邻章时直接复用已经预排的内容。 */
    void setChapter(NovelSource src, int ch) {
        if (source != src) {
            layouts.evictAll();
            illustrations.evictAll();
            animatedImages.evictAll();
            failedIllustrations.evictAll();
            pendingIllustrations.clear();
        }
        source = src;
        chapter = Math.max(0, Math.min(ch, src.chapterCount() - 1));
        scrollY = 0f;
        anchorChar = 0;
        page = 0;
        bookEnd = false;
        pendingEnd = false;
        pendingCharacter = pendingIllustration = pendingPage = -1;
        stopAnimation();
        layout = layoutFor(chapter);
        if (layout == null) return;
        bodyTop = chapterTitleH();
        if (listener != null) listener.onLayoutDone(pageCount());
        notifyPage();
        invalidate();
    }

    boolean isHorizontal() { return horizontal; }

    void setHorizontal(boolean enabled) {
        if (horizontal == enabled) return;
        int anchor = currentDisplayChar();
        boolean end = isAtEnd();
        horizontal = enabled;
        updateReadingDescription();
        rebuildLayout(anchor, end, 0f);
    }

    private void updateReadingDescription() {
        setContentDescription(horizontal ? "小说正文，左右滑动翻页" : "小说正文，上下滑动阅读");
    }

    /** 当前章号 */
    int chapter() { return chapter; }

    /** 当前虚拟屏号 */
    int page() { return page; }

    /** 总虚拟屏数 */
    int pageCount() { return layout == null ? 0 : layout.pageCount(); }

    int chapterCount() { return source == null ? 0 : source.chapterCount(); }

    int secondaryInk() { return stickyText.getColor(); }

    String chapterTitle() { return source == null ? "" : source.title(chapter); }

    /**
     * 跳到一个字符偏移（用来恢复进度：进度存的是「第几屏 + 屏内比例」，
     * 而重排后屏的划分变了，必须先还原成字符位置）。
     */
    void seekToChar(int charOffset) {
        seekToPosition(charOffset, -1);
    }

    void seekToPosition(int character, int illustration) {
        if (layout == null) {
            pendingEnd = false;
            pendingPage = -1;
            pendingCharacter = Math.max(0, character);
            pendingIllustration = illustration;
            return;
        }
        seekDisplayChar(layout.resumeOffset(character, illustration));
    }

    int currentIllustration() {
        return layout == null ? -1 : layout.illustrationAt(currentDisplayChar());
    }

    private void seekDisplayChar(int charOffset) {
        seekDisplayChar(charOffset, 0f);
    }

    private void seekDisplayChar(int charOffset, float lineFraction) {
        anchorChar = Math.max(0, charOffset);
        pendingEnd = false;
        if (layout == null) return;
        int line = layout.lineAtChar(anchorChar);
        bookEnd = false;
        if (horizontal) {
            page = NovelPagerLayout.pageAtLine(layout, line);
            bookEnd = chapter == chapterCount() - 1 && page == pageCount() - 1;
        } else {
            scrollY = anchorChar == 0 && lineFraction == 0f ? 0f
                    : bodyTop + layout.lineTop(line) + lineFraction * layout.lineHeight(line);
            if (chapter == chapterCount() - 1) scrollY = Math.min(scrollY, lastChapterLimit());
            updateVirtualPage();
        }
        stopAnimation();
        notifyPage();
        invalidate();
    }

    /** 旧版屏号 + 页内比例，仅用于没有字符锚点的记录。 */
    void restore(int savedPage, float ratio) {
        if (layout == null) {
            pendingEnd = false;
            pendingCharacter = pendingIllustration = -1;
            pendingPage = Math.max(0, savedPage);
            pendingRatio = ratio;
            return;
        }
        seekDisplayChar(pageAnchor(savedPage, ratio));
    }

    private int pageAnchor(int savedPage, float ratio) {
        int p = Math.max(0, Math.min(pageCount() - 1, savedPage));
        NovelPagerLayout.Page pg = layout.pages.get(p);
        return pg.start + Math.round(pg.length() * clamp01(ratio));
    }

    int currentChar() {
        int display = currentDisplayChar();
        int image = layout == null ? -1 : layout.illustrationAt(display);
        return layout == null ? display : image >= 0 ? layout.illustrated.images.get(image).offset
                : layout.plainOffset(display);
    }

    private int currentDisplayChar() {
        if (layout == null) return anchorChar;
        if (horizontal) {
            NovelPagerLayout.Page shown = layout.pages.get(page);
            return anchorChar >= shown.start && anchorChar < shown.end ? anchorChar : shown.start;
        }
        return layout.line(layout.lineAtY(scrollY - bodyTop))[0];
    }

    float currentRatio() {
        if (layout == null || page >= pageCount()) return 0f;
        NovelPagerLayout.Page pg = layout.pages.get(page);
        return pg.length() <= 0 ? 0f : clamp01((currentDisplayChar() - pg.start) / (float) pg.length());
    }

    boolean atChapterEnd() {
        return layout != null && (horizontal ? page == pageCount() - 1
                : scrollY + viewportHeight() >= bodyTop + layout.height - 1f);
    }

    float chapterFraction() {
        if (source == null || layout == null) return 0f;
        if (chapter < chapterCount() - 1 && atChapterEnd()) return 1f;
        int length = layout.illustrated == null ? source.text(chapter).length() : layout.illustrated.text.length();
        return length == 0 ? 0f : clamp01(currentDisplayChar() / (float) length);
    }

    boolean isAtEnd() {
        if (layout == null || source == null) return false;
        if (horizontal) return chapter == chapterCount() - 1 && page == pageCount() - 1;
        if (chapter == chapterCount() - 1) return atChapterEnd();
        if (getWidth() - getPaddingLeft() - getPaddingRight() <= 0 || viewportHeight() <= 0) return false;
        return NovelChapterFlow.showsBookEnd(chapter, scrollY, chapterCount(), viewportHeight(), chapterGap(), heights);
    }

    boolean canScrollForward() { return layout != null && !bookEnd; }

    void scrollFromAuto(float delta) {
        if (!horizontal && delta > 0f) scrollByDistance(delta);
    }

    // ============================================================
    //  排版
    // ============================================================

    /**
     * 字号变化后重新应用样式并重排。
     *
     * <p>调用方（{@link NovelActivity}）在设置改变时调它，而不是重建视图。
     */
    void applyTextStyle() {
        // 设置存 sp，Paint 用 px；转换时遵守系统字体缩放。
        applyTextStyle(Prefs.effectiveNovelStyle(null));
    }

    void applyTextStyle(Prefs.NovelStyle style) {
        applyTextStyle(style.size, style.line, style.gap, style.paper, style.family, style.weight,
                NovelTypography.fontFile(getContext(), style.custom));
    }

    void applyTextStyle(float sp, float line, float paragraph, NovelPaper paper,
                        NovelTypography.Family family, NovelTypography.Weight weight, java.io.File font) {
        lineGap = line;
        paragraphGap = paragraph;
        float px = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                sp, getResources().getDisplayMetrics());
        textPaint.setTextSize(px);
        NovelTypography.apply(textPaint, family, weight, font);
        textPaint.setSubpixelText(true);
        titlePaint.setTextSize(px * 1.22f);
        stickyText.setTextSize(px * 0.8f);
        applyPaper(paper);
    }

    /** 只更新画笔与画布颜色，不触碰章节、排版缓存或动画。 */
    void applyPaper(NovelPaper paper) {
        Context c = getContext();
        boolean follow = paper == NovelPaper.AUTO;
        paperColor = follow ? Palette.pageBg(c) : paper.background;
        darkPaper = follow ? Palette.dark(c) : paper.dark;
        int ink = follow ? Palette.textMain(c) : paper.text;
        textPaint.setColor(ink);
        titlePaint.setColor(ink);
        stickyText.setColor(follow ? ink : paper.secondary);
        stickyPaint.setColor(paperColor);
        // https://developer.android.com/reference/android/view/View#invalidate()
        invalidate();
    }

    boolean isDarkPaper() { return darkPaper; }

    static final class PreviewPosition {
        final int anchor;
        final boolean end;
        final float inset;
        PreviewPosition(int anchor, boolean end, float inset) {
            this.anchor = anchor;
            this.end = end;
            this.inset = inset;
        }
    }

    void previewStyle(PreviewPosition original) {
        rebuildLayout(original.anchor, original.end, original.inset);
    }

    PreviewPosition previewPosition() {
        float lineFraction = 0f;
        if (!horizontal && layout != null) {
            float y = scrollY - bodyTop;
            int line = layout.lineAtY(y);
            float height = layout.lineHeight(line);
            // A clipped tall illustration can cover most of the screen. Keep its inset,
            // rather than jumping back to the top of its line when changing typeface.
            if (height > 0f) lineFraction = clamp01((y - layout.lineTop(line)) / height);
        }
        return new PreviewPosition(currentDisplayChar(), layout == null ? pendingEnd : isAtEnd(), lineFraction);
    }

    void relayout() { previewStyle(previewPosition()); }

    private void rebuildLayout(int anchor, boolean end, float lineFraction) {
        layouts.evictAll();
        if (end && chapterCount() > 0 && chapter != chapterCount() - 1) chapter = chapterCount() - 1;
        layout = layoutFor(chapter);
        bodyTop = chapterTitleH();
        if (layout == null) { anchorChar = anchor; pendingEnd = end; return; }
        pendingEnd = false;
        // Only notify the reader once the final position is ready, so it never saves a transient anchor.
        if (pendingCharacter >= 0) anchor = layout.resumeOffset(pendingCharacter, pendingIllustration);
        else if (pendingPage >= 0) anchor = pageAnchor(pendingPage, pendingRatio);
        pendingCharacter = pendingIllustration = pendingPage = -1;
        if (end) goToChapterEnd();
        else seekDisplayChar(anchor, lineFraction);
        if (listener != null) listener.onLayoutDone(pageCount());
    }

    private final NovelPagerLayout.Measure fastMeasure = new NovelPagerLayout.Measure() {
        @Override public float width(String text, float ignored) {
            return textPaint.measureText(text);
        }
        @Override public int breakText(String text, int start, int end, float maxWidth, float ignored) {
            return textPaint.breakText(text, start, end, true, maxWidth, null);
        }
    };

    private NovelPagerLayout.Result layoutFor(int index) {
        int width = getWidth() - getPaddingLeft() - getPaddingRight();
        if (source == null || width <= 0 || viewportHeight() <= 0) return null;
        NovelPagerLayout.Result cached = layouts.get(index);
        if (cached != null) return cached;
        float size = textPaint.getTextSize();
        NovelPagerLayout.Result result = NovelPagerLayout.paginate(source.text(index), width,
                viewportHeight(), size, size * lineGap,
                size * paragraphGap, horizontal ? titleHeightOf(source.title(index)) : 0f,
                fastMeasure, source.illustrations(index));
        layouts.put(index, result);
        return result;
    }

    private float viewportHeight() { return getHeight() - getPaddingTop() - getPaddingBottom(); }
    private float chapterGap() { return getResources().getDisplayMetrics().density * 18f; }
    private float bookTail() { return getResources().getDisplayMetrics().density * 8f; }
    private float chapterHeight(int index) { return titleHeightOf(source.title(index)) + layoutFor(index).height; }
    private float lastChapterLimit() { return Math.max(0f, chapterHeight(chapter) + bookTail() - viewportHeight()); }

    private float titleInset() {
        return getResources().getDisplayMetrics().density * 18f;
    }

    /** 任意章标题要占的高度（{@link #chapterTitleH()} 的通用版，下一章也要算） */
    private float titleHeightOf(String t) {
        if (t == null || t.isEmpty()) return 0f;
        return titlePaint.getTextSize() * 1.6f + titleInset();
    }

    /** 章标题占的高度（只有章首那一段有；顶部 sticky 条不算进来） */
    private float chapterTitleH() {
        return titleHeightOf(chapterTitle());
    }

    /** 顶栏 sticky 章名条的高度 */
    private float stickyH() {
        return getResources().getDisplayMetrics().density * 22f;
    }

    void stopMotion() { stopAnimation(); }

    private void stopAnimation() { scroller.forceFinished(true); }

    private void updateVirtualPage() {
        page = NovelPagerLayout.pageAtLine(layout, layout.lineAtY(scrollY - bodyTop), atChapterEnd());
    }

    private void scrollByDistance(float delta) {
        if (layout == null || delta == 0) return;
        if (delta > 0 && bookEnd) {
            if (listener != null) listener.onScrollReachedBookEnd();
            return;
        }
        int oldChapter = chapter, oldPage = page;
        boolean wasAtEnd = isAtEnd();
        NovelChapterFlow.Position pos = NovelChapterFlow.move(chapter, scrollY, delta,
                chapterCount(), viewportHeight(), chapterGap(), bookTail(), heights);
        chapter = pos.chapter;
        scrollY = pos.y;
        bookEnd = pos.end;
        layout = layoutFor(chapter);
        bodyTop = chapterTitleH();
        updateVirtualPage();
        if (delta > 0 && (bookEnd || isAtEnd()) && listener != null) listener.onScrollReachedBookEnd();
        if (chapter != oldChapter && listener != null) listener.onChapterAutoSwitched(chapter);
        else if (oldPage != page || wasAtEnd != isAtEnd()) notifyPage();
        else if (listener != null) listener.onChapterScrolled();
        if (bookEnd || (chapter == 0 && scrollY == 0f && delta < 0)) stopAnimation();
        invalidate();
    }

    boolean nextPage() {
        if (layout == null) return false;
        if (horizontal) {
            if (page + 1 >= pageCount()) return false;
            gotoPage(page + 1);
        } else {
            if (!canScrollForward()) return false;
            animateBy(viewportHeight() * 0.9f);
        }
        return true;
    }

    boolean prevPage() {
        if (layout == null) return false;
        if (horizontal) {
            if (page == 0) return false;
            gotoPage(page - 1);
        } else {
            if (chapter == 0 && scrollY <= 0f) return false;
            animateBy(-viewportHeight() * 0.9f);
        }
        return true;
    }

    void gotoPage(int p) {
        if (layout == null) return;
        int target = Math.max(0, Math.min(pageCount() - 1, p));
        if (target == pageCount() - 1 && target != 0) goToChapterEnd();
        else seekDisplayChar(layout.pages.get(target).start);
    }

    void goToChapterEnd() {
        if (layout == null) { pendingEnd = true; return; }
        pendingEnd = false;
        if (horizontal) {
            page = pageCount() - 1;
            anchorChar = layout.pages.get(page).start;
            bookEnd = chapter == chapterCount() - 1;
        } else {
            scrollY = chapter == chapterCount() - 1
                    ? NovelChapterFlow.move(chapter, 0, chapterHeight(chapter) + bookTail() + 1, chapterCount(),
                            viewportHeight(), chapterGap(), bookTail(), heights).y
                    : Math.max(0f, chapterHeight(chapter) - viewportHeight());
            bookEnd = chapter == chapterCount() - 1;
            updateVirtualPage();
        }
        stopAnimation();
        notifyPage();
        invalidate();
    }

    private void animateBy(float distance) {
        scrollerY = 0;
        stopAnimation();
        scroller.startScroll(0, 0, 0, Math.round(distance), 260);
        invalidate();
    }

    private void notifyPage() {
        if (listener != null) listener.onPageChanged(page, pageCount());
    }

    // ============================================================
    //  绘制
    // ============================================================

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        // 尺寸变了必须重排：分页是按当时屏宽算的
        if (w != ow || h != oh) relayout();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // https://developer.android.com/reference/android/graphics/Canvas#drawColor(int)
        canvas.drawColor(paperColor);
        visibleImages.clear();
        if (layout == null) {
            if (source == null) return;
            relayout();
            if (layout == null) return;
        }

        final float left = getPaddingLeft();
        final float top = getPaddingTop();
        final float w = getWidth() - left - getPaddingRight();
        final float bottom = getHeight() - getPaddingBottom();

        // 限制正文在有效视口内，避免翻页末行画进手势栏。
        // https://developer.android.com/reference/android/graphics/Canvas#clipRect(float,float,float,float)
        int save = canvas.save();
        canvas.clipRect(left, top, left + w, bottom);
        if (horizontal) {
            NovelPagerLayout.Page p = layout.pages.get(page);
            float y = top + (page == 0 ? bodyTop : 0f);
            if (page == 0) drawTitle(canvas, chapterTitle(), left, w, y - titleInset());
            drawLines(canvas, source.text(chapter), layout, left,
                    y - layout.lineTop(p.lineFirst), p.lineFirst, p.lineLast);
        } else {
            int index = chapter;
            float offset = -scrollY;
            // 末章短于屏幕时，用前几章填满上方，而不是留一屏空白。
            while (offset > 0 && index > 0) {
                offset -= NovelChapterFlow.span(chapterHeight(--index), chapterGap());
            }
            while (index < chapterCount() && offset < viewportHeight()) {
                NovelPagerLayout.Result part = layoutFor(index);
                String title = source.title(index);
                float y = top + offset + titleHeightOf(title);
                drawTitle(canvas, title, left, w, y - titleInset());
                drawLines(canvas, source.text(index), part, left, y,
                        part.lineAtY(top - y), part.lineAtY(bottom - y));
                offset += NovelChapterFlow.span(titleHeightOf(title) + part.height, chapterGap());
                index++;
            }
        }
        canvas.restoreToCount(save);
        if (!horizontal && scrollY > bodyTop && !chapterTitle().isEmpty()) {
            float h = stickyH();
            canvas.drawRect(0, 0, getWidth(), h, stickyPaint);
            canvas.drawText(ellipsize(chapterTitle(), w, stickyText), left, h * 0.72f, stickyText);
        }
    }

    private void drawTitle(Canvas canvas, String title, float x, float width, float y) {
        if (title != null && !title.isEmpty()) canvas.drawText(ellipsize(title, width, titlePaint), x, y, titlePaint);
    }

    private void drawLines(Canvas canvas, String text, NovelPagerLayout.Result part,
                           float x, float y, int first, int last) {
        String rendered = part.illustrated == null ? text : part.illustrated.text;
        for (int i = first; i <= last; i++) {
            int image = part.imageAtLine(i);
            if (image >= 0) {
                drawIllustration(canvas, part.illustrated.images.get(image).path,
                        x, y + part.lineTop(i), getWidth() - x - getPaddingRight(), part.lineHeight(i));
                continue;
            }
            int[] line = part.line(i);
            if (line[1] > line[0]) canvas.drawText(rendered, line[0], line[1], x,
                    y + part.lineTop(i) + textPaint.getTextSize(), textPaint);
        }
    }

    private static final class VisibleImage {
        final String path;
        final android.graphics.RectF bounds;
        VisibleImage(String path, android.graphics.RectF bounds) { this.path = path; this.bounds = bounds; }
    }

    private void drawIllustration(Canvas canvas, String path, float x, float y, float width, float height) {
        if (height <= 0 || width <= 0 || y >= getHeight() - getPaddingBottom()
                || y + height <= getPaddingTop()) return;
        android.graphics.Bitmap bitmap = illustrations.get(path);
        if (bitmap != null) {
            float scale = Math.min(width / bitmap.getWidth(), height / bitmap.getHeight());
            float w = bitmap.getWidth() * scale, h = bitmap.getHeight() * scale;
            float left = x + (width - w) * 0.5f, top = y + (height - h) * 0.5f;
            imageBounds.set(left, top, left + w, top + h);
            canvas.drawBitmap(bitmap, null, imageBounds, imagePaint);
            Byte animType = animatedImages.get(path);
            if (animType != null && animType != ImageHeaderProbe.ANIM_NONE) {
                String badge = ImageHeaderProbe.badgeText(animType);
                if (badge != null) {
                    float density = getResources().getDisplayMetrics().density;
                    ReaderImageViewer.drawBadge(canvas, gifBadge, left + 5f * density, top + 5f * density, density, badge);
                }
            }
            android.graphics.RectF hit = new android.graphics.RectF(imageBounds);
            if (hit.intersect(x, getPaddingTop(), x + width, getHeight() - getPaddingBottom()))
                visibleImages.add(new VisibleImage(path, hit));
            return;
        }
        if (Boolean.TRUE.equals(failedIllustrations.get(path))) {
            canvas.drawText("[插图无法显示]", x, y + Math.min(height, textPaint.getTextSize()), textPaint);
            return;
        }
        if (pendingIllustrations.size() >= 4 || !pendingIllustrations.add(path)) return;
        NovelSource book = source;
        ILLUSTRATION_LOADER.execute(() -> {
            android.graphics.Bitmap decoded = null;
            byte[] raw = null;
            try { raw = book.readIllustration(path); decoded = ThumbLoader.decodeEpubImage(raw, 1600); }
            catch (RuntimeException | OutOfMemoryError ignored) { }
            final android.graphics.Bitmap result = decoded;
            final byte animType = ImageHeaderProbe.detectAnimated(raw);
            imageUi.post(() -> {
                if (source != book) return;
                pendingIllustrations.remove(path);
                if (result == null) failedIllustrations.put(path, true);
                else { illustrations.put(path, result); animatedImages.put(path, animType); }
                invalidate();
            });
        });
    }

    private String lastEllSrc;
    private float lastEllMaxW;
    private float lastEllSize;
    private Paint lastEllPaint;
    private String lastEllOut;

    private String ellipsize(String s, float maxW, Paint p) {
        float sz = p.getTextSize();
        if (p == lastEllPaint && sz == lastEllSize && maxW == lastEllMaxW && s.equals(lastEllSrc)) {
            return lastEllOut;
        }
        String res;
        if (p.measureText(s) <= maxW) {
            res = s;
        } else {
            String ell = "…";
            float ellW = p.measureText(ell);
            int fit = p.breakText(s, true, Math.max(0f, maxW - ellW), null);
            res = s.substring(0, NovelCharacters.boundary(s, 0, Math.max(0, fit))) + ell;
        }
        lastEllSrc = s;
        lastEllMaxW = maxW;
        lastEllSize = sz;
        lastEllPaint = p;
        lastEllOut = res;
        return res;
    }

    // ============================================================
    //  触摸：跟手拖动 + 惯性 + 回弹
    // ============================================================

    @Override public boolean onTouchEvent(MotionEvent ev) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                lastTouchY = downY = ev.getY();
                dragging = false;
                gestureCancelled = false;
                stopAnimation();
                startedAtBookStart = !horizontal && atBookStart();
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX, dy = ev.getY() - downY;
                float main = horizontal ? Math.abs(dx) : Math.abs(dy);
                float cross = horizontal ? Math.abs(dy) : Math.abs(dx);
                if (!dragging && main > touchSlop && main > cross * 1.2f) {
                    dragging = true;
                    gestureCancelled = true;
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    gestures.onTouchEvent(cancel);
                    cancel.recycle();
                    if (listener != null) listener.onManualScroll();
                }
                if (dragging && !horizontal) {
                    scrollByDistance(lastTouchY - ev.getY());
                    lastTouchY = ev.getY();
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging && ev.getActionMasked() == MotionEvent.ACTION_UP) {
                    velocity.computeCurrentVelocity(1000, maxFlingVelocity);
                    if (horizontal) {
                        float dx = ev.getX() - downX;
                        if (Math.abs(dx) > Math.max(touchSlop * 2f, getWidth() * 0.08f)
                                || Math.abs(velocity.getXVelocity()) > minFlingVelocity * 3) {
                            if ((dx < 0f) != Prefs.isRtlPage()) requestNext();
                            else requestPrev();
                        }
                    } else {
                        float dy = ev.getY() - downY;
                        float vy = velocity.getYVelocity();
                        if (dy < -touchSlop * 2f && isAtEnd()) {
                            requestNext();
                        } else if (startedAtBookStart && dy > touchSlop * 2f && atBookStart()) {
                            requestPrev();
                        } else if (Math.abs(vy) > minFlingVelocity) {
                            scrollerY = 0;
                            scroller.fling(0, 0, 0, Math.round(-vy), 0, 0, -1000000, 1000000);
                            invalidate();
                        }
                    }
                }
                dragging = false;
                velocity.recycle();
                velocity = null;
                break;
            default:
                break;
        }
        if (!gestureCancelled) gestures.onTouchEvent(ev);
        return true;
    }

    private boolean atBookStart() { return layout != null && chapter == 0 && scrollY <= 0f; }

    @Override public void computeScroll() {
        if (!scroller.computeScrollOffset()) return;
        // getCurrY 是动画原点上的绝对位置；只消费增量，换章不必取消惯性。
        // https://developer.android.com/reference/android/widget/OverScroller#getCurrY()
        int y = scroller.getCurrY();
        int delta = y - scrollerY;
        scrollerY = y;
        scrollByDistance(delta);
        if (delta > 0 && isAtEnd() && listener != null) {
            stopAnimation();
            listener.onNextPage();
        } else if (!scroller.isFinished()) {
            postInvalidateOnAnimation();
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
