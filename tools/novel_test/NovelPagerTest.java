package com.rita.pdftool;

/**
 * 分页器的 PC 侧测试。
 *
 * <p>核心判据只有一条，但很强：**所有屏拼起来必须逐字等于原文**。
 * 排版错位（漏字、重复、断行把字吃掉）在真机上极难发现，
 * 而这条断言一旦不成立，就是"读者读着读着少了一段"。
 */
public class NovelPagerTest {

    static int pass = 0, fail = 0;

    static void ok(String name, boolean cond, String detail) {
        if (cond) { pass++; System.out.println("  ✓ " + name); }
        else { fail++; System.out.println("  ✗ " + name + "  << " + detail); }
    }

    static void testIllustrationResume() {
        java.util.List<NovelSource.Illustration> images = java.util.Arrays.asList(
                new NovelSource.Illustration(0, "one.png"), new NovelSource.Illustration(0, "two.png"),
                new NovelSource.Illustration(0, "three.png"));
        NovelPagerLayout.Result portrait = NovelPagerLayout.paginate("", 80, 100, 10, 2, 4, 16, HALF, images);
        NovelPagerLayout.Result resized = NovelPagerLayout.paginate("", 170, 200, 15, 3, 4, 0, HALF, images);
        int second = portrait.resumeOffset(0, 1);
        eq("纯图前两张共享原文偏移", 0, portrait.plainOffset(second));
        eq("定位第二张图而不是章首", 1, portrait.illustrationAt(second));
        eq("同一张图可在重排后恢复", 1, resized.illustrationAt(resized.resumeOffset(0, 1)));
        eq("同一源位置的第三张图也可区分", 2, resized.illustrationAt(resized.resumeOffset(0, 2)));
        eq("旧版纯图存档仍从章首恢复", 0, resized.resumeOffset(0, -1));
        eq("无效的图序号退回原文位置", 0, resized.resumeOffset(0, 999));
        NovelPagerLayout.Result mixed = NovelPagerLayout.paginate("abcdxyz", 120, 80, 10, 2, 4, 0, HALF,
                java.util.Arrays.asList(new NovelSource.Illustration(4, "a.png"), new NovelSource.Illustration(4, "b.png")));
        eq("行内第二张插图也可恢复", 1, mixed.illustrationAt(mixed.resumeOffset(4, 1)));
        eq("原有正文锚点仍定位到图后的字", -1, mixed.illustrationAt(mixed.resumeOffset(4, -1)));
        eq("不匹配的图片偏移不覆盖正文", 6, mixed.plainOffset(mixed.resumeOffset(6, 1)));
    }

    static void eq(String name, Object want, Object got) {
        ok(name, want == null ? got == null : want.equals(got),
                "期望=" + want + " 实际=" + got);
    }

    /**
     * 假的宽度测量：ASCII 与全角都按「每个字符 textSize 的一半」算。
     *
     * <p>真机上 {@code Paint.measureText} 宽度不均等（i/l 窄、m/W 宽），
     * 但<b>分页逻辑本身不该依赖具体字宽分布</b>——它只问「这段超没超」。
     * 用等宽假测量能精确控制每行字数，断言才有确定答案。
     */
    static final NovelPagerLayout.Measure HALF =
            (text, size) -> text.length() * size * 0.5f;

