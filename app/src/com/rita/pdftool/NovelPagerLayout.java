package com.rita.pdftool;

import java.util.ArrayList;
import java.util.List;

/**
 * 文字分页器：把一章正文按「宽度 + 字号 + 行距」切成若干屏。
 *
 * <h3>为什么单独一个纯类（与 {@code AutoScroller} / {@code RenderQueue} 同一套路）</h3>
 * 分页结果决定了三件事：进度百分比、翻页边界、末页判定。这三件在真机上
 * 只靠翻着看是验不出来的——「差一个字换行」导致下一页首行重复或漏字，
 * 肉眼要逐页读才可能发现。做成纯类之后，PC 上能用固定宽度跑一遍：
 * <b>把所有屏拼回去必须逐字等于原文</b>，这是最强的正确性判据。
 *
 * <p>⚠️ 本类**不碰 Android**：不引 {@code Paint} / {@code StaticLayout}。
 * 宽度测量由外部传一个 {@link Measure} 回调（真机上是 {@code Paint.measureText}）。
 * 代价是自己实现换行（中英文混排的断行规则），换来的是「零依赖可测」。
 *
 * <h3>断行规则（中文排版，故意从简）</h3>
 * <ul>
 *   <li>逐字累加宽度，超出行宽就断——<b>中文按字断</b>，不需要词典；</li>
 *   <li>行首避头点：{@code ，。、；：？！）》」』…} 不放在行首，
 *       把前一个字一起带下来；</li>
 *   <li>行尾避尾点：{@code （《「『} 不留在行尾，也带下去；</li>
 *   <li>英文单词不拆：连续 ASCII 字母数字算一个整体，整词超宽才硬断。</li>
 * </ul>
 * 这些规则会让每行比「纯逐字」少一两个字，但读起来是正常的书，不是碎行。
 */
final class NovelPagerLayout {

    /** 宽度测量回调：返回这段文字在给定字号下的像素宽度 */
    interface Measure {
        float width(String text, float textSizePx);

        /**
         * 可选 O(L) 断行加速（Android 侧走 Paint.breakText，零子串分配）。
         * 返回从 start 起在 maxWidth 内能放下的最大字符数；返回 &lt; 0 时回退到逐词测量。
         */
        default int breakText(String text, int start, int end, float maxWidth, float textSizePx) {
            return -1;
        }
    }

    /** 一屏（页）在整章里的位置 */
    static final class Page {
        /** 章内起始字符下标（含） */
        final int start;
        /** 章内结束字符下标（不含） */
        final int end;
        /**
         * 本屏覆盖的行区间（{@link #wrap} 结果里的下标，闭区间）。
         *
         * <p>⚠️ 字符区间 {@code [start,end)} 只说明「这屏是原文的哪一段」，
         * 不足以画出这屏：绘制必须按**折行后的每一行**去放，不能按 {@code '\n'} 分段放。
         * 长段落没有换行符，按段落画就是「一行字横着冲出屏幕右边」——
         * 真机上表现为「每屏只显示几行、其余全是空白」，而分页结果本身是对的，
         * 所以单靠「拼回无损」那条断言查不出来。行下标区间专治这个。
         */
        final int lineFirst;
        final int lineLast;
        Page(int s, int e) { this(s, e, 0, 0); }
        Page(int s, int e, int lf, int ll) {
            start = s; end = e; lineFirst = lf; lineLast = ll;
        }
        public int length() { return end - start; }
    }

    /** 排版结果：整章的屏划分 */
    static final class Result {
        final List<Page> pages;
        /**
         * 折行后的所有行 {@code {start,end}}（空行为 {@code start==end}）。
         * 绘制按它逐行放字——{@link Page#lineFirst}/{@link Page#lineLast} 是它的下标。
         */
        final List<int[]> lines;
        private final float[] lineTops;
        final float height;
        final IllustratedText illustrated;