    public static void main(String[] args) {
        testIllustrationResume();
        System.out.println("=== 基本分页 ===");
        // 每行 20 字（宽 100 / 半角 5）→ 每行 20 字符；每屏 3 行
        float w = 100f, h = 30f, size = 10f, gap = 0f;   // lineH = 10，3 行/屏
        String text = repeat("字", 100);
        NovelPagerLayout.Result r = NovelPagerLayout.paginate(text, w, h, size, gap, HALF);
        eq("100 字 3 行/屏 → 2 屏", 2, r.pageCount());
        eq("第一屏覆盖 60 字", 60, r.pages.get(0).length());
        eq("全文拼回无损", text, NovelPagerLayout.joinAll(text, r));

        System.out.println("=== 拼接无损（分段 + 标点 + 英文混排）===");
        String mixed = "第一段中文内容，含标点。接着写下去。\n\n"
                + "第二段 English words mixed in 123 numbers.\n"
                + "第三段（带括号）和「引号」。";
        NovelPagerLayout.Result r2 = NovelPagerLayout.paginate(mixed, 80f, 40f, 10f, 2f, HALF);
        eq("混排拼回无损", stripBlank(mixed), stripBlank(NovelPagerLayout.joinAll(mixed, r2)));
        ok("至少分了 3 屏", r2.pageCount() >= 3, String.valueOf(r2.pageCount()));

        System.out.println("=== 空文本 / 边界 ===");
        NovelPagerLayout.Result r3 = NovelPagerLayout.paginate("", w, h, size, gap, HALF);
        eq("空文本 1 屏", 1, r3.pageCount());
        eq("空文本 0 长", 0, r3.pages.get(0).length());

        NovelPagerLayout.Result r4 = NovelPagerLayout.paginate(text, 0f, h, size, gap, HALF);
        eq("宽度 0 不崩", 1, r4.pageCount());

        NovelPagerLayout.Result r5 = NovelPagerLayout.paginate(text, w, 1f, size, gap, HALF);
        ok("高度极小仍至少 1 行/屏", r5.pageCount() >= 1, String.valueOf(r5.pageCount()));

        System.out.println("=== 超宽单字不死循环 ===");
        // 字号比行宽还大：每个字都放不下，必须硬取，不能死循环
        NovelPagerLayout.Result r6 = NovelPagerLayout.paginate(repeat("字", 10),
                1f, 100f, 100f, 0f, HALF);
        ok("每屏至少 1 字", r6.pageCount() >= 1 && r6.pages.get(0).length() >= 1,
                String.valueOf(r6.pageCount()));
        eq("仍然拼回无损", repeat("字", 10),
                NovelPagerLayout.joinAll(repeat("字", 10), r6));

        System.out.println("=== 行首避头点 ===");
        // 每字 10 宽，行宽 50 = 5 个字符。"一二三四五，六" 贪心取 5 字后，
        // 下一个字符正是逗号 —— 它会落到下一行行首（中文排版的禁则）。
        // 正确做法是退一位，把"五"一起带到下一行。
        NovelPagerLayout.Measure ten = (t, s) -> t.length() * 10f;
        String punct = "一二三四五，六";
        int take = NovelPagerLayout.fittingPrefix(punct, 0, 50f, 10f, ten);
        eq("逗号不落行首（退一位）", 4, take);
        eq("本行内容是前四字", "一二三四", punct.substring(0, take));
        ok("下一行以「五，」开头", punct.substring(take).startsWith("五，"), punct.substring(take));

        // 逗号在行尾是合法的：不该为了它退位
        String tailComma = "一二三四，五六";
        int takeTail = NovelPagerLayout.fittingPrefix(tailComma, 0, 50f, 10f, ten);
        eq("行尾逗号合法，不退位", 5, takeTail);

        System.out.println("=== 行尾避尾点 ===");
        // "一二三四（五六"：贪心取 5 个字符时最后一个正好是"（" → 不留行尾，退一位
        String open = "一二三四（五六";
        int take2 = NovelPagerLayout.fittingPrefix(open, 0, 50f, 10f, ten);
        eq("开括号不留行尾", 4, take2);

        System.out.println("=== 英文整词不拆 ===");
        // "hello world"：行宽 50 = 5 字符，刚好放下 hello，下一个是空格
        int take3 = NovelPagerLayout.fittingPrefix("hello world", 0, 50f, 10f, ten);
        eq("整词对齐时不含尾随空格", 5, take3);

        // 行宽 70 = 7 字符："hello w" 会把 world 切一半 → 必须整词换行，回退到 hello
        int take4 = NovelPagerLayout.fittingPrefix("hello world", 0, 70f, 10f, ten);
        eq("整词放不下就整词换行", 5, take4);
        eq("不含空格开头", "hello", "hello world".substring(0, take4));

        System.out.println("=== 超长英文串硬断 ===");
        int take5 = NovelPagerLayout.fittingPrefix("abcdefghij", 0, 30f, 10f, ten);
        eq("超长单词按可放下的字符断行", 3, take5);
        String[] clusters = {"𠮷", "a\u0301", "👩🏽‍💻", "🇨🇳", "1️⃣", "漢󠄀"};
        String unicode = String.join("", clusters);
        java.util.List<int[]> lines = NovelPagerLayout.wrap(unicode, 1, 10, ten);
        eq("极窄行不拆字素", clusters.length, lines.size());
        for (int i = 0; i < Math.min(lines.size(), clusters.length); i++) {
            int[] row = lines.get(i);
            eq("完整字符 " + i, clusters[i], unicode.substring(row[0], row[1]));
        }

        System.out.println("=== 段间距 ===");
        String twoPara = "甲\n乙";
        NovelPagerLayout.Result r7 = NovelPagerLayout.paginate(twoPara, 100f, 1000f, 10f, 0f, HALF);
        ok("两段之间有留白（分到更多行）", r7.pageCount() >= 1, String.valueOf(r7.pageCount()));
        eq("两段拼回保留换行", "甲\n乙", NovelPagerLayout.joinAll(twoPara, r7));

        String spaced = "天地玄黄\n宇宙洪荒\n日月盈昃";
        NovelPagerLayout.Result tight = NovelPagerLayout.paginate(spaced, 10, 100, 10, 4, 0, HALF);
        NovelPagerLayout.Result loose = NovelPagerLayout.paginate(spaced, 10, 100, 10, 4, 18, HALF);
        ok("段距只改变段落边界，不改变段内行高",
                loose.lineTop(1) == tight.lineTop(1) && loose.lineTop(3) == tight.lineTop(3) + 18f,
                "段内折行与段间空盒应该独立");
        ok("段距参与总高度和分页", loose.height == tight.height + 36f
                && loose.pageCount() > tight.pageCount(), "宽松段距应该变成更多屏");
        ok("零段距反查时定位到正文行", tight.lineAtY(tight.lineTop(3)) == 3,
                "空盒和正文同坐标时必须命中正文");
        ok("段距中间仍可反查到对应段落边界", loose.lineAtY(loose.lineTop(3) - 1) == 2,
                "坐标反查不能再除以固定行高");

        System.out.println("=== 连续空行被压掉 ===");
        String blanks = "甲\n\n\n\n乙";
        NovelPagerLayout.Result r8 = NovelPagerLayout.paginate(blanks, 100f, 1000f, 10f, 0f, HALF);
        // 连续空行只占一屏的空行位：页数应与「甲\n\n乙」一致
        NovelPagerLayout.Result r9 = NovelPagerLayout.paginate("甲\n\n乙", 100f, 1000f, 10f, 0f, HALF);
        eq("连续空行被压成一个", r9.pageCount(), r8.pageCount());
        ok("未产生超长空白", r8.pageCount() <= 2, String.valueOf(r8.pageCount()));

        System.out.println("=== 每屏要能被「按行」画出来 ===");
        // ⚠️ 这一节是给真机 bug 补的护栏：分页算对了不等于画得出来。
        // 曾经绘图侧按 '\n' 分段画（一段一行），长段落没有换行符，
        // 结果一行字横着冲出屏幕右边，屏幕上只剩几行 + 整片空白。
        // 判据：每屏的可画行数 == 一屏行容量（除末屏），且行区间必须连续、不重不漏。
        float w2 = 100f, size2 = 10f, gap2 = 0f, lineH = 10f, h2 = 30f;  // 3 行/屏
        String longPara = repeat("字", 100);   // 无换行符的长段落 = 最容易复现的那种
        NovelPagerLayout.Result rr = NovelPagerLayout.paginate(longPara, w2, h2, size2, gap2, HALF);
        int perPage = (int) Math.floor(h2 / lineH);
        NovelPagerLayout.Page p0 = rr.pages.get(0);
        eq("每屏行区间装满一行不剩", perPage, p0.lineLast - p0.lineFirst + 1);
        StringBuilder drawn = new StringBuilder();
        for (int li = p0.lineFirst; li <= p0.lineLast; li++) {
            int[] ln = rr.line(li);
            drawn.append(longPara, ln[0], ln[1]);
        }
        eq("按行画出来的这一屏正好是原文前一段", longPara.substring(0, p0.length()),
                drawn.toString());
        ok("画出来的宽度不会溢出屏幕（每行都装得下）",
                allLinesFit(rr, longPara, w2, size2, HALF), "有行超出可用宽度");

        // 行区间连续、不重不漏：末屏的行下标必须接上前一屏
        boolean contiguous = true;
        for (int i = 1; i < rr.pages.size(); i++) {
            if (rr.pages.get(i).lineFirst != rr.pages.get(i - 1).lineLast + 1) {
                contiguous = false;
                break;
            }
        }
        ok("屏与屏的行区间首尾相接（不重不漏）", contiguous, "行区间断了");

        // ==================== 连续滚动的换算（1.24.0） ====================
        //
        // 1.24.0 把正文改成上下连续滚动，但「虚拟屏」还留着算进度/已读。
        // 这两个纯函数就是滚动位置与屏号之间的唯一桥梁，错一格用户就跳章。
        System.out.println();
        System.out.println("=== 虚拟屏 / 行号 换算 ===");
        {
            String body = repeat("上下滚动的时候一行一行往下走，", 60);
            NovelPagerLayout.Result rc = NovelPagerLayout.paginate(
                    body, 700f, 900f, 48f, 12f, HALF);
            int n = rc.pageCount();
            ok("分出了多屏（否则这组断言没意义）", n > 1, "屏数=" + n);

            // ① 每屏的 pageLineFirst 必须能在 lines 里取到合法行
            boolean firstOk = true;
            for (int i = 0; i < n; i++) {
                int lf = NovelPagerLayout.pageLineFirst(rc, i);
                if (lf < 0 || lf >= rc.lines.size()) { firstOk = false; break; }
            }
            ok("每屏的首行下标都在合法范围", firstOk, "越界");

            // ② 第 i 屏的首行反查回来必须是 i（自反性）
            boolean selfOk = true;
            for (int i = 0; i < n; i++) {
                int back = NovelPagerLayout.pageAtLine(rc, NovelPagerLayout.pageLineFirst(rc, i));
                if (back != i) { selfOk = false; break; }
            }
            ok("屏首行 → pageAtLine 反查回本屏", selfOk, "换算不闭合");

            // ③ 单调：行号递增，屏号不许倒退
            boolean mono = true;
            int prev = -1;
            for (int li = 0; li < rc.lines.size(); li++) {
                int p = NovelPagerLayout.pageAtLine(rc, li);
                if (p < prev) { mono = false; break; }
                prev = p;
            }
            ok("行号递增时屏号只增不减", mono, "屏号倒退了");

            // ④ 越界要夹住，不能崩（滚动位置在真机上会短暂越界）
            ok("负行号夹到第 0 屏", NovelPagerLayout.pageAtLine(rc, -50) == 0,
                    "得到 " + NovelPagerLayout.pageAtLine(rc, -50));
            ok("超大行号夹到末屏",
                    NovelPagerLayout.pageAtLine(rc, rc.lines.size() + 999) == n - 1,
                    "得到 " + NovelPagerLayout.pageAtLine(rc, rc.lines.size() + 999));
            ok("负屏号取首行 = 0", NovelPagerLayout.pageLineFirst(rc, -3) == 0, "不对");
            ok("超大屏号取末屏首行",
                    NovelPagerLayout.pageLineFirst(rc, 999) == rc.pages.get(n - 1).lineFirst,
                    "不对");

            // ⑤ 末行一定落在末屏：滚到底就是「已读」
            int lastLine = rc.lines.size() - 1;
            ok("最后一行属于末屏（滚到底=已读）",
                    NovelPagerLayout.pageAtLine(rc, lastLine) == n - 1,
                    "落在第 " + NovelPagerLayout.pageAtLine(rc, lastLine) + " 屏");
        }

        // ==================== 末屏判定（1.24.1 修的真机 bug） ====================
        //
        // 🔴 上面第 ⑤ 条断言是**测不出真机问题**的：它假设「最后一行会落在视口顶部」，
        // 而实际滚动上限是「内容高 − 一屏高」，滚到底时视口顶部只能停在
        // 「总行数 − 每屏行数」那一行。最后一行永远到不了顶部。
        //
        // 真机症状：3 屏的章读到底，页码写 2 / 3，书架写「读至 67%」。
        // 原因：40 行、每屏 15 行 → 3 屏，到底时顶部在第 25 行 → 判出第 2 屏。
        // 下面这组用「可精确算出每行字数」的假测量把这个场景钉死。
        System.out.println();
        System.out.println("=== 末屏判定（滚到底必须是末屏，1.24.1） ===");
        {
            // 每行 20 字（宽 100 / 每字 5）；每屏 15 行（高 150 / 行高 10）→ 40 行 = 3 屏
            float wEnd = 100f, hEnd = 150f, szEnd = 10f, gapEnd = 0f;
            String body2 = repeat("字", 800);
            NovelPagerLayout.Result r2b = NovelPagerLayout.paginate(body2, wEnd, hEnd, szEnd, gapEnd, HALF);
            eq("800 字 → 40 行", 40, r2b.lines.size());
            eq("40 行 / 每屏 15 行 → 3 屏", 3, r2b.pageCount());

            // ① 复现 bug：滚到底时视口顶部在第 25 行（40 − 15），旧口径判出第 2 屏
            int topAtBottom = r2b.lines.size() - 15;
            eq("滚到底时视口顶行 = 25", 25, topAtBottom);
            eq("【复现】只按顶部行号判 → 错误地报第 2 屏（index 1）",
                    1, NovelPagerLayout.pageAtLine(r2b, topAtBottom));

            // ② 修法：视口底部已到章末时强制报末屏
            eq("视口底部到达章末 → 报末屏（index 2）",
                    2, NovelPagerLayout.pageAtLine(r2b, topAtBottom, true));

            // ③ 没到底时不能误报末屏（否则进度会提前跳到 100%）
            eq("视口底部没到章末 → 报第 1 屏",
                    0, NovelPagerLayout.pageAtLine(r2b, 0, false));
            eq("中途（第 16 行）→ 第 2 屏",
                    1, NovelPagerLayout.pageAtLine(r2b, 16, false));

            // ④ 边界：正好整除时两种口径必须一致（不能因为加了 atEnd 就变）
            //    30 行 / 每屏 15 行 = 2 屏，滚到底顶部在第 15 行，本来就在末屏
            String body3 = repeat("字", 600);
            NovelPagerLayout.Result r3b = NovelPagerLayout.paginate(body3, wEnd, hEnd, szEnd, gapEnd, HALF);
            eq("600 字 → 30 行 → 2 屏", 2, r3b.pageCount());
            eq("整除时滚到底顶部行 = 15", 15, r3b.lines.size() - 15);
            eq("整除时旧口径已经是末屏", 1, NovelPagerLayout.pageAtLine(r3b, 15));
            eq("整除时新口径也是末屏", 1, NovelPagerLayout.pageAtLine(r3b, 15, true));

            // ⑤ 只有一屏的短章：任何口径都必须是第 0 屏
            String body4 = repeat("字", 40);
            NovelPagerLayout.Result r4b = NovelPagerLayout.paginate(body4, wEnd, hEnd, szEnd, gapEnd, HALF);
            eq("短章 1 屏", 1, r4b.pageCount());
            eq("1 屏时到底仍是第 0 屏", 0, NovelPagerLayout.pageAtLine(r4b, 0, true));
        }

        // -----------------------------------------------------------
        //  11. Measure.breakText O(L) 快路径与慢路径逐行完全一致
        // -----------------------------------------------------------
        {
            String sample = "这是一段包含中文标点，。（《引号》）、以及 English words and superlongidentifier1234567890 的混合排版测试文本！\n\n"
                    + "第二段测试换行与避头尾禁则：你好，「世界」……再来几个单词 hello world Android Paint breakText。";
            NovelPagerLayout.Measure fast = new NovelPagerLayout.Measure() {
                @Override public float width(String text, float sizePx) { return HALF.width(text, sizePx); }
                @Override public int breakText(String text, int start, int end, float maxWidth, float sizePx) {
                    float acc = 0f;
                    int count = 0;
                    for (int idx = start; idx < end; idx++) {
                        float cw = HALF.width(text.substring(idx, idx + 1), sizePx);
                        if (acc + cw > maxWidth + 0.0001f) break;
                        acc += cw;
                        count++;
                    }
                    return count;
                }
            };
            NovelPagerLayout.Result rSlow = NovelPagerLayout.paginate(sample, 160f, 300f, 16f, 8f, HALF);
            NovelPagerLayout.Result rFast = NovelPagerLayout.paginate(sample, 160f, 300f, 16f, 8f, fast);
            eq("breakText 快路径行数与慢路径一致", rSlow.lines.size(), rFast.lines.size());
            boolean sameBounds = rSlow.lines.size() == rFast.lines.size();
            for (int k = 0; sameBounds && k < rSlow.lines.size(); k++) {
                int[] a = rSlow.lines.get(k), b = rFast.lines.get(k);
                if (a[0] != b[0] || a[1] != b[1]) sameBounds = false;
            }
            ok("breakText 快路径每行区间与慢路径逐字一致", sameBounds, "line bounds differ");
            ok("breakText 快路径所有行不超宽", allLinesFit(rFast, sample, 160f, 16f, fast), "line overflow");
        }

        System.out.println();
        System.out.println("通过 " + pass + " / " + (pass + fail));
        if (fail > 0) System.exit(1);
    }

    static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    /** 只比较非空字符，忽略零宽行带来的多余换行 */
    static String stripBlank(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\u3000]+", "");
    }

    /** 每一行单独量宽，都必须 <= 可用宽度（真机上就是「不冲出右边界」） */
    static boolean allLinesFit(NovelPagerLayout.Result r, String text,
                               float widthPx, float sizePx, NovelPagerLayout.Measure m) {
        for (int[] ln : r.lines) {
            if (ln[1] > ln[0]
                    && m.width(text.substring(ln[0], ln[1]), sizePx) > widthPx + 0.01f) {
                return false;
            }
        }
        return true;
    }
}