        Result(List<Page> p, List<int[]> l, float[] tops, float height, IllustratedText illustrated) {
            pages = p;
            lines = l;
            lineTops = tops;
            this.height = height;
            this.illustrated = illustrated;
        }
        float lineTop(int i) { return lineTops[i]; }
        float lineHeight(int i) { return (i + 1 < lineTops.length ? lineTops[i + 1] : height) - lineTops[i]; }
        int plainOffset(int display) { return illustrated == null ? display : illustrated.plainOffset(display); }
        int displayOffset(int plain) { return illustrated == null ? plain : illustrated.displayOffset(plain); }
        int illustrationAt(int display) {
            if (illustrated == null) return -1;
            int line = lineAtChar(display);
            // The paragraph gap before an image has no readable content of its own.
            if (lines.get(line)[0] == lines.get(line)[1] && line + 1 < lines.size()) line++;
            return imageAtLine(line);
        }
        int resumeOffset(int plain, int illustration) {
            return illustrated == null ? plain : illustrated.resumeOffset(plain, illustration);
        }
        int imageAtLine(int i) { return illustrated == null ? -1 : illustrated.imageAt(line(i)[0]); }

        /** 正文坐标 → 行号（行高/段距可不同）。同一坐标优先实际正文行。 */
        int lineAtY(float y) {
            int lo = 0, hi = lineTops.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) >>> 1;
                if (lineTops[mid] <= y) lo = mid;
                else hi = mid - 1;
            }
            return lo;
        }
        /** 找到字符所在行；换行位置落在其后的正文行。 */
        int lineAtChar(int character) {
            int lo = 0, hi = lines.size() - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (lines.get(mid)[1] <= character) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }

        public int pageCount() { return pages.size(); }
        /** 取第 {@code i} 行的字符区间（给绘制用） */
        int[] line(int i) { return lines.get(i); }
    }

    /** 行首禁则 */
    private static final String NO_LINE_START = "，。、；：？！）》」』】〉…—,.!?;:)]}\"'%";
    /** 行尾禁则 */
    private static final String NO_LINE_END = "（《「『【〈([{“‘";

    private NovelPagerLayout() { }

    /** Only the renderer sees synthetic offsets. Saved positions are still offsets in the original text. */
    static final class IllustratedText {
        final String text;
        final List<NovelSource.Illustration> images;
        private final int[] markers;

        IllustratedText(String plain, List<NovelSource.Illustration> images) {
            this.images = images;
            markers = new int[images.size()];
            StringBuilder out = new StringBuilder(plain.length() + 3 * markers.length);
            int cursor = 0;
            for (int i = 0; i < markers.length; i++) {
                int offset = images.get(i).offset;
                out.append(plain, cursor, offset).append('\n');
                markers[i] = out.length();
                out.append('\uFFFC').append('\n');
                cursor = offset;
            }
            text = out.append(plain, cursor, plain.length()).toString();
        }

        int imageAt(int start) {
            int index = java.util.Arrays.binarySearch(markers, start);
            return index >= 0 ? index : -1;
        }

        int plainOffset(int position) {
            int index = java.util.Arrays.binarySearch(markers, position);
            if (index >= 0) return images.get(index).offset;
            int before = -index - 1;
            if (before > 0 && position == markers[before - 1] + 1) return images.get(before - 1).offset;
            return Math.max(0, position - 3 * before);
        }

        int resumeOffset(int plain, int illustration) {
            if (illustration >= 0 && illustration < markers.length
                    && images.get(illustration).offset == plain) return markers[illustration];
            return displayOffset(plain);
        }

        int displayOffset(int position) {
            if (position <= 0) return 0;
            int lo = 0, hi = images.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (images.get(mid).offset <= position) lo = mid + 1;
                else hi = mid;
            }
            return Math.min(text.length(), position + 3 * lo);
        }
    }

    /**
     * 分页。
     *
     * @param text        整章正文（已含 {@code \n} 分段）
     * @param widthPx     可用宽度（已扣掉左右内边距）
     * @param heightPx    可用高度（已扣掉上下内边距、标题占位）
     * @param textSizePx  字号（像素）
     * @param lineGapPx   行距（额外行间距，像素）
     * @param measure     测量回调
     */
    static Result paginate(String text, float widthPx, float heightPx,
                           float textSizePx, float lineGapPx, Measure measure) {
        return paginate(text, widthPx, heightPx, textSizePx, lineGapPx,
                textSizePx + lineGapPx, measure);
    }

    /** {@code paragraphGapPx} 只控制段间的空盒，不改变同一段内的行距。 */
    static Result paginate(String text, float widthPx, float heightPx,
                           float textSizePx, float lineGapPx, float paragraphGapPx, Measure measure) {
        return paginate(text, widthPx, heightPx, textSizePx, lineGapPx, paragraphGapPx, 0f, measure);
    }

    static Result paginate(String text, float widthPx, float heightPx, float textSizePx,
                           float lineGapPx, float paragraphGapPx, float firstPageInset, Measure measure) {
        return paginate(text, widthPx, heightPx, textSizePx, lineGapPx, paragraphGapPx,
                firstPageInset, measure, java.util.Collections.emptyList());
    }

    static Result paginate(String text, float widthPx, float heightPx, float textSizePx,
                           float lineGapPx, float paragraphGapPx, float firstPageInset, Measure measure,
                           List<NovelSource.Illustration> images) {
        IllustratedText illustrated = images.isEmpty() || text == null ? null : new IllustratedText(text, images);
        if (illustrated != null) text = illustrated.text;
        List<Page> pages = new ArrayList<>();
        if (text == null || text.isEmpty() || widthPx <= 0 || heightPx <= 0
                || textSizePx <= 0 || measure == null) {
            pages.add(new Page(0, 0, 0, 0));
            List<int[]> only = new ArrayList<>();
            only.add(new int[]{0, 0});
            return new Result(pages, only, new float[]{0f}, 0f, illustrated);
        }
        float lineH = Math.max(textSizePx, textSizePx + lineGapPx);
        float imageH = Math.max(1f, Math.min(heightPx * 0.8f, heightPx - firstPageInset));
        List<int[]> breaks = wrap(text, widthPx, textSizePx, measure);
        float[] tops = new float[breaks.size()];
        float height = 0f;
        for (int i = 0; i < breaks.size(); i++) {
            int[] line = breaks.get(i);
            tops[i] = height;
            if (line[0] == line[1]) height += Math.max(0f, paragraphGapPx);
            else height += illustrated != null && illustrated.imageAt(line[0]) >= 0 ? imageH : lineH;
        }
        // 按像素而不是固定行数分页；段间空盒不单独开启一屏。
        for (int i = 0; i < breaks.size(); ) {
            int last = i;
            float available = i == 0 ? Math.max(lineH, heightPx - firstPageInset) : heightPx;
            while (last + 1 < breaks.size()) {
                int[] next = breaks.get(last + 1);
                float nextBottom = last + 2 == breaks.size() ? height : tops[last + 2];
                if (next[0] != next[1] && nextBottom - tops[i] > available + 0.001f) break;
                last++;
            }
            pages.add(new Page(breaks.get(i)[0], breaks.get(last)[1], i, last));
            i = last + 1;
        }
        return new Result(pages, breaks, tops, height, illustrated);
    }

    /**
     * 把整章切成「行」，返回每行的 [start,end) 字符区间。
     *
     * <p>段与段之间插入一个「空行」——用 {@code start==end} 的零宽行表示，
     * 这样段间距也占屏，且能被上面的按行分页自然吃掉。
     */
    static List<int[]> wrap(String text, float widthPx, float textSizePx, Measure measure) {
        List<int[]> lines = new ArrayList<>();
        int n = text.length();
        int paraStart = 0;
        boolean lastWasBlank = false;
        while (paraStart <= n) {
            int nl = text.indexOf('\n', paraStart);
            int paraEnd = (nl < 0) ? n : nl;
            String para = text.substring(paraStart, paraEnd);
            if (para.trim().isEmpty()) {
                // 空段：只留一个空行。原文里的多个空行（"甲\n\n\n\n乙"）属排版噪声，
                // 全留着会变成半屏空白，读者以为书断页了。
                if (!lines.isEmpty() && !lastWasBlank) {
                    lines.add(new int[]{paraEnd, paraEnd});
                    lastWasBlank = true;
                }
            } else {
                int p = 0;
                while (p < para.length()) {
                    int take = fittingPrefix(para, p, widthPx, textSizePx, measure);
                    int s = paraStart + p;
                    int e = paraStart + p + take;
                    lines.add(new int[]{s, e});
                    lastWasBlank = false;
                    p += take;
                }
                // 段末空行（段间距）
                if (paraEnd < n) {
                    lines.add(new int[]{paraEnd, paraEnd});
                    lastWasBlank = true;
                }
            }
            if (nl < 0) break;
            paraStart = nl + 1;
        }
        if (lastWasBlank) lines.remove(lines.size() - 1);
        if (lines.isEmpty()) lines.add(new int[]{0, 0});
        return lines;
    }

    /**
     * 从 {@code from} 开始，这一行最多能放多少个字符。
     *
     * <p>先按宽度贪心取到一个超宽的点，再按中文断行规则回退一两个字符。
     */
    static int fittingPrefix(String para, int from, float widthPx, float textSizePx, Measure measure) {
        int n = para.length();
        if (from >= n) return 0;

        // 英文单词优先：若 Measure 提供 O(L) breakText，先一步拿到最大前缀再回退到完整词边界
        int i = from;
        int first = NovelCharacters.next(para, from);
        int fastCount = measure.breakText(para, from, n, widthPx, textSizePx);
        if (fastCount >= 0) {
            int fitEnd = NovelCharacters.boundary(para, from, Math.min(n, from + fastCount));
            if (fitEnd < n && fitEnd > from
                    && isAsciiWordChar(para.charAt(fitEnd))
                    && isAsciiWordChar(para.charAt(fitEnd - 1))) {
                int wordStart = fitEnd;
                while (wordStart > from && isAsciiWordChar(para.charAt(wordStart - 1))) wordStart--;
                if (wordStart > from) fitEnd = wordStart;
            }
            i = Math.max(first, fitEnd);
        } else {
            while (i < n) {
                // 取「下一个词」
                int wordStart = i;
                int wordEnd = NovelCharacters.next(para, i);
                int lastFit = from;
                boolean fits = measure.width(para.substring(from, wordEnd), textSizePx) <= widthPx;
                if (isAsciiWordChar(para.charAt(i))) {
                    while (fits && wordEnd < n && isAsciiWordChar(para.charAt(wordEnd))) {
                        lastFit = wordEnd;
                        wordEnd = NovelCharacters.next(para, wordEnd);
                        fits = measure.width(para.substring(from, wordEnd), textSizePx) <= widthPx;
                    }
                }
                if (fits) {
                    i = wordEnd;
                    continue;
                }
                // 整词放不下：退回到 wordStart 收行；若一个字都没放，硬放这一个单位
                if (wordStart > from) {
                    i = wordStart;
                    break;
                }
                // 单单位就超宽（超长英文串/超大字号）：逐字符切一个
                i = Math.max(first, lastFit);
                break;
            }
        }
        int take = i - from;
        if (take <= 0) take = first - from;

        // ---- 行首避头点：这一行末尾的断点不能刚好把标点推到下一行行首 ----
        while (from + take > first && from + take < n
                && NO_LINE_START.indexOf(para.charAt(from + take)) >= 0) {
            take = previousBoundary(para, from, from + take) - from;
        }
        // ---- 行尾避尾点：开括号/开引号不留行尾 ----
        while (from + take > first && NO_LINE_END.indexOf(para.charAt(from + take - 1)) >= 0) {
            take = previousBoundary(para, from, from + take) - from;
        }
        // ---- 行尾空格不收 ----
        // 贪心宽度会把行末空格也算进这一行（"hello " 刚好塞满时），
        // 下一行又从下一个字符开始 —— 结果是这一行末尾吊着一个看不见的空格，
        // 英文段落里每行都少排一点。裁掉它，宽度由下一行重新累计。
        while (from + take > first && para.charAt(from + take - 1) == ' ') take = previousBoundary(para, from, from + take) - from;
        return take;
    }

    private static int previousBoundary(String text, int from, int end) {
        int prev = from;
        for (int p = from; p < end; p = NovelCharacters.next(text, p)) prev = p;
        return prev;
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '\'' || c == '-';
    }

    /**
     * 把按 {@link Result} 分出来的屏还原成字符串。
     *
     * <p>只给测试用：真机上每屏是「从 start 到 end 画出来」，
     * 而这个方法证明「拼起来一字不差」。
     */
    static String joinAll(String text, Result r) {
        StringBuilder sb = new StringBuilder();
        for (Page p : r.pages) {
            if (p.start >= p.end) continue;
            sb.append(text, p.start, p.end);
        }
        return sb.toString();
    }

    // ============================================================
    //  连续滚动的换算（1.24.0）
    // ============================================================

    /**
     * 第 {@code p} 屏的第一行下标（越界自动夹到合法范围）。
     *
     * <h3>为什么「分页」在连续滚动模式下还要留着</h3>
     * 1.24.0 起正文改成上下连续滚动，一屏一屏的「页」在视觉上已经不存在了。
     * 但它**不能删**——三件东西还挂在上面：
     * <ol>
     *   <li>{@link Prefs#setProgress} 存的是「第几屏 / 总屏数 / 屏内比例」，
     *       删了页概念，老的阅读进度全部作废；</li>
     *   <li>「已读」判定靠「当前屏是不是末屏」；</li>
     *   <li>底部「屏 X / Y」要给用户一个位置感。</li>
     * </ol>
     * 所以页在连续滚动下变成**虚拟屏**：按「一屏高度能放几行」切，
     * 滚动位置换算成行号后反查它属于哪一屏。换算全在这两个纯函数里，
     * 于是 PC 上能直接测，不必装机看。
     */
    static int pageLineFirst(Result r, int p) {
        if (r == null || r.pages.isEmpty()) return 0;
        int i = Math.max(0, Math.min(r.pages.size() - 1, p));
        return r.pages.get(i).lineFirst;
    }

    /**
     * 当前屏号，并把「已经读到章末」这种情况钉到末屏。
     *
     * <h3>为什么必须单独一条（1.24.1 修）</h3>
     * 只按「视口顶部那一行属于哪一屏」算，**末屏永远轮不到**：
     * 滚动上限是「内容高 − 一屏高」，此刻视口顶部只能停在
     * {@code 总行数 − 一屏行数} 那一行；而末屏起始行是
     * {@code floor(总行数/每屏行数) × 每屏行数}。两者只有在总行数正好是
     * 每屏行数的整数倍时才重合。举个真实例子：40 行、每屏 15 行
     * → 3 屏（[0,14] [15,29] [30,39]），到底时顶部在第 25 行，判出来是第 2 屏。
     * 于是「翻到最后一页读完了」界面上写着 {@code 2 / 3}，书架里写着「读至 67%」。
     *
     * <p>判据换成「视口**底部**是否已经够到章末」：够到了就说明这一章的
     * 最后一行已经在屏幕上，读者的确读完了，此时报末屏才是事实。
     *
     * @param atChapterEnd 视口底部是否已到达本章末尾
     */
    static int pageAtLine(Result r, int line, boolean atChapterEnd) {
        if (r == null || r.pages.isEmpty()) return 0;
        if (atChapterEnd) return r.pages.size() - 1;
        return pageAtLine(r, line);
    }

    /**
     * 给了行下标，反查它属于第几屏（二分，O(log n)）。
     *
     * <p>⚠️ 判据是「<b>第一行下标 ≤ 给定行</b> 的最后一屏」，不是「区间包含」：
     * 屏之间的行号是连续的（{@code lineFirst} 逐个递增），但「给定行」可能落在
     * 两屏交界的一行上，用区间包含会跳屏。这里跟 {@code NovelTextView} 里
     * 「滚到哪一行就算哪一屏」的口径一致。
     *
     * <p>不带 {@code atChapterEnd} 的这条是**纯行号口径**，只该用在「我确实只想
     * 知道这一行落在哪一屏」的场合（测试、按行定位）。想拿屏号报给用户，
     * 一律走带 {@code atChapterEnd} 的那条重载——否则末屏永远轮不到。
     */
    static int pageAtLine(Result r, int line) {
        if (r == null || r.pages.isEmpty()) return 0;
        int lo = 0, hi = r.pages.size() - 1, best = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (r.pages.get(mid).lineFirst <= line) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }
}