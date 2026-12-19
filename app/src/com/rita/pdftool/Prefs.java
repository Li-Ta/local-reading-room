package com.rita.pdftool;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 阅读设置与最近记录（纯 SharedPreferences，不依赖 AndroidX） */
public class Prefs {

    private static final String NAME = "settings";
    /**
     * 有进度记录的路径索引（1.14.15）。
     *
     * <p>它是**数据**不是设置：不进 {@code PREF_KEYS} 白名单，
     * 「恢复默认设置」不该把它清掉；「清空阅读记录」会清。
     */
    private static final String KEY_PROGRESS_INDEX = "pgidx";
    // 旧版 pgidx 只保留 500 条。新记录按散列单独保存原路径，翻页不用重写整张索引。
    private static final String PATH_PREFIX = "pgpath_";
    private static SharedPreferences sp;
    /** Application Context（init 时存下），给需要「本应用私有目录」判定的地方用 */
    private static Context app;

    /**
     * 进度写盘计数（1.21.4）。
     *
     * <p>给列表页判断「我画出去的那些百分比过期了没有」。原来漫画「最近」
     * 靠 {@code comic_recent} 串变化来决定重画，可**读完一本已经在最近里的书，
     * 那个串根本不会变**——于是卡片上一直挂着打开前的「读至 12%」。
     * 这里每次真正写进度就 +1，列表记住自己渲染时的值，对不上就重画。
     *
     * <p>只在本进程内有意义：进程重建时归零，而那时列表本来就要整份重建。
     */
    private static volatile int progressSeq;

    /** 进度写盘计数（见 {@link #progressSeq}）；只增不减，不落盘 */
    public static int progressVersion() { return progressSeq; }

    // ---------- 排序方式 ----------
    public static final int SORT_NAME = 0;      // 文件名（自然序）
    public static final int SORT_TIME = 1;      // 修改时间（新→旧）
    public static final int SORT_SIZE = 2;      // 文件大小（大→小）
    public static final int SORT_READ = 3;      // 最近阅读（近→远，没读过的排最后）

    public static synchronized void init(Context c) {
        if (sp == null) {
            app = c.getApplicationContext();
            SharedPreferences created = app.getSharedPreferences(NAME, Context.MODE_PRIVATE);
            sp = created;
            purgeRemovedStores();
            migrateExcludedOnce();
            initSeenAtBaseline();
        }
    }

    /** 保留旧版已有的截止时间，之后不再随退出推进。新安装不把整库标新。 */
    private static void initSeenAtBaseline() {
        if (sp.contains("seen_at")) return;
        sp.edit().putLong("seen_at", System.currentTimeMillis()).apply();
    }

    /**
     * 1.19.1：收藏与书签功能已彻底删除，把旧版本留下的键清掉。
     *
     * <p>不这么做的话，「fav / comic_fav / bmidx / bm_*」会一直躺在
     * SharedPreferences 里——界面上看不到，但每次冷启动都要整份解析。
     * 用一次性标记避免每次启动都遍历全部键。
     */
    private static void purgeRemovedStores() {
        purgeRemovedFeatures();
        purgeNonPdfRecent();
    }

    /** 1.19.1：收藏 / 书签 / 已删筛选档位的旧键。 */
    private static void purgeRemovedFeatures() {
        if (sp.getBoolean("purged_fav_bm", false)) return;
        SharedPreferences.Editor e = sp.edit();
        e.remove("fav").remove("comic_fav").remove("bmidx")
                .remove("folder_filter")     // 1.14.14~1.17.5 的「全部」筛选档位
                .remove("home_layout_fav");  // 1.13.x~1.19.1 的收藏页排布
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("bm_")) e.remove(k);
        }
        e.putBoolean("purged_fav_bm", true).apply();
    }

    /**
     * 1.21.3：把旧版本混进书架「最近」的漫画（压缩包 / 图片文件夹）清掉。
     *
     * <p>1.21.2 起读取时会过滤，但记录本身还占着「最近 N 条」的名额；
     * 这里只做一次，之后由 {@code HomeView.pushRecent} 把住写入端。
     */
    private static void purgeNonPdfRecent() {
        if (sp.getBoolean("purged_recent_nonpdf", false)) return;
        List<String> kept = new ArrayList<>();
        for (String p : splitPathList(sp.getString("recent", ""))) {
            if (Util.isPdfName(p)) kept.add(p);
        }
        sp.edit().putString("recent", joinPathList(kept))
                .putBoolean("purged_recent_nonpdf", true).apply();
    }

    /** 应用 Context（init 之后有效）。漫画索引等基础设施要拿 cacheDir。 */
    public static Context appContext() { return app; }

    // ---------- 阅读设置 ----------
    /** Only appearance changes; no document, history, font or permission keys are touched. */
    private static final String DEFAULT_UI_PRESET = "grove";
    public static String getUiPreset() { return sp.getString("ui_preset", DEFAULT_UI_PRESET); }
    public static void setUiPreset(String id) { sp.edit().putString("ui_preset", id).apply(); }
    static void resetAppearance() { sp.edit().remove("ui_preset").remove("auto_night").remove("dark").apply(); }

    public static boolean isDark()          { return sp.getBoolean("dark", false); }
    public static void setDark(boolean v)   { sp.edit().putBoolean("dark", v).apply(); }

    public static boolean isVertical()         { return sp.getBoolean("vertical", true); }
    public static void setVertical(boolean v)  { sp.edit().putBoolean("vertical", v).apply(); }

    public static boolean isKeepOn()           { return sp.getBoolean("keepon", false); }
    public static void setKeepOn(boolean v)    { sp.edit().putBoolean("keepon", v).apply(); }

    // 「音量键翻页」（volume 键）已于 1.14.5 移除。
    //
    // 移除理由不是不好用，是**它跟系统的音量条抢同一组按键**：吞掉 onKeyDown
    // 只能挡住 Activity 拿到的事件，系统音量条走的是另一条路（AudioService
    // 的按键连发处理），于是每按一次翻页，音量条也跟着闪一下。
    // 想在应用层干净地屏蔽，得申请音频焦点并接管音量流——那是拿阅读器的
    // 职责去管系统音量，越界了。翻页本来就有横向滑动、底栏按钮、进度条、
    // 总览、跳页五条路，不缺这一条，于是这组按键让回给系统。
    //
    // ⚠️ 键从 PREF_KEYS 白名单里一并删掉：留着的话
    // ResetDefaultsTest 的「白名单里的键都在 Prefs.java 里真实存在」会红。

    public static int getRecentCount()        { return sp.getInt("recent_count", 50); }
    public static void setRecentCount(int v)  { sp.edit().putInt("recent_count", v).apply(); }

    // ---------- 「最近」页的在读 / 已读筛选（1.13.0）----------
    public static final int RECENT_READING = 0;   // 在读（有进度但没读完）
    public static final int RECENT_FINISHED = 1;  // 已读完
    public static final int RECENT_ALL = 2;       // 不筛

    /**
     * 上次选的那个筛选。
     *
     * <p>默认「全部」而不是「在读」：升级上来的人习惯的是「最近 = 我打开过的
     * 所有书」，默认就把一部分藏起来等于偷偷改了人家的列表。
     * 用户自己点过「在读」以后才记住，下次进来还是「在读」。
     */
    public static int getRecentFilter() {
        int v = sp.getInt("recent_filter", RECENT_ALL);
        return (v < RECENT_READING || v > RECENT_ALL) ? RECENT_ALL : v;
    }

    public static void setRecentFilter(int v) {
        sp.edit().putInt("recent_filter", v).apply();
    }

    // ---------- 阅读页设置 ----------

    /** 阅读亮度：0.2 ~ 1.0（1.0 = 不调暗） */
    public static float getBrightness() { return sp.getFloat("brightness", 1f); }
    public static void setBrightness(float v) {
        sp.edit().putFloat("brightness", Math.max(0.2f, Math.min(1f, v))).apply();
    }

    /** 夜间模式是否跟随系统 */
    public static boolean isAutoNight() { return sp.getBoolean("auto_night", false); }
    public static void setAutoNight(boolean v) { sp.edit().putBoolean("auto_night", v).apply(); }

    /** 自动裁白边（阅读时裁掉页面四周空白） */
    public static boolean isAutoCrop() { return sp.getBoolean("auto_crop", false); }
    public static void setAutoCrop(boolean v) { sp.edit().putBoolean("auto_crop", v).apply(); }

    /**
     * 夜间反色：把页面位图灰度反相（1.13.4）。
     *
     * <p>跟 {@link #isDark()}（深色阅读背景）是两件事：那个只换页面**外面**的底色，
     * 白纸还是白纸；这个才是把纸面翻过来，夜里不刺眼。
     *
     * <p>默认**关**。反色对**扫描件/彩色漫画**观感是改造性的（负片味），
     * 由用户自己决定要不要；纯文字的 PDF 才是它的主场。
     */
    public static boolean isNightInvert() { return sp.getBoolean("night_invert", false); }
    public static void setNightInvert(boolean v) { sp.edit().putBoolean("night_invert", v).apply(); }

    /** 漫画阅读页内直接播放 GIF / 动图 WebP（Android 9+；默认开启）。 */
    public static boolean isComicAnimAutoPlay() { return sp.getBoolean("comic_anim_autoplay", true); }
    public static void setComicAnimAutoPlay(boolean v) { sp.edit().putBoolean("comic_anim_autoplay", v).apply(); }

    /** 漫画阅读页单击图片（非中心工具栏呼出区）直接弹出大图查看并可保存（默认开启）。 */
    public static boolean isComicTapZoom() { return sp.getBoolean("comic_tap_zoom", true); }
    public static void setComicTapZoom(boolean v) { sp.edit().putBoolean("comic_tap_zoom", v).apply(); }

    /** TXT 小说正文净化规则（纯文本序列化配置，默认空即不启用）。 */
    public static String getNovelTxtCleaner() { return sp.getString("novel_txt_cleaner", ""); }
    public static void setNovelTxtCleaner(String v) { sp.edit().putString("novel_txt_cleaner", v == null ? "" : v).apply(); }

    /**
     * 把同目录下的同系列文件折叠成一条（1.9.2）。
     *
     * <p>默认**关闭**。理由：折叠靠文件名猜前缀，猜错会把不相关的
     * 文件强行归成一组。宁可默认平铺（所见即所得），由用户主动打开。
     */
    public static boolean isFoldSeries() { return sp.getBoolean("fold_series", false); }
    public static void setFoldSeries(boolean v) { sp.edit().putBoolean("fold_series", v).apply(); }

    // ============================================================
    //  页间距（1.14.12 / E6）
    // ============================================================

    /**
     * 纵向连续滚动时，页与页之间的间距。
     *
     * <p>原来写死 {@code vw * 0.02f}（见 PdfView.computeLayout），
     * 两类内容的需求正好相反：
     * <ul>
     *   <li><b>条漫/连页漫画</b> —— 想要 0 间距，让跨页的图接起来看；</li>
     *   <li><b>普通文档</b> —— 想要清楚的分隔，不然两页正文糊成一片。</li>
     * </ul>
     * 所以给 4 档，默认「标准」= 原来的 2%，老用户观感不变。
     *
     * <p>只存档位数字，具体比例在 PdfView.GAP_RATIO 里——以后调手感改那里即可。
     */
    public static int getPageGap() {
        int v = sp.getInt("page_gap", 1);
        return v < 0 ? 0 : (v > 3 ? 3 : v);
    }

    public static void setPageGap(int v) {
        sp.edit().putInt("page_gap", Math.max(0, Math.min(3, v))).apply();
    }

    /** 档位的中文名，给设置页与 toast 用 */
    public static String pageGapLabel(int v) {
        switch (v) {
            case 0: return "无间距（连页）";
            case 2: return "宽";
            case 3: return "很宽";
            default: return "标准";
        }
    }

    // ============================================================
    //  渲染质量档位（1.14.12 / F7）
    // ============================================================

    /**
     * 渲染质量：影响「位图宽度上限」与「预渲染页数」。
     *
     * <p>为什么需要：缩放/内存策略原来是固定的。低端机想要更跟手的翻页，
     * 高端机想要更锐利的放大——两者要的是相反的东西，一个默认值照顾不了。
     *
     * <p>档位语义（具体数值在 PdfView 的 quality* 方法里）：
     * <ul>
     *   <li><b>省内存</b> —— 位图按 1.5 倍视口取，预取少；老机器防 OOM。</li>
     *   <li><b>标准</b>（默认）—— 与 1.14.11 行为完全一致。</li>
     *   <li><b>高清</b> —— 位图按视口真实需求取（E1 修复后的策略），预取多。</li>
     * </ul>
     * ⚠️ 默认必须是「标准」：不能让升级本身改变现有用户的观感。
     */
    public static int getRenderQuality() {
        int v = sp.getInt("render_quality", 1);
        return v < 0 ? 0 : (v > 2 ? 2 : v);
    }

    public static void setRenderQuality(int v) {
        sp.edit().putInt("render_quality", Math.max(0, Math.min(2, v))).apply();
    }

    public static String renderQualityLabel(int v) {
        switch (v) {
            case 0: return "省内存";
            case 2: return "高清";
            default: return "标准";
        }
    }

    // ---------- 「更多」页分组折叠 ----------

    /** 某个分组是否展开（默认只展开常用的「阅读设置」） */
    public static boolean isSectionOpen(String key, boolean def) {
        return sp.getBoolean("sec_" + key, def);
    }

    public static void setSectionOpen(String key, boolean v) {
        sp.edit().putBoolean("sec_" + key, v).apply();
    }

    // ---------- 列表设置 ----------

    public static int getSortMode()      { return sp.getInt("sort_mode", SORT_NAME); }
    public static void setSortMode(int v){ sp.edit().putInt("sort_mode", v).apply(); }

    /** 是否在列表里显示阅读进度 */
    public static boolean isShowProgress()     { return sp.getBoolean("show_progress", true); }
    public static void setShowProgress(boolean v) { sp.edit().putBoolean("show_progress", v).apply(); }

    // ---------- 首页「最近」的排布方式 ----------
    //
    // 主人 2026-10-17 明确要「已阅读的页面九宫格，也可以这样列表排列」——
    // 即两种排布都要，由用户切换。
    /** 列表（一行一本，带封面缩略图） */
    public static final int LAYOUT_LIST = 0;
    /** 九宫格（三列封面墙） */
    public static final int LAYOUT_GRID = 1;

    /** 「最近」页的排布方式（收藏页已删，只剩这一份） */
    public static int getHomeLayout() {
        return sp.getInt("home_layout_recent", LAYOUT_GRID);
    }
    public static void setHomeLayout(int v) {
        sp.edit().putInt("home_layout_recent", v).apply();
    }

    public static boolean isPdfAllGrid() { return sp.getBoolean("pdf_all_grid", false); }
    public static void setPdfAllGrid(boolean grid) {
        sp.edit().putBoolean("pdf_all_grid", grid).apply();
    }

    public static boolean isNovelAllGrid() { return sp.getBoolean("novel_all_grid", false); }
    public static void setNovelAllGrid(boolean grid) {
        sp.edit().putBoolean("novel_all_grid", grid).apply();
    }

    // ---------- 列表副标题显示内容 ----------
    public static final int SUB_AUTO      = 4;   // 按页面优先显示进度或格式
    public static final int SUB_SIZE_TIME = 0;   // 大小 · 修改时间
    public static final int SUB_PROGRESS  = 1;   // 阅读进度
    public static final int SUB_READ_TIME = 2;   // 阅读时长
    public static final int SUB_FOLDER    = 3;   // 所在文件夹

    public static int getSubInfo() { return sp.getInt("sub_info", SUB_AUTO); }
    public static void setSubInfo(int v) { sp.edit().putInt("sub_info", v).apply(); }

    public static String subInfoLabel(int v) {
        switch (v) {
            case SUB_AUTO:      return "自动（按页面）";
            case SUB_PROGRESS:  return "阅读进度";
            case SUB_READ_TIME: return "阅读时长";
            case SUB_FOLDER:    return "所在文件夹";
            default:            return "大小 · 修改时间";
        }
    }

    // ---------- 横向翻页方向 ----------
    /** 横向翻页是否从右往左（日式漫画习惯） */
    public static boolean isRtlPage() { return sp.getBoolean("rtl_page", false); }
    public static void setRtlPage(boolean v) { sp.edit().putBoolean("rtl_page", v).apply(); }

    // ---------- 读完自动接下一卷（1.9.7）----------
    /**
     * 手动翻过卷末或自动阅读结束时，打开同目录的下一卷。
     *
     * <p>默认开：书架里全是分卷连载（`1-5話 / 6-11話 / …`），一本读完手动退出、
     * 回到文件夹、再点下一本，一次要三次点击。开着它就能一路读下去。
     *
     * <p>但如果用户就是不想这样（比如目录里混着不相干的书），能关掉。
     */
    public static boolean isAutoNext() { return sp.getBoolean("auto_next", true); }
    public static void setAutoNext(boolean v) { sp.edit().putBoolean("auto_next", v).apply(); }

    // ---------- 自动阅读（1.14.0）----------
    //
    // ⚠️ 这里**只记速度，不记开关**。自动阅读是「这一刻的阅读姿势」，
    // 不是「这本书的阅读偏好」：上次开着不代表这次进书还要它自己滚起来，
    // 那样一打开文件画面就在动，很吓人。
    // 所以进书永远是停的，要不要开由用户在阅读页按一下。
    //
    // 速度分 4 档。两套换算单位不同，都写在 PdfView 里：
    //   纵向连续滚动 —— 每秒滚多少 dp（AUTO_SCROLL_DP）
    //   横向翻页   —— 每页停留多少毫秒（AUTO_PAGE_DWELL）
    // 这里只存档位数字 0..3，改速率改 PdfView 的常量即可，不用动存档。

    /** 自动阅读档位：0 慢 / 1 正常 / 2 快 / 3 很快 */
    public static int getAutoReadSpeed() {
        int v = sp.getInt("auto_read_speed", 1);
        return v < 0 ? 0 : (v > 3 ? 3 : v);
    }

    public static void setAutoReadSpeed(int v) {
        sp.edit().putInt("auto_read_speed", Math.max(0, Math.min(3, v))).apply();
    }

    /** 档位的中文名，给设置页和 toast 用 */
    public static String autoReadSpeedLabel(int v) {
        switch (v) {
            case 0: return "慢";
            case 2: return "快";
            case 3: return "很快";
            default: return "正常";
        }
    }

    // ---------- 屏幕刷新率（1.14.4）----------
    //
    // 三个取值语义各不相同，别混：
    //    -1  最高可用 —— 取设备支持的最高模式。1.14.3 之前的默认行为
    //     0  跟随系统 —— 窗口不声明任何偏好，把决定权完全交回系统
    //    >0  指定 Hz —— 尽量切到这个刷新率；设备不支持时退到最接近的
    //
    // 为什么要有这个开关：读取流畅度直接受刷新率影响，但「要省电」和
    // 「要顺滑」是两种正当诉求，不该由开发者替用户拍板。桌面端这类软件
    // 早就有个「帧率」下拉框，这里补上同一层次的选择权。
    //
    // ⚠️ 用户选了什么 ≠ 系统给了什么。厂商的刷新率控制器有权拒绝
    // （本机红魔就是：appRequestRanges 被钉在 60，选 120 也只跑 60）。
    // 所以设置页只说「请求多少」，不承诺「实际多少」——见 README 1.14.3 节。

    /** 刷新率偏好：-1 = 最高可用，0 = 跟随系统，>0 = 指定 Hz */
    public static int getRefreshRate() {
        int v = sp.getInt("refresh_rate", -1);
        return v < -1 ? -1 : v;
    }

    public static void setRefreshRate(int v) {
        sp.edit().putInt("refresh_rate", v < -1 ? -1 : v).apply();
    }

    /** 偏好的中文名，给设置页和 toast 用 */
    public static String refreshRateLabel(int v) {
        if (v < 0) return "最高";
        if (v == 0) return "跟随系统";
        return v + " Hz";
    }

    // ---------- 按文档记的阅读模式（1.9.7）----------
    //
    // 背景：阅读模式（纵向/横向）和亮度原来是**全局**的。但漫画和文档
    // 该用的模式天然不同 —— 长条漫画要纵向连续滚，常规 A4 文档横向翻页更顺，
    // 于是每换一本就要手动切一次。
    //
    // 这里存「按文档覆盖值」：
    //   · 键存在 → 用这本书记住的
    //   · 键不存在（新书）→ 用全局默认值，并记住用户第一次为它做的选择
    // 这样既有「每本书记住自己」的体验，又不会让新书突然变成不熟悉的模式。

    private static final String K_VERT = "vert_";
    private static final String K_COMIC_RTL = "comicrtl_";

    static boolean getComicRtlFor(String path) {
        return path == null ? isRtlPage() : sp.getBoolean(K_COMIC_RTL + keyOf(path), isRtlPage());
    }

    static void setComicRtlFor(String path, boolean rtl) {
        if (path != null) sp.edit().putBoolean(K_COMIC_RTL + keyOf(path), rtl).apply();
    }
    private static final String K_BRIGHT = "br_";

    /** 这本小说读到第几章（1.23.0）；见 {@link #getNovelChapterFor} */
    private static final String K_NOVEL_CH = "nch_";
    private static final String K_NOVEL_BOOK = "nbk_";

    /** 这本书的阅读模式；没单独设置过则返回 null（调用方回退到全局 isVertical） */
    public static Boolean getVerticalFor(String path) {
        if (path == null) return null;
        String k = K_VERT + keyOf(path);
        // ⚠️ 用 contains 而不是 getBoolean(k, false)：后者分不清
        // 「没存过」和「存了 false」，会把所有新书误判成横向模式。
        if (!sp.contains(k)) return null;
        return sp.getBoolean(k, true);
    }

    public static void setVerticalFor(String path, boolean v) {
        if (path == null) return;
        sp.edit().putBoolean(K_VERT + keyOf(path), v).apply();
    }

    /** 这本书的亮度；没单独设置过则返回 null（调用方回退到全局 getBrightness） */
    public static Float getBrightnessFor(String path) {
        if (path == null) return null;
        String k = K_BRIGHT + keyOf(path);
        if (!sp.contains(k)) return null;
        return sp.getFloat(k, 1f);
    }

    public static void setBrightnessFor(String path, float v) {
        if (path == null) return;
        float c = Math.max(0.2f, Math.min(1f, v));
        sp.edit().putFloat(K_BRIGHT + keyOf(path), c).apply();
    }

    /**
     * 清掉这本书单独的亮度设置，回到全局默认（1.24.0）。
     *
     * <p>为什么不用 {@code setBrightnessFor(path, null)}：{@code SharedPreferences}
     * 没有「写 null 表示删除」这回事，{@code putFloat} 收的是原始 float，
     * 传 null 连编译都过不去。要用 {@code remove}。
     */
    public static void clearBrightnessFor(String path) {
        if (path == null) return;
        sp.edit().remove(K_BRIGHT + keyOf(path)).apply();
    }

    /**
     * 这本小说读到第几章（{@code nch_}，1.23.0）。
     *
     * <h3>为什么进度里不带章节号</h3>
     * {@code pg2_} 里的 page/total 是**章内**屏号，语义本身没毛病；但「哪一章」
     * 是另一维信息。PDF 和漫画没有章节这个概念，所以那两处的 {@link Progress}
     * 一直够用；小说需要，就单独一个键，别去改那个被三处共用的数据形状。
     *
     * <h3>🔴 不落盘的表现</h3>
     * 当初只把章号塞在 {@code onSaveInstanceState} 的 Bundle 里，那玩意儿只在
     * 「进程被系统回收后重建」时有效。用户从书架返回、再点进来（Activity 已
     * finish，进程还活着）拿到的是 null Bundle，于是章号恒为 0 ——
     * 实测 epub 读到第二章，杀进程重开永远回到第一章。
     *
     * <p>没记录时返回 0（第一次读这本书就是第一章）。
     */
    public static int getNovelChapterFor(String path) {
        if (path == null) return 0;
        return Math.max(0, sp.getInt(K_NOVEL_CH + keyOf(path), 0));
    }

    /** 章内屏号负责兼容旧定位；全书状态另存，不能拿一章的末屏当整本读完。 */
    public static final class NovelPosition {
        public final int chapter, chapters, character, illustration;
        public final float chapterFraction;
        public final boolean finished;

        public NovelPosition(int chapter, int chapters, int character, float fraction, boolean atEnd) {
            this(chapter, chapters, character, fraction, atEnd, -1);
        }

        // Index within this chapter, not a synthetic display offset or a screen number.
        public NovelPosition(int chapter, int chapters, int character, float fraction, boolean atEnd,
                             int illustration) {
            this.illustration = character < 0 ? -1 : Math.max(-1, illustration);
            this.chapters = Math.max(0, chapters);
            this.chapter = Math.max(0, this.chapters > 0 ? Math.min(chapter, this.chapters - 1) : chapter);
            this.character = Math.max(-1, character);
            this.chapterFraction = Float.isNaN(fraction) ? 0f : Math.max(0f, Math.min(1f, fraction));
            this.finished = this.chapters > 0 && this.chapter == this.chapters - 1 && atEnd;
        }

        public int percent() {
            return percentAt(chapter, chapters, chapterFraction, finished);
        }

        static int percentAt(int chapter, int chapters, float fraction, boolean finished) {
            if (finished) return 100;
            return chapters <= 0 ? -1 : Math.min(99, (int) (100d * (chapter + (double) fraction) / chapters));
        }

        String label() {
            if (finished) return "✓ 已读";
            int percent = percent();
            return percent < 0 ? "读到第 " + (chapter + 1) + " 章" : "全书 " + percent + "%";
        }

        NovelPosition withoutCompletion() {
            return new NovelPosition(chapter, chapters, character, chapterFraction, false, illustration);
        }

        String encode() {
            return chapters + "," + character + "," + chapterFraction + "," + finished
                    + (illustration >= 0 ? "," + illustration : "");
        }

        static NovelPosition decode(int chapter, String raw) {
            if (raw != null) {
                String[] parts = raw.split(",", -1);
                if (parts.length == 4 || parts.length == 5) try {
                    int image = -1;
                    if (parts.length == 5) try { image = Integer.parseInt(parts[4]); }
                    catch (NumberFormatException ignored) { }
                    return new NovelPosition(chapter, Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                            Float.parseFloat(parts[2]), Boolean.parseBoolean(parts[3]), image);
                } catch (NumberFormatException ignored) { }
            }
            return new NovelPosition(chapter, 0, -1, 0, false);
        }
    }

    public static NovelPosition getNovelPosition(String path) { return getNovelPosition(path, true); }

    static NovelPosition getNovelPosition(String path, boolean migrate) {
        if (path == null) return null;
        String key = keyOf(path);
        String raw = sp.getString(K_NOVEL_BOOK + key, null);
        if (raw == null && !sp.contains(K_NOVEL_CH + key) && getProgress(path, migrate) == null) return null;
        return NovelPosition.decode(sp.getInt(K_NOVEL_CH + key, 0), raw);
    }

    static boolean clearNovelCompletion(String path) {
        NovelPosition position = getNovelPosition(path);
        if (position == null || !position.finished) return false;
        // Change the flag only: the chapter, character/image anchor and legacy screen stay intact.
        sp.edit().putString(K_NOVEL_BOOK + keyOf(path), position.withoutCompletion().encode()).apply();
        progressSeq++;
        return true;
    }

    public static void setNovelPosition(String path, Progress progress, NovelPosition position) {
        if (path == null || position == null) return;
        // 一个 Editor 同时保存章节、全书状态和章内位置，导出或重启不会读到混搭状态。
        // https://developer.android.com/reference/android/content/SharedPreferences.Editor#apply()
        String key = keyOf(path);
        SharedPreferences.Editor edit = sp.edit()
                .putInt(K_NOVEL_CH + key, position.chapter)
                .putString(K_NOVEL_BOOK + key, position.encode());
        if (progress != null) writeProgress(edit, path, progress.page, progress.total, progress.ratio);
        else edit.remove("pg2_" + key).remove("pg_" + path.hashCode());
        indexProgress(edit, path);
        edit.apply();
        progressSeq++;
    }


    // ---------- 阅读时长 ----------
    /** 累计阅读秒数 */
    public static long getReadSeconds(String path) {
        if (path == null) return 0;
        return sp.getLong("rt_" + keyOf(path), 0);
    }

    public static void addReadSeconds(String path, long sec) {
        if (path == null || sec <= 0) return;
        long cur = getReadSeconds(path);
        // 单次上限 12 小时，防止计时器异常导致数字飞掉
        long next = cur + Math.min(sec, 12 * 3600L);
        indexedEdit(path).putLong("rt_" + keyOf(path), next).apply();
    }

    /** 格式化成「1 小时 23 分」/「45 分钟」 */
    public static String formatDuration(long sec) {
        if (sec <= 0) return "";
        long m = sec / 60;
        if (m < 1) return "不到 1 分钟";
        if (m < 60) return m + " 分钟";
        long h = m / 60, mm = m % 60;
        return mm == 0 ? h + " 小时" : h + " 小时 " + mm + " 分";
    }

    // ---------- 阅读页工具栏 ----------

    /** 工具栏自动收起的延时（秒）；0 = 不自动收 */
    public static int getAutoHideSec() { return sp.getInt("auto_hide_sec", 3); }
    public static void setAutoHideSec(int v) { sp.edit().putInt("auto_hide_sec", Math.max(0, v)).apply(); }

    public static String autoHideLabel(int v) {
        return v <= 0 ? "不自动收起" : (v + " 秒");
    }

    // ---------- 最近阅读记录 ----------
    /** 记录格式: path 用 \u0001 分隔的列表，最新在前 */
    public static String getRecentRaw() { return sp.getString("recent", ""); }
    public static void setRecentRaw(String v) { sp.edit().putString("recent", v).apply(); }

    public static long getOpenTime(String path) {
        if (path == null) return 0;
        return sp.getLong("ot_" + keyOf(path), 0);
    }

    public static void setOpenTime(String path, long t) {
        if (path == null) return;
        indexedEdit(path).putLong("ot_" + keyOf(path), t).apply();
    }

    // ---------- 「新」角标（1.22.0） ----------
    //
    // seen_at 是固定的时间基线。未打开的文件在该时间之后发生内容或状态变更时可标「新」。
    // read_ 记录成功打开过的书籍，包括没翻页、尚未产生进度的书籍。

    /** 「新」角标的固定时间基线，兼容旧版保存的 seen_at。 */
    public static long getSeenAt() { return sp.getLong("seen_at", 0); }

    /** 是否已有「打开过」的标记（与阅读进度 pg2_ 无关） */
    public static boolean isRead(String path) {
        return path != null && sp.getBoolean("read_" + keyOf(path), false);
    }

    /** 打开成功即标记已读；重复标记直接短路，不产生写盘 */
    public static void markRead(String path) {
        if (path == null || isRead(path)) return;
        indexedEdit(path).putBoolean("read_" + keyOf(path), true).apply();
        // 递增进度版本计数：漫画页 refreshIfStale() 靠 progressVersion()
        // 判断「我画出去的状态过期了没」，已读状态变化也要触发重画
        //（角标当场消失依赖这条链路）。
        progressSeq++;
    }

    /** 撤销「打开过」标记（「取消已读标记」场景；文件够新时角标会回来） */
    public static void unmarkRead(String path) {
        if (path == null) return;
        sp.edit().remove("read_" + keyOf(path)).apply();
        progressSeq++;
    }

    // ---------- 漫画页独立数据（1.16.2） ----------
    // 与书架的最近列表分开：两边不能互相污染。
    /** 部分删除失败后，不让少于五张图片的剩余漫画在下次扫描时消失。 */
    public static boolean keepPartialComic(String path) {
        return sp.getStringSet("partial_comic_folders", java.util.Collections.emptySet()).contains(path);
    }

    public static void rememberPartialComics(Set<String> failed, List<String> removed) {
        Set<String> paths = new java.util.HashSet<>(
                sp.getStringSet("partial_comic_folders", java.util.Collections.emptySet()));
        paths.removeAll(removed);
        paths.addAll(failed);
        sp.edit().putStringSet("partial_comic_folders", paths).apply();
    }

    public static String getComicRecentRaw() { return sp.getString("comic_recent", ""); }
    public static void setComicRecentRaw(String v) { sp.edit().putString("comic_recent", v).apply(); }
    // 各页首次读取沿用旧版排布，以后只更新本页；旧键不再写入。
    public static boolean isComicGrid(boolean all) {
        return sp.getBoolean((all ? "comic_grid_all" : "comic_grid_recent"), sp.getBoolean("comic_grid", !all));
    }
    public static void setComicGrid(boolean all, boolean v) {
        sp.edit().putBoolean((all ? "comic_grid_all" : "comic_grid_recent"), v).apply();
    }
    public static int getComicCols(boolean all) {
        return Math.max(2, Math.min(3,
                sp.getInt((all ? "comic_cols_all" : "comic_cols_recent"), sp.getInt("comic_cols", all ? 2 : 3))));
    }
    /** 漫画页排序：0 名称 / 1 大小 / 2 时间（与 ComicView.SORT_* 一致） */
    public static int getComicSort() { return Math.max(0, Math.min(2, sp.getInt("comic_sort", 0))); }
    public static void setComicSort(int v) { sp.edit().putInt("comic_sort", Math.max(0, Math.min(2, v))).apply(); }
    /** 漫画「最近」在读/已读筛选，与书架的 recent_filter 各自独立（1.17.2） */
    public static int getComicRecentFilter() {
        int v = sp.getInt("comic_recent_filter", RECENT_ALL);
        return (v < RECENT_READING || v > RECENT_ALL) ? RECENT_ALL : v;
    }
    public static void setComicRecentFilter(int v) {
        sp.edit().putInt("comic_recent_filter", v).apply();
    }

    public static void setComicCols(boolean all, int v) {
        sp.edit().putInt((all ? "comic_cols_all" : "comic_cols_recent"), Math.max(2, Math.min(3, v))).apply();
    }

    // ---------- 小说页独立数据（1.23.0） ----------
    // 与书架「最近」、漫画「最近」三份完全分开：三个页面互不污染。
    public static String getNovelRecentRaw() { return sp.getString("novel_recent", ""); }
    public static void setNovelRecentRaw(String v) { sp.edit().putString("novel_recent", v).apply(); }
    // 持久化编号：保留原来的名称 / 时间，追加格式。
    static final int NOVEL_SORT_NAME = 0;
    static final int NOVEL_SORT_TIME = 1;
    static final int NOVEL_SORT_FORMAT = 2;

    static int normalizeNovelSort(int mode) {
        return mode >= NOVEL_SORT_NAME && mode <= NOVEL_SORT_FORMAT ? mode : NOVEL_SORT_NAME;
    }

    public static int getNovelSort() { return normalizeNovelSort(sp.getInt("novel_sort", NOVEL_SORT_NAME)); }
    public static void setNovelSort(int v) { sp.edit().putInt("novel_sort", normalizeNovelSort(v)).apply(); }
    /** 小说「最近」在读/已读筛选，与书架 / 漫画各自独立 */
    public static int getNovelRecentFilter() {
        int v = sp.getInt("novel_recent_filter", RECENT_ALL);
        return (v < RECENT_READING || v > RECENT_ALL) ? RECENT_ALL : v;
    }
    public static void setNovelRecentFilter(int v) {
        sp.edit().putInt("novel_recent_filter", v).apply();
    }

    /** 从小说「最近」里摘掉一条（删文件时用；不动另两份记录） */
    public static void removeFromNovelRecent(String path) {
        if (path == null) return;
        java.util.List<String> list = splitPathList(getNovelRecentRaw());
        if (list.remove(path)) setNovelRecentRaw(joinPathList(list));
    }

    // ---------- 收藏（1.24.19）----------
    //
    // 三份独立，与 recent / comic_recent / novel_recent 同构：
    // 书架收 PDF、漫画页收漫画、小说页收小说，互不污染（主人 2026-11-21 定的口径）。
    //
    // ⚠️ 与 1.19.1 删掉的那套「收藏」不是一回事。那套是 bookmark 式的
    // 双向索引（fav / bmidx / 备份字段 / 长按菜单里的「收藏·取消收藏」），
    // 现在已经整体不存在。这里只做**一个路径集合**：加入、移出、按标记筛。
    // 没有顺序语义（收藏页按其它排序规则走），但存取仍然沿用
    // recent 那套 escSep/unescSep 转义 + U+0001 拼接 —— 与最近列表同构，
    // 含 U+0001 / 反斜杠的路径才不会错位。
    //
    // ⚠️ 为什么不复用 1.19.1 的键名（fav / comic_fav）：那个一次性清理标记
    // purged_fav_bm 在老用户机器上是 true，但清理只跑一次、不会再跑第二次，
    // 复用旧键名本身不会出事。真正要避开的是**语义混在一起**——旧的 fav
    // 已经随功能移除，谁看到 fav 都会以为它是残留。新键名才是干净的起点。

    public static final int FAV_SCOPE_PDF = 0;
    public static final int FAV_SCOPE_COMIC = 1;
    public static final int FAV_SCOPE_NOVEL = 2;

    public static String getFavRaw(int scope) {
        // ⚠️ 键名字面量必须**直接写在 sp.getXxx 的参数里**（不能走辅助方法返回）：
        // tools/next_volume_test/ResetDefaultsTest 是扫源码抓键名的，
        // 抓不到就等于「这个键不存在」，将来谁把它误加进 PREF_KEYS 也没人拦。
        if (scope == FAV_SCOPE_COMIC) return sp.getString("fav_comic", "");
        if (scope == FAV_SCOPE_NOVEL) return sp.getString("fav_novel", "");
        return sp.getString("fav_pdf", "");
    }

    public static void setFavRaw(int scope, String v) {
        String s = v == null ? "" : v;
        if (scope == FAV_SCOPE_COMIC) sp.edit().putString("fav_comic", s).apply();
        else if (scope == FAV_SCOPE_NOVEL) sp.edit().putString("fav_novel", s).apply();
        else sp.edit().putString("fav_pdf", s).apply();
    }

    private static final String[] FAV_CACHE_RAW = new String[3];
    @SuppressWarnings("unchecked")
    private static final java.util.Set<String>[] FAV_CACHE_SET = new java.util.Set[3];

    public static java.util.List<String> getFavList(int scope) {
        return splitPathList(getFavRaw(scope));
    }

    /** 是否已收藏。按**绝对路径**记，内存按 raw 字符串自动失效缓存，O(1) 查询。 */
    public static boolean isFav(int scope, String path) {
        if (path == null || path.isEmpty()) return false;
        int idx = scope == FAV_SCOPE_COMIC ? 1 : scope == FAV_SCOPE_NOVEL ? 2 : 0;
        String raw = getFavRaw(scope);
        synchronized (FAV_CACHE_RAW) {
            if (FAV_CACHE_SET[idx] == null || !raw.equals(FAV_CACHE_RAW[idx])) {
                FAV_CACHE_RAW[idx] = raw;
                FAV_CACHE_SET[idx] = new java.util.HashSet<>(splitPathList(raw));
            }
            return FAV_CACHE_SET[idx].contains(path);
        }
    }

    static int updateFavorites(int scope, java.util.Collection<String> paths, boolean favorite) {
        java.util.LinkedHashSet<String> items = new java.util.LinkedHashSet<>(getFavList(scope));
        int changed = 0;
        for (String path : paths) {
            if (favorite ? items.add(path) : items.remove(path)) changed++;
        }
        if (changed > 0) setFavRaw(scope, joinPathList(new java.util.ArrayList<>(items)));
        return changed;
    }

    /**
     * 切换收藏状态，返回切换后是否已收藏。
     *
     * <p>只动这一个 scope 的键；另外两个书架不受影响。文件被删掉之后
     * 记录会留在集合里（和最近列表一样），由 {@link #pruneFav} 在扫描时收掉。
     */
    public static boolean toggleFav(int scope, String path) {
        if (path == null || path.isEmpty()) return false;
        java.util.List<String> list = getFavList(scope);
        boolean now;
        if (list.remove(path)) {
            now = false;
        } else {
            list.add(path);
            now = true;
        }
        setFavRaw(scope, joinPathList(list));
        return now;
    }

    /** 从收藏里摘掉一条 */
    public static void removeFav(int scope, String path) {
        if (path == null) return;
        java.util.List<String> list = getFavList(scope);
        if (list.remove(path)) setFavRaw(scope, joinPathList(list));
    }

    /** 一次性剔除已经不存在的文件（扫描结束时调用，避免收藏页留一堆死条目） */
    public static void pruneFav(int scope) {
        java.util.List<String> list = getFavList(scope);
        if (list.isEmpty()) return;
        java.util.List<String> keep = new java.util.ArrayList<>();
        boolean changed = false;
        for (String p : list) {
            if (new java.io.File(p).exists()) keep.add(p);
            else changed = true;
        }
        if (changed) setFavRaw(scope, joinPathList(keep));
    }

    // ---------- 小说阅读设置（1.23.0） ----------
    // 正文排版参数。与其他阅读设置一样是「全局」而非按书：
    // 用户调字号是「我眼睛看得舒服」，不是「这本书要这么大」。

    /** 正文字号（sp）。范围 13~30，默认 18。 */
    public static float getNovelTextSize() {
        return Math.max(13f, Math.min(30f, sp.getFloat("novel_text_size", 18f)));
    }

    public static void setNovelTextSize(float v) {
        sp.edit().putFloat("novel_text_size", Math.max(13f, Math.min(30f, v))).apply();
    }

    /** 行距倍数（额外的行间距相对字号的比值）。范围 0.2~1.6，默认 0.75。 */
    public static float getNovelLineGap() {
        return Math.max(0.2f, Math.min(1.6f, sp.getFloat("novel_line_gap", 0.75f)));
    }

    public static void setNovelLineGap(float v) {
        sp.edit().putFloat("novel_line_gap", Math.max(0.2f, Math.min(1.6f, v))).apply();
    }

    /** 额外段距相对字号的倍数，独立于行距。默认保持原版默认排版。 */
    public static float getNovelParagraphGap() { return sp.getFloat("novel_para_gap", 1.75f); }
    public static void setNovelParagraphGap(float v) {
        sp.edit().putFloat("novel_para_gap", Math.max(0f, Math.min(2.5f, v))).apply();
    }

    public static boolean isNovelHorizontal() { return sp.getBoolean("novel_horizontal", false); }
    public static void setNovelHorizontal(boolean horizontal) {
        sp.edit().putBoolean("novel_horizontal", horizontal).apply();
    }

    static NovelPaper getNovelPaper() {
        return NovelPaper.fromKey(sp.getString("novel_paper", null));
    }

    static void setNovelPaper(NovelPaper paper) {
        sp.edit().putString("novel_paper", paper.name()).apply();
    }

    static NovelTypography.Family getNovelFont() {
        return NovelTypography.Family.fromKey(sp.getString("novel_font", null));
    }

    static NovelTypography.Weight getNovelFontWeight() {
        return NovelTypography.Weight.fromKey(sp.getString("novel_font_weight", null))
                .forApi(android.os.Build.VERSION.SDK_INT);
    }

    static String getNovelCustomFont() { return sp.getString("novel_custom_font", ""); }

    static org.json.JSONObject novelPresets() {
        String raw = sp.getString("novel_presets", "");
        try { return new org.json.JSONObject(raw); }
        catch (org.json.JSONException e) { return new org.json.JSONObject(); }
    }

    static void saveNovelPresets(org.json.JSONObject presets) {
        sp.edit().putString("novel_presets", presets.toString()).apply();
    }

    static void saveNovelStyle(float size, float line, float paragraph, NovelPaper paper,
                               NovelTypography.Family font, NovelTypography.Weight weight, String custom) {
        sp.edit().putFloat("novel_text_size", size).putFloat("novel_line_gap", line)
                .putFloat("novel_para_gap", paragraph).putString("novel_paper", paper.name())
                .putString("novel_font", font.name()).putString("novel_font_weight", weight.name())
                .putString("novel_custom_font", custom).apply();
    }

    static final class NovelStyle {
        final float size, line, gap;
        final NovelPaper paper;
        final NovelTypography.Family family;
        final NovelTypography.Weight weight;
        final String custom;

        NovelStyle(float size, float line, float gap, NovelPaper paper, NovelTypography.Family family,
                   NovelTypography.Weight weight, String custom) {
            this.size = size; this.line = line; this.gap = gap; this.paper = paper;
            this.family = family; this.weight = weight; this.custom = custom;
        }

        boolean same(NovelStyle o) {
            return o != null
                    && Float.compare(size, o.size) == 0
                    && Float.compare(line, o.line) == 0
                    && Float.compare(gap, o.gap) == 0
                    && paper == o.paper
                    && family == o.family
                    && weight == o.weight
                    && java.util.Objects.equals(custom, o.custom);
        }

        org.json.JSONObject toJson() throws org.json.JSONException {
            return new org.json.JSONObject().put("size", size).put("line", line).put("gap", gap)
                    .put("paper", paper.name()).put("family", family.name()).put("weight", weight.name()).put("custom", custom);
        }

        static NovelStyle fromJson(org.json.JSONObject entry) {
            return new NovelStyle(number(entry, "size", 18, 13, 30), number(entry, "line", .75f, .2f, 1.6f),
                    number(entry, "gap", 1.75f, 0, 2.5f), NovelPaper.fromKey(entry.optString("paper")),
                    NovelTypography.Family.fromKey(entry.optString("family")),
                    NovelTypography.Weight.fromKey(entry.optString("weight")).forApi(android.os.Build.VERSION.SDK_INT),
                    entry.optString("custom"));
        }

        private static float number(org.json.JSONObject entry, String key, float fallback, float min, float max) {
            double value = entry.optDouble(key, fallback);
            return Double.isNaN(value) || Double.isInfinite(value) ? fallback : (float) Math.max(min, Math.min(max, value));
        }
    }

    static boolean canSaveNovelBookStyle(String path) {
        return path != null && !isTransientPath(path);
    }

    private static final String BOOK_STYLE_PREFIX = "novel_style_book_";

    private static NovelStyle decodeBookStyle(String raw) {
        if (raw == null) return null;
        try { return NovelStyle.fromJson(new org.json.JSONObject(raw)); }
        catch (org.json.JSONException e) { return null; }
    }

    static NovelStyle getNovelBookStyle(String path) {
        return canSaveNovelBookStyle(path) ? decodeBookStyle(sp.getString(BOOK_STYLE_PREFIX + keyOf(path), null)) : null;
    }

    static NovelStyle effectiveNovelStyle(String path) {
        NovelStyle book = getNovelBookStyle(path);
        return book != null ? book : new NovelStyle(getNovelTextSize(), getNovelLineGap(), getNovelParagraphGap(),
                getNovelPaper(), getNovelFont(), getNovelFontWeight(), getNovelCustomFont());
    }

    static boolean saveNovelBookStyle(String path, NovelStyle style) {
        if (!canSaveNovelBookStyle(path)) return false;
        SharedPreferences.Editor edit = sp.edit();
        String key = BOOK_STYLE_PREFIX + keyOf(path);
        try {
            if (style == null) edit.remove(key); else edit.putString(key, style.toJson().toString());
            edit.apply();
            return true;
        } catch (org.json.JSONException e) { return false; }
    }

    static boolean bookStyleUsesFont(String id) {
        if (id == null || id.isEmpty()) return false;
        for (java.util.Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
            if (!entry.getKey().startsWith(BOOK_STYLE_PREFIX) || !(entry.getValue() instanceof String)) continue;
            NovelStyle style = decodeBookStyle((String) entry.getValue());
            if (style != null && id.equals(style.custom)) return true;
        }
        return false;
    }

    public static int getNovelAutoSpeed() {
        return Math.max(0, Math.min(3, sp.getInt("novel_auto_speed", 1)));
    }
    public static void setNovelAutoSpeed(int v) {
        sp.edit().putInt("novel_auto_speed", Math.max(0, Math.min(3, v))).apply();
    }

    // ---------- 阅读进度 ----------
    /**
     * 记录格式：`页码,总页数,页内比例`。
     *
     * <p>总页数用于算百分比与「读完」判断；
     * **页内比例**（0~1，第 3 段，老记录没有则默认 0）用于恢复长条页内的精确位置——
     * 漫画一页有 5.9 个屏幕高，只记页码会在退出后丢掉最多 5 屏内容。
     */
    public static final class Progress {
        public final int page;      // 0 基
        public final int total;     // 总页数，未知为 0
        /** 页内偏移比例 0~1（0 = 页首） */
        public final float ratio;

        Progress(int page, int total) { this(page, total, 0f); }
        Progress(int page, int total, float ratio) {
            this.page = page;
            this.total = total;
            this.ratio = Math.max(0f, Math.min(1f, ratio));
        }

        /**
         * 0~100；总页数未知时返回 -1。
         *
         * <p>🔴 1.14.13：**100% 和「✓ 已读」必须是同一件事**。
         * 老实现是独立算的 {@code round((page+1)*100/total)}，于是 2153 页的书
         * 停在第 2151 页会显示 100%，但 {@link #finished()} 仍是 false ——
         * 列表上写着「100%」，点「已读」却找不到它，用户当然认为坏了。
         * 现在先判 finished（→100），没判上的最多显示 99。
         */
        public int percent() {
            if (total <= 0) return -1;
            if (finished()) return 100;
            int p = Math.round((page + 1) * 100f / total);
            return Math.max(0, Math.min(99, p));
        }

        /**
         * 是否算读完了。
         *
         * <p>严格口径是「视口顶部到末页」；但末页常比屏幕短，滚到底时顶部页
         * 会停在倒数第 2~3 页，老记录全是这种（实测 161 页的书停在 160、
         * 2153 页的书停在 2151）。所以按总页数给一点**末页容差**：
         * 20 页以下不放宽（短文档一屏能看两三页，放宽会误判）；
         * 20 页以上给 1~3 页（{@code total/100}，上限 3）。
         *
         * <p>新记录由 {@code PdfActivity.savePosition} 用
         * {@code PdfView.isAtEnd()} 直接钉到末页，这里的容差只用来兜住
         * 升级前已经存下的老记录，不用让用户把书再翻一遍。
         */
        public boolean finished() {
            if (total <= 0) return false;
            int tolerance = total >= 20 ? Math.min(3, Math.max(1, total / 100)) : 0;
            return page >= total - 1 - tolerance;
        }

        public boolean started() { return total > 0 || page > 0; }

        /**
         * 列表上显示的一行进度文案（1.21.4）：{@code ✓ 已读} / {@code 读至 62%} /
         * {@code 读到第 12 页}（老记录不知道总页数时）。
         *
         * <p>没有进度记录（本次没读过、也没有历史）时返回 {@code null}，由调用方
         * 决定「整行藏掉」还是「什么都不追加」——两种版式都需要这个区分。
         *
         * <p>文案口径与首页 {@code HomeView.progressText} / 文件夹页
         * {@code FolderBrowser.renderProgress} 保持一致，改一处就别让另外两处再漂。
         */
        public String label() {
            if (!started()) return null;
            if (finished()) return "✓ 已读";
            int pct = percent();
            return pct < 0 ? ("读到第 " + (page + 1) + " 页") : ("读至 " + pct + "%");
        }
    }

    /**
     * 取阅读进度；没有记录返回 null。
     *
     * <p>⚠️ 老版本用 `path.hashCode()` 当键，理论上不同路径可能撞到同一个 int
     * （Java String.hashCode 输出只有 2^32 种，路径多了就有生日碰撞风险），
     * 一撞就会「读这本跳到另一本的位置」。现在改用路径的 SHA-256 前 16 位十六进制，
     * 读取时先试新键，**没有就回落到旧键并迁移过来**，老记录不丢。
     *
     * <p>格式演进：`页码` → `页码,总页数` → `页码,总页数,页内比例`。
     * 解析按段数兼容，老记录照样能读。
     */
    public static Progress getProgress(String path) { return getProgress(path, true); }

    static Progress getProgress(String path, boolean migrate) {
        if (path == null) return null;
        String v = sp.getString("pg2_" + keyOf(path), null);
        if (v == null) {
            // 更老的格式：只存了页码
            int old = sp.getInt("pg_" + path.hashCode(), -1);
            if (old >= 0) {
                if (migrate) indexedEdit(path).remove("pg_" + path.hashCode())
                        .putString("pg2_" + keyOf(path), old + ",0,0").apply();
                return new Progress(old, 0);
            }
            return null;
        }
        try {
            String[] parts = v.split(",");
            int pg = Integer.parseInt(parts[0].trim());
            int total = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 0;
            float ratio = 0f;
            if (parts.length > 2) {
                try { ratio = Float.parseFloat(parts[2].trim()); } catch (Throwable ignored) { }
            }
            return new Progress(Math.max(0, pg), Math.max(0, total), ratio);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void setProgress(String path, int page, int total) {
        if (path == null || page < 0) return;
        // 不带页内比例的重载：保留已有比例，避免「翻页时把页内位置清零」
        Progress old = getProgress(path);
        float ratio = (old != null && old.page == page) ? old.ratio : 0f;
        setProgress(path, page, total, ratio);
    }

    /**
     * 带页内比例的完整版（长条页恢复用）。
     *
     * <p>🔴 1.12.6 补的防御：{@code page} 之前只判了 {@code < 0}，没判上限。
     * 换书时如果 {@code onPageChanged} 恰好带着**上一本**的页码跑进来
     * （见 {@code PdfActivity.openAndRestore} 里那段长注释描述的场景），
     * 就会把「旧书末页」当成新书的进度写进去。以前只能靠调用顺序保证，
     * 现在这里加一道物理上限：超过 {@code total} 就夹到末页。
     *
     * <p>注意 {@code total <= 0}（还没读到页数）时**不做上限判断**——
     * 那时候写进来的页码是唯一的有效信息，不能拿 0 去夹。
     */
    public static void setProgress(String path, int page, int total, float ratio) {
        if (path == null || page < 0) return;
        SharedPreferences.Editor e = sp.edit();
        writeProgress(e, path, page, total, ratio);
        indexProgress(e, path);
        e.apply();
        progressSeq++;
    }

    private static void writeProgress(SharedPreferences.Editor e, String path, int page, int total, float ratio) {
        int t = Math.max(0, total);
        if (t > 0) page = Math.min(page, t - 1);
        float safeRatio = Float.isNaN(ratio) ? 0 : Math.max(0f, Math.min(1f, ratio));
        e.putString("pg2_" + keyOf(path), page + "," + t + "," + safeRatio);
    }

    private static void indexProgress(SharedPreferences.Editor e, String path) {
        String key = PATH_PREFIX + keyOf(path);
        if (!sp.contains(key)) e.putString(key, path);
    }

    private static SharedPreferences.Editor indexedEdit(String path) {
        SharedPreferences.Editor e = sp.edit();
        indexProgress(e, path);
        return e;
    }

    private static Set<String> indexedPaths(java.util.Map<String, ?> data) {
        Set<String> paths = new java.util.LinkedHashSet<>(splitPathList((String) data.get(KEY_PROGRESS_INDEX)));
        for (java.util.Map.Entry<String, ?> entry : data.entrySet()) {
            if (entry.getKey().startsWith(PATH_PREFIX) && entry.getValue() instanceof String) {
                paths.add((String) entry.getValue());
            }
        }
        return paths;
    }

    /** 同时识别旧版路径列表和按书索引。 */
    public static String getProgressIndexRaw() {
        return joinPathList(new ArrayList<>(indexedPaths(sp.getAll())));
    }

    private static final String[] HISTORY_PREFIXES = {"pg2_", "read_", "rt_", "ot_", K_NOVEL_CH, K_NOVEL_BOOK};

    private static Set<String> unindexedHistory(java.util.Map<String, ?> data) {
        Set<String> hashes = new java.util.HashSet<>();
        for (String key : data.keySet()) {
            for (String prefix : HISTORY_PREFIXES) {
                if (key.startsWith(prefix)) {
                    String hash = key.substring(prefix.length());
                    if (!data.containsKey(PATH_PREFIX + hash)) hashes.add(hash);
                    break;
                }
            }
        }
        return hashes;
    }

    /** 只补回有历史的书。按完整路径校验散列，不靠文件名猜测旧记录的归属。 */
    static void recoverLibraryPaths(java.util.Collection<File> files) {
        if (files == null || files.isEmpty()) return;
        Set<String> missing = unindexedHistory(sp.getAll());
        if (missing.isEmpty()) return;
        SharedPreferences.Editor edit = sp.edit();
        boolean changed = false;
        for (File file : files) {
            if (file == null) continue;
            String path = file.getAbsolutePath();
            String hash = keyOf(path);
            if (!missing.remove(hash)) continue;
            edit.putString(PATH_PREFIX + hash, path);
            changed = true;
            if (missing.isEmpty()) break;
        }
        if (changed) edit.apply();
    }

    /** 单本和整套共用完成标记，同时清掉「新」角标。 */
    static void markPdfsFinished(List<File> books) {
        SharedPreferences.Editor edit = sp.edit();
        for (File file : books) {
            String path = file.getAbsolutePath();
            Progress old = getProgress(path);
            int total = old != null && old.total > 0 ? old.total : 1;
            writeProgress(edit, path, total - 1, total, 0f);
            indexProgress(edit, path);
            edit.putBoolean("read_" + keyOf(path), true);
        }
        edit.apply();
        progressSeq++;
    }

    /**
     * 删除单本书的阅读进度（1.14.14「取消已读标记」用）。
     *
     * <p>只删进度键，**保留阅读时长与打开时间**：用户取消的是「读完了」这个
     * 标记，不是「我读过这本书」的历史。删完这本书在列表上回到「未读」，
     * 下次打开从第 1 页开始。
     *
     * <p>两个键都删：{@code pg2_} 是现格式，{@code pg_} 是更早的
     * {@code path.hashCode()} 键——只删新的会被 {@link #getProgress}
     * 的回落逻辑从老键里再读出来，表现为「取消已读没生效」。
     */
    public static void removeProgress(String path) {
        if (path == null) return;
        String k = keyOf(path);
        sp.edit().remove("pg2_" + k)
                .remove("pg_" + path.hashCode())
                .remove(K_NOVEL_CH + k)
                .remove(K_NOVEL_BOOK + k)
                .apply();
        progressSeq++;
    }

    /** 失败的条目保留记录。最近列表以操作完成时的值为准，仅提交一次。 */
    static void clearDeletedProgress(int scope, Set<String> removed) {
        if (removed.isEmpty()) return;
        SharedPreferences.Editor edit = sp.edit();
        for (String path : removed) {
            String hash = keyOf(path);
            edit.remove("pg2_" + hash).remove("pg_" + path.hashCode())
                    .remove(K_NOVEL_CH + hash).remove(K_NOVEL_BOOK + hash).remove("read_" + hash);
        }
        String recent = scope == SCOPE_NOVEL ? "novel_recent" : scope == SCOPE_COMIC ? "comic_recent" : "recent";
        List<String> list = splitPathList(sp.getString(recent, ""));
        if (list.removeAll(removed)) edit.putString(recent, joinPathList(list));
        edit.apply();
        progressSeq++;
    }

    /** 清空 PDF、漫画和小说的最近列表、阅读进度与统计，保留收藏和原文件。 */
    public static void clearAllProgress() {
        SharedPreferences.Editor e = sp.edit().remove("recent").remove("comic_recent").remove("novel_recent");
        for (String k : sp.getAll().keySet()) {
            // pg2_/pg_ = 阅读进度，ot_ = 打开时间，rt_ = 阅读时长。
            // 漏掉任何一个，列表上都会残留上一轮的显示（实测漏过 rt_）。
            //
            // vert_/br_ 也一起清（1.9.7 加）：它们是「按文档记的阅读模式/亮度」，
            // 属于这本书的阅读状态。既然「清空阅读记录」的语义是抹掉所有阅读痕迹，
            // 那就该一起清干净，否则用户清完发现每本书还记着上次的模式，会困惑。
            //
            // read_ 也算阅读痕迹（1.22.0）：已读标记不清的话，「清空阅读记录」
            // 之后所有书的「新」角标不会再出现——语义上就是错的。
            if (k.startsWith(PATH_PREFIX) || k.startsWith("pg2_") || k.startsWith("pg_")
                    || k.startsWith("ot_") || k.startsWith("rt_")
                    || (k.startsWith(K_VERT) || k.startsWith(K_COMIC_RTL)) || k.startsWith(K_BRIGHT)
                    || k.startsWith(K_NOVEL_CH) || k.startsWith(K_NOVEL_BOOK)
                    || k.startsWith("read_")) {
                e.remove(k);
            }
        }
        // 进度索引是进度的附属数据，一起清（1.14.15）
        e.remove(KEY_PROGRESS_INDEX);
        e.apply();
        progressSeq++;
    }

    /** 只有路径已知且能列出其父目录，才可能确认一本书已被删除。 */
    public static int pruneOrphanDocKeys() {
        return pruneOrphanDocKeys(null);
    }

    public static int pruneOrphanDocKeys(java.util.Collection<String> extraAlivePaths) {
        if (app != null && !Util.hasAllFiles(app)) return 0;
        int version = progressSeq;
        Set<String> keep = new java.util.HashSet<>();
        keep.addAll(splitPathList(getRecentRaw()));
        keep.addAll(splitPathList(getComicRecentRaw()));
        keep.addAll(splitPathList(getNovelRecentRaw()));
        for (int scope = SCOPE_PDF; scope <= SCOPE_NOVEL; scope++) {
            keep.addAll(getFavList(scope));
            keep.add(resumePin(scope));
        }
        if (extraAlivePaths != null) keep.addAll(extraAlivePaths);

        java.util.Map<String, ?> data = sp.getAll();
        Set<String> gone = new java.util.HashSet<>();
        // 同一目录下大量文件被移动时，也只枚举一次目录。
        java.util.Map<File, Set<String>> listings = new java.util.HashMap<>();
        for (String path : indexedPaths(data)) {
            if (keep.contains(path)) continue;
            File file = new File(path);
            File parent = file.getParentFile();
            try {
                if (parent == null || file.exists() || !parent.isDirectory() || !parent.canRead()) continue;
                if (!listings.containsKey(parent)) {
                    String[] names = parent.list();
                    listings.put(parent, names == null ? null : new java.util.HashSet<>(java.util.Arrays.asList(names)));
                }
                Set<String> names = listings.get(parent);
                if (names != null && !names.contains(file.getName()) && !file.exists()) gone.add(path);
            } catch (SecurityException ignored) { /* 无法验证时保留 */ }
        }
        if (gone.isEmpty() || version != progressSeq || (app != null && !Util.hasAllFiles(app))) return 0;

        SharedPreferences.Editor edit = sp.edit();
        int removed = 0;
        for (String path : gone) {
            String hash = keyOf(path);
            for (String prefix : HISTORY_PREFIXES) {
                if (data.containsKey(prefix + hash)) { edit.remove(prefix + hash); removed++; }
            }
            for (String prefix : new String[]{K_VERT, K_COMIC_RTL, K_BRIGHT}) {
                if (data.containsKey(prefix + hash)) { edit.remove(prefix + hash); removed++; }
            }
            // 更老的 pg_ 键只存 32 位哈希，不能确认属于这本书，保留到下次读取时迁移。
            edit.remove(PATH_PREFIX + hash);
        }
        List<String> old = splitPathList((String) data.get(KEY_PROGRESS_INDEX));
        if (old.removeAll(gone)) edit.putString(KEY_PROGRESS_INDEX, joinPathList(old));
        if (version != progressSeq) return 0;
        edit.apply();
        progressSeq++;
        return removed;
    }

    // ============================================================
    //  恢复默认设置（1.13.5）
    // ============================================================

    /**
     * 「恢复默认设置」要清掉的键，**白名单**。
     *
     * <p>为什么是白名单而不是「不是数据键就删」：两种写法的失效方向完全不同。
     * <ul>
     *   <li>白名单忘了加 → 点了恢复默认，某个设置没变。用户看得见，再点一次就有了。
     *       最坏是「这功能不太好使」。</li>
     *   <li>黑名单忘了加 → 点了恢复默认，把用户的阅读进度擦了。
     *       不可逆，而且用户是来改设置的，不是来删数据的。</li>
     * </ul>
     * 所以宁可漏，不可误删。
     *
     * <p>加了新设置但忘了往这里加？{@code tools/next_volume_test/ResetDefaultsTest.java}
     * 会拿 Prefs.java 的源码做静态断言，把构建拉红。这条护栏是这套白名单能一直准的前提。
     *
     * <p>⚠️ 这里**故意不含**的东西：{@code recent} / {@code comic_recent} /
     * {@code pg2_} / {@code pg_} / {@code ot_} / {@code rt_} / {@code ds_} /
     * {@code vert_} / {@code br_} / {@code read_} —— 那些是用户攒下的数据
     * （最近列表、进度、阅读时长、每日统计、每本书的阅读模式、已读标记），
     * 各有自己的「清空…」入口，不该被「恢复默认设置」顺手带走。
     * {@code seen_at} 同理：它是「新」角标的时间基线，不是设置。
     */
    private static final String[] PREF_KEYS = {
            "scan_root_pdf", "scan_root_comic", "scan_root_novel", "novel_presets",
            "resume_pin_pdf", "resume_pin_comic", "resume_pin_novel",
            "ui_preset",            // 全局界面预设，不包含阅读纸色
            "dark",                 // 深色阅读背景
            "vertical",             // 纵向连续滚动
            "keepon",               // 屏幕常亮
            "auto_night",           // 夜间模式跟随系统
            "auto_crop",            // 自动裁白边
            "night_invert",         // 夜间反色
            "comic_anim_autoplay",  // 漫画动图自动播放
            "comic_tap_zoom",       // 漫画单击图片放大查看
            "novel_txt_cleaner",    // TXT 小说正文净化规则
            "fold_series",          // 按系列合并同名文件
            "brightness",           // 阅读亮度
            "auto_hide_sec",        // 工具栏自动收起
            "rtl_page",             // 横向从右往左
            "auto_next",            // 读完接下一卷
            "auto_read_speed",      // 自动阅读速度
            "page_gap",             // 纵向模式页间距
            "render_quality",       // 渲染质量档位
            "refresh_rate",         // 阅读页刷新率偏好
            "sort_mode",            // 排序方式
            "sub_info",             // 副标题显示
            "show_progress",        // 列表显示阅读进度
            "pdf_all_grid", "novel_all_grid",
            "home_layout_recent",   // 「最近」排布
            "recent_count",         // 最近列表数量
            "recent_filter",        // 「最近」的在读/已读筛选
            "excluded",             // 旧版共用名单（1.21.8 起只作迁移源，恢复默认会清掉）
            "excluded_pdf",         // PDF 排除目录（1.21.8）
            "excluded_comic",       // 漫画屏蔽文件夹（1.21.8）
            "excluded_novel",       // 小说屏蔽文件夹（1.23.0）
            "comic_grid",           // 漫画页列表/网格（1.16.2）
            "comic_cols",           // 旧版漫画网格列数（兼容读取）
            "comic_grid_recent", "comic_grid_all",
            "comic_cols_recent", "comic_cols_all",
            "comic_sort",           // 漫画页排序（1.19.0，两页共用一份）
            "comic_recent_filter",  // 漫画「最近」筛选（1.17.2，与书架分开）
            "novel_sort",           // 小说页排序（1.23.0）
            "novel_recent_filter",  // 小说「最近」筛选（1.23.0）
            "novel_text_size",      // 小说正文字号（1.23.0）
            "novel_font",           // 小说正文字体
            "novel_custom_font",    // 小说自选字体（文件独立存放）
            "novel_font_weight",    // 小说正文字重
            "novel_line_gap",       // 小说行距倍数（1.23.0）
            "novel_para_gap",       // 小说段距
            "novel_horizontal",    // 小说左右翻页（独立于 PDF / 漫画）
            "novel_paper",         // 小说正文背景（独立于应用主题）
            "novel_auto_speed",     // 小说自动滚动速度
    };

    /**
     * 把所有**设置项**恢复出厂值，返回清掉的键个数。
     *
     * <p>「更多」页分组折叠状态（{@code sec_*}）也一起恢复——那虽然不是功能设置，
     * 但恢复默认之后分组全展开成初始样子，比留着一堆上次的折叠状态更符合预期。
     *
     * <p>用 {@code apply()} 而不是 {@code commit()}：这不是关键写入。
     * 就算异步落盘失败，最坏是下次启动设置还是旧的，用户再点一次即可，
     * 不存在「丢了找不回来」的数据。同一进程内 recreate 之后读到的已经是新值。
     */
    public static int resetToDefaults() {
        SharedPreferences.Editor e = sp.edit();
        int n = 0;
        for (String k : PREF_KEYS) {
            if (sp.contains(k)) {
                e.remove(k);
                n++;
            }
        }
        // sec_* 是动态键（一个分组一个），不能列进白名单，只能扫快照
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("sec_") || k.startsWith("novel_style_book_")) {
                e.remove(k);
                n++;
            }
        }
        e.apply();
        return n;
    }

    // ============================================================
    //  备份：阅读进度 / 最近（1.13.1；书签与收藏 1.19.1 移除）
    // ============================================================

    /**
     * 把所有可带走的记录读成一个 {@link BackupFormat.Backup}。
     *
     */
    public static BackupFormat.Backup exportBackup() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        copyBackupRecent(getRecentRaw(), b.recent);
        copyBackupRecent(getComicRecentRaw(), b.comicRecent);
        copyBackupRecent(getNovelRecentRaw(), b.novelRecent);
        copyBackupRecent(getFavRaw(FAV_SCOPE_PDF), b.pdfFavorites);
        copyBackupRecent(getFavRaw(FAV_SCOPE_COMIC), b.comicFavorites);
        copyBackupRecent(getFavRaw(FAV_SCOPE_NOVEL), b.novelFavorites);
        java.util.LinkedHashSet<String> known = new java.util.LinkedHashSet<>();
        known.addAll(b.pdfFavorites);
        known.addAll(b.comicFavorites);
        known.addAll(b.novelFavorites);
        known.addAll(b.recent);
        known.addAll(b.comicRecent);
        known.addAll(b.novelRecent);
        java.util.Map<String, ?> data = sp.getAll();
        known.addAll(indexedPaths(data));
        for (int scope = SCOPE_PDF; scope <= SCOPE_NOVEL; scope++) {
            String pin = resumePin(scope);
            if (!pin.isEmpty()) known.add(pin);
        }
        Set<String> unresolved = unindexedHistory(data);
        for (String path : known) {
            unresolved.remove(keyOf(path));
            if (isTransientPath(path)) continue;
            Progress p = getProgress(path);
            NovelPosition novel = Util.isNovelName(path) ? getNovelPosition(path) : null;
            long rt = getReadSeconds(path), ot = getOpenTime(path);
            boolean opened = isRead(path);
            if (p != null || novel != null || rt > 0 || ot > 0 || opened) {
                b.progresses.add(new BackupFormat.BackupProgress(path, p, rt, ot, novel, opened));
            }
        }
        b.unresolvedRecords = unresolved.size();
        return b;
    }

    private static void copyBackupRecent(String raw, List<String> into) {
        for (String path : splitPathList(raw)) if (!isTransientPath(path)) into.add(path);
    }

    /** 私有目录和副本名同时匹配，外部目录内的同名原件仍可收藏、备份和接卷。 */
    static boolean isTransientPath(String p) {
        if (p == null || p.isEmpty()) return false;
        File file = new File(p);
        if (!Util.isCacheCopyName(file.getName())) return false;
        File cache = null;
        try { if (app != null) cache = app.getCacheDir(); }
        catch (RuntimeException ignored) { }
        return Util.isPrivateCopy(file, cache);
    }

    private static final int MAX_BACKUP_PATH_LEN = 4096;

    private static boolean validBackupPath(String path) {
        if (path == null || path.isEmpty() || path.length() > MAX_BACKUP_PATH_LEN) return false;
        if (!path.startsWith("/") || path.indexOf('\0') >= 0) return false;
        return !path.equals("/..") && !path.contains("/../") && !path.endsWith("/..");
    }

    public static BackupFormat.Backup parseBackup(String json) throws Exception {
        return parseBackup(new org.json.JSONObject(json));
    }

    static BackupFormat.Backup parseBackup(org.json.JSONObject o) throws Exception {
        int v = o.optInt("version", 0);
        if (v <= 0 || v > BackupFormat.VERSION) {
            throw new Exception("备份版本不支持：" + v);
        }
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.legacyRemovedFields = o.has("favourites") || o.has("bookmarks");
        int bad = parseBackupRecent(o.optJSONArray("recent"), b.recent)
                + parseBackupRecent(o.optJSONArray("comicRecent"), b.comicRecent)
                + parseBackupRecent(o.optJSONArray("novelRecent"), b.novelRecent);
        if (v >= 3) {
            bad += parseBackupRecent(o.optJSONArray("pdfFavorites"), b.pdfFavorites)
                    + parseBackupRecent(o.optJSONArray("comicFavorites"), b.comicFavorites)
                    + parseBackupRecent(o.optJSONArray("novelFavorites"), b.novelFavorites);
        }
        org.json.JSONArray ps = o.optJSONArray("progress");
        if (ps != null) {
            int limit = BackupFormat.checkedCount(ps.length());
            for (int i = 0; i < limit; i++) {
                org.json.JSONObject e = ps.optJSONObject(i);
                if (e == null) { bad++; continue; }
                String path = e.optString("path", "");
                if (!validBackupPath(path)) { bad++; continue; }
                Progress p = null;
                if (e.has("page")) {
                    int pg = Math.max(0, e.optInt("page", 0));
                    int tot = Math.max(0, e.optInt("total", 0));
                    if (tot > 0 || pg == 0) {
                        p = new Progress(pg, tot, (float) e.optDouble("ratio", 0));
                    } else {
                        bad++;
                    }
                }
                NovelPosition novel = v >= 2 && Util.isNovelName(path) && e.has("chapter")
                        ? new NovelPosition(e.optInt("chapter", 0), e.optInt("chapters", 0),
                                e.optInt("character", -1), (float) e.optDouble("chapterFraction", 0),
                                e.optBoolean("finished", false), v >= 3 ? e.optInt("illustration", -1) : -1) : null;
                long readSec = Math.max(0L, e.optLong("readSeconds", 0));
                long openTime = Math.max(0L, e.optLong("openTime", 0));
                b.progresses.add(new BackupFormat.BackupProgress(path, p,
                        readSec, openTime, novel, e.optBoolean("opened", false)));
            }
        }
        b.badEntries = bad;
        return b;
    }

    private static int parseBackupRecent(org.json.JSONArray array, List<String> into) {
        int bad = 0;
        if (array == null) return bad;
        int limit = BackupFormat.checkedCount(array.length());
        for (int i = 0; i < limit; i++) {
            Object item = array.opt(i);
            if (item instanceof String && validBackupPath((String) item)) into.add((String) item);
            else bad++;
        }
        return bad;
    }

    /**
     * 把备份并进来。
     *
     * <p><b>合并规则（不是覆盖）</b>：
     * <ul>
     *   <li>进度：取<b>更靠后</b>的那一条（用页码比，同页再看页内比例），
     *       这样拿旧备份恢复不会把已经读过的位置倒退回去；</li>
     *   <li>阅读时长：取两边更大的值，不做加法——否则来回导两次时长就翻倍；</li>
     *   <li>最近打开时间：取较新的那个（排序用）；</li>
     *   <li>最近列表：并集，本地已有顺序在前，新来的追加。</li>
     * </ul>
     * 「覆盖本地」对这类不可再生数据太危险：用户点错一次就回到解放前。
     */
    public static MergeResult mergeBackup(BackupFormat.Backup b) { return mergeBackup(b, true); }

    static MergeResult previewBackup(BackupFormat.Backup b) { return mergeBackup(b, false); }

    private static MergeResult mergeBackup(BackupFormat.Backup b, boolean apply) {
        MergeResult res = new MergeResult();
        SharedPreferences.Editor batch = apply ? sp.edit() : null;
        boolean batchChanged = false;
        // 一个 Editor 在 apply 前无法读到前一行的写入。预览和落盘都先按路径合成唯一记录。
        java.util.Map<String, BackupFormat.BackupProgress> records = new java.util.LinkedHashMap<>();
        for (BackupFormat.BackupProgress bp : b.progresses) {
            if (!validBackupPath(bp.path) || isTransientPath(bp.path)) continue;
            records.merge(bp.path, bp, BackupFormat::mergeRecords);
        }
        for (BackupFormat.BackupProgress bp : records.values()) {
            Progress local = getProgress(bp.path, apply);
            NovelPosition localNovel = Util.isNovelName(bp.path) ? getNovelPosition(bp.path, apply) : null;
            String key = keyOf(bp.path);
            if (BackupFormat.isFurther(bp, local, localNovel)) {
                if (apply) {
                    if (bp.novel != null) {
                        batch.putInt(K_NOVEL_CH + key, bp.novel.chapter);
                        batch.putString(K_NOVEL_BOOK + key, bp.novel.encode());
                        if (bp.progress != null) {
                            writeProgress(batch, bp.path, bp.progress.page, bp.progress.total, bp.progress.ratio);
                        } else {
                            batch.remove("pg2_" + key).remove("pg_" + bp.path.hashCode());
                        }
                    } else if (bp.progress != null) {
                        writeProgress(batch, bp.path, bp.progress.page, bp.progress.total, bp.progress.ratio);
                    }
                    batchChanged = true;
                }
                res.progressUpdated++;
            } else if (local != null || localNovel != null) res.progressKept++;
            if (!apply) continue;
            if (bp.opened && !isRead(bp.path)) {
                batch.putBoolean("read_" + key, true);
                batchChanged = true;
            }
            long localRt = getReadSeconds(bp.path);
            if (bp.readSeconds > localRt) {
                batch.putLong("rt_" + key, bp.readSeconds);
                batchChanged = true;
            }
            if (bp.openTime > getOpenTime(bp.path)) {
                batch.putLong("ot_" + key, bp.openTime);
                batchChanged = true;
            }
            if (!sp.contains(PATH_PREFIX + key)) {
                batch.putString(PATH_PREFIX + key, bp.path);
                batchChanged = true;
            }
        }
        if (apply && batchChanged) {
            batch.apply();
            progressSeq++;
        }

        // ---- 最近（并集）----
        res.recentAdded = mergePathList(apply, "recent", b.recent, Util::isPdfName);
        res.recentAdded += mergePathList(apply, "comic_recent", b.comicRecent,
                p -> p.startsWith("/") && (Util.isComicContainerName(p) || !new File(p).isFile()));
        res.recentAdded += mergePathList(apply, "novel_recent", b.novelRecent, Util::isNovelName);
        res.favoritesAdded = mergePathList(apply, "fav_pdf", b.pdfFavorites, p -> p.startsWith("/") && Util.isPdfName(p));
        // A folder comic may have been transferred after importing the backup.
        res.favoritesAdded += mergePathList(apply, "fav_comic", b.comicFavorites, p -> p.startsWith("/")
                && (Util.isComicContainerName(p) || !new File(p).isFile()));
        res.favoritesAdded += mergePathList(apply, "fav_novel", b.novelFavorites, p -> p.startsWith("/") && Util.isNovelName(p));
        res.legacyRemovedFields = b.legacyRemovedFields;
        return res;
    }

    /** Run on the UI thread so the merge and path-list updates cannot race a reader write. */
    static boolean relinkBook(String oldPath, File chosen) {
        return relinkBook(oldPath, chosen, -1);
    }

    static boolean relinkBook(String oldPath, File chosen, int scope) {
        if (oldPath == null || !oldPath.startsWith("/") || new File(oldPath).exists()
                || isTransientPath(oldPath) || !(scope < 0 ? BookRelink.fits(oldPath, chosen)
                : BookRelink.fitsPicked(oldPath, chosen, scope))) return false;
        String path = Util.canonicalPath(chosen.getAbsolutePath());
        if (isTransientPath(path)) return false;
        BackupFormat.BackupProgress record = new BackupFormat.BackupProgress(path, getProgress(oldPath),
                getReadSeconds(oldPath), getOpenTime(oldPath),
                Util.isNovelName(oldPath) ? getNovelPosition(oldPath) : null, isRead(oldPath));
        String newKey = keyOf(path);
        SharedPreferences.Editor editor = sp.edit();
        NovelPosition current = Util.isNovelName(path) ? getNovelPosition(path) : null;
        if (BackupFormat.isFurther(record, getProgress(path), current)) {
            if (record.progress != null) writeProgress(editor, path, record.progress.page, record.progress.total, record.progress.ratio);
            if (record.novel != null) editor.putInt(K_NOVEL_CH + newKey, record.novel.chapter)
                    .putString(K_NOVEL_BOOK + newKey, record.novel.encode());
        }
        if (record.opened) editor.putBoolean("read_" + newKey, true);
        if (record.readSeconds > getReadSeconds(path)) editor.putLong("rt_" + newKey, record.readSeconds);
        if (record.openTime > getOpenTime(path)) editor.putLong("ot_" + newKey, record.openTime);
        for (String key : new String[]{"recent", "comic_recent", "novel_recent", "fav_pdf", "fav_comic", "fav_novel"}) {
            List<String> values = splitPathList(sp.getString(key, ""));
            int index = values.indexOf(oldPath);
            if (index >= 0) {
                values.set(index, path);
                editor.putString(key, joinPathList(new java.util.ArrayList<>(new java.util.LinkedHashSet<>(values))));
            }
        }
        String hash = keyOf(oldPath);
        List<String> legacy = splitPathList(sp.getString(KEY_PROGRESS_INDEX, ""));
        if (legacy.remove(oldPath)) editor.putString(KEY_PROGRESS_INDEX, joinPathList(legacy));
        editor.remove(PATH_PREFIX + hash).putString(PATH_PREFIX + newKey, path);
        for (int shelf = SCOPE_PDF; shelf <= SCOPE_NOVEL; shelf++) {
            if (oldPath.equals(resumePin(shelf))) editor.putString(resumePinKey(shelf), path);
        }
        if (Util.isNovelName(path)) {
            for (String prefix : new String[]{"txt_enc_", BOOK_STYLE_PREFIX}) {
                String oldValue = sp.getString(prefix + hash, null);
                if (oldValue != null && !sp.contains(prefix + newKey)) editor.putString(prefix + newKey, oldValue);
                editor.remove(prefix + hash);
            }
        }
        editor.remove("pg2_" + hash).remove("pg_" + oldPath.hashCode()).remove(K_NOVEL_CH + hash)
                .remove(K_NOVEL_BOOK + hash).remove("rt_" + hash).remove("ot_" + hash).remove("read_" + hash).apply();
        progressSeq++;
        return true;
    }

    /** 把一批路径并进一个「路径列表」设置项，返回新增条数（保留本地原有顺序） */
    private static int mergePathList(boolean apply, String key, List<String> add, java.util.function.Predicate<String> accept) {
        java.util.List<String> cur = splitPathList(sp.getString(key, ""));
        java.util.Set<String> have = new java.util.HashSet<>(cur);
        int n = 0;
        for (String p : add) {
            if (p == null || p.isEmpty() || isTransientPath(p) || !accept.test(p) || have.contains(p)) continue;
            cur.add(p);
            have.add(p);
            n++;
        }
        if (apply && n > 0) sp.edit().putString(key, joinPathList(cur)).apply();
        return n;
    }

    /** {@link #mergeBackup} 的结果，用来给用户一句实话：到底进了多少 */
    public static final class MergeResult {
        /** 旧备份里的收藏/书签被忽略过（1.20.0） */
        public boolean legacyRemovedFields;
        public int progressUpdated, progressKept;
        public int recentAdded;
        public int favoritesAdded;

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("阅读进度补齐或推进 ").append(progressUpdated).append(" 条");
            if (progressKept > 0) sb.append("\n保留本机阅读进度 ").append(progressKept).append(" 条");
            if (recentAdded > 0) sb.append("\n最近记录 +").append(recentAdded);
            sb.append("\n新增收藏 ").append(favoritesAdded).append(" 本");
            if (legacyRemovedFields) {
                sb.append("\n早期版本的旧收藏 / 书签格式不受支持，未导入这部分");
            }
            return sb.toString();
        }
    }

    // ---------- 排除 / 屏蔽名单（1.21.8 拆成两份）----------
    //
    // 为什么要拆：1.21.7 之前只有一份 `excluded`，PDF 和漫画共用，于是在漫画页
    // 屏蔽一个文件夹，那个目录里的 PDF 也会从首页消失 —— 两件事本来无关。
    // 现在 PDF 走 `excluded_pdf`、漫画走 `excluded_comic`，互不干扰。
    // 1.23.0 起小说有自己的一份 `excluded_novel`——同理：
    // 屏蔽一个漫画目录不该把里面的 txt 也藏起来。
    /** 排除名单归属：首页 PDF */
    private static String resumePinKey(int scope) {
        return scope == SCOPE_COMIC ? "resume_pin_comic" : scope == SCOPE_NOVEL ? "resume_pin_novel" : "resume_pin_pdf";
    }

    static String resumePin(int scope) {
        if (scope == SCOPE_COMIC) return sp.getString("resume_pin_comic", "");
        if (scope == SCOPE_NOVEL) return sp.getString("resume_pin_novel", "");
        return sp.getString("resume_pin_pdf", "");
    }

    static void setResumePin(int scope, String path) {
        SharedPreferences.Editor e = sp.edit();
        if (path == null) e.remove(resumePinKey(scope)); else e.putString(resumePinKey(scope), path);
        e.apply();
        progressSeq++;
    }

    static TxtNovelSource.Encoding txtEncoding(String path) {
        return TxtNovelSource.Encoding.fromKey(sp.getString("txt_enc_" + keyOf(path), null));
    }

    static void setTxtEncoding(String path, TxtNovelSource.Encoding encoding) {
        String key = "txt_enc_" + keyOf(path);
        SharedPreferences.Editor edit = sp.edit();
        if (encoding == TxtNovelSource.Encoding.AUTO) edit.remove(key);
        else edit.putString(key, encoding.name());
        edit.apply();
    }

    static String scanRoot(int scope) {
        if (scope == SCOPE_COMIC) return sp.getString("scan_root_comic", "");
        if (scope == SCOPE_NOVEL) return sp.getString("scan_root_novel", "");
        return sp.getString("scan_root_pdf", "");
    }

    static void setScanRoot(int scope, String path) {
        String key = scope == SCOPE_COMIC ? "scan_root_comic"
                : scope == SCOPE_NOVEL ? "scan_root_novel" : "scan_root_pdf";
        SharedPreferences.Editor edit = sp.edit();
        if (path.isEmpty()) edit.remove(key); else edit.putString(key, path);
        edit.apply();
    }

    public static final int SCOPE_PDF = 0;
    /** 排除名单归属：漫画页 */
    public static final int SCOPE_COMIC = 1;
    /** 排除名单归属：小说页（1.23.0） */
    public static final int SCOPE_NOVEL = 2;

    /**
     * 扫描时要跳过的目录路径，用 \u0001 分隔。
     *
     * <p>⚠️ 键名必须**写死在调用参数里**（不能先算个变量再传）：
     * {@code tools/next_volume_test/ResetDefaultsTest} 靠正则扫
     * `sp.getXxx(...)` 参数区的字符串字面量来核对白名单，
     * 绕一层函数就会漏扫，那条护栏当场失效。
     */
    public static String getExcludedRaw(int scope) {
        if (scope == SCOPE_COMIC) return sp.getString("excluded_comic", "");
        if (scope == SCOPE_NOVEL) return sp.getString("excluded_novel", "");
        return sp.getString("excluded_pdf", "");
    }

    public static void setExcludedRaw(int scope, String v) {
        if (scope == SCOPE_COMIC) { sp.edit().putString("excluded_comic", v).apply(); return; }
        if (scope == SCOPE_NOVEL) { sp.edit().putString("excluded_novel", v).apply(); return; }
        sp.edit().putString("excluded_pdf", v).apply();
    }

    /** 这一份名单里的所有目录（已还原转义） */
    public static java.util.List<String> excludedDirs(int scope) {
        return splitPathList(getExcludedRaw(scope));
    }

    /**
     * 该目录是否被排除。
     *
     * <p>⚠️ 必须按**目录边界**比较，不能裸用 `startsWith`：
     * `/Download/PDF/示例A` 是 `/Download/PDF/示例ATEST` 的前缀，
     * 但它们是两个不同的目录。裸 startsWith 会把后者一起误杀
     * （真机实测：排除「示例A」后「示例ATEST」跟着消失）。
     *
     * <p>规则：完全相等，或者前缀后紧跟 `/`（即它是被排除目录的子目录）。
     */
    private static final String[] EXCL_CACHE_RAW = new String[3];
    private static final String[][] EXCL_CACHE_DIRS = new String[3][];

    public static boolean isExcluded(String dirPath, int scope) {
        if (dirPath == null) return false;
        int idx = scope == SCOPE_COMIC ? 1 : scope == SCOPE_NOVEL ? 2 : 0;
        String raw = getExcludedRaw(scope);
        if (raw.isEmpty()) return false;
        String[] dirs;
        synchronized (EXCL_CACHE_RAW) {
            if (EXCL_CACHE_DIRS[idx] == null || !raw.equals(EXCL_CACHE_RAW[idx])) {
                java.util.List<String> parsed = new java.util.ArrayList<>();
                for (String p : raw.split("\u0001")) {
                    if (!p.isEmpty()) parsed.add(trimSlash(unescSep(p)));
                }
                EXCL_CACHE_RAW[idx] = raw;
                EXCL_CACHE_DIRS[idx] = parsed.toArray(new String[0]);
            }
            dirs = EXCL_CACHE_DIRS[idx];
        }
        String target = trimSlash(dirPath);
        for (String excl : dirs) {
            if (target.equals(excl)) return true;
            if (target.length() > excl.length() && target.charAt(excl.length()) == '/'
                    && target.startsWith(excl)) return true;
        }
        return false;
    }

    /** 去掉末尾的斜杠，避免 `a/` 与 `a` 被当成两个目录 */
    private static String trimSlash(String s) {
        int end = s.length();
        while (end > 1 && s.charAt(end - 1) == '/') end--;
        return s.substring(0, end);
    }

    public static void addExcluded(String dirPath, int scope) {
        if (dirPath == null || dirPath.isEmpty() || isExcluded(dirPath, scope)) return;
        setExcludedRaw(scope, getExcludedRaw(scope) + escSep(dirPath) + "\u0001");
    }

    /**
     * 把路径里的 U+0001 转义掉。
     *
     * <p>为什么必须做：`excluded` / `recent` / `fav` 都是「用 U+0001 拼多值」，
     * 直接拼用户路径的话，**目录名里含 U+0001 就会把这一条劈成两半**。
     * 后果很具体：排除 `/sdcard/PDF/a\u0001b` 之后，split 出来会多出
     * `/sdcard/PDF/a`，于是那个目录被**误判为"已排除"** —— 用户发现
     * 某几个文件夹莫名其妙不见了，还找不到原因。
     *
     * <p>实测 Android 的 sdcardfs **允许**文件名/目录名含 U+0001
     * （只禁 `/` 和 NUL），所以这条路是真能走到的，不是理论问题。
     *
     * <p>转义规则跟 {@code ScanCache} 保持一致：`\` → `\\`、U+0001 → `\1`。
     */
    private static String escSep(String s) {
        if (s.indexOf('\\') < 0 && s.indexOf('\u0001') < 0) return s;   // 常见情况零开销
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\') sb.append("\\\\");
            else if (ch == '\u0001') sb.append("\\1");
            else sb.append(ch);
        }
        return sb.toString();
    }

    /** {@link #escSep} 的逆操作 */
    private static String unescSep(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 >= s.length()) { sb.append(ch); continue; }
            char nx = s.charAt(++i);
            if (nx == '\\') sb.append('\\');
            else if (nx == '1') sb.append('\u0001');
            else sb.append('\\').append(nx);       // 未知转义原样保留
        }
        return sb.toString();
    }

    /**
     * 把「用 U+0001 拼起来的多个路径」拆成 List，并逐项还原转义。
     *
     * <p>给 recent / comic_recent / excluded 三处共用。调用点别再自己
     * `raw.split("\u0001")` ——那会跳过还原，含 U+0001 或反斜杠的路径会错位。
     */
    public static java.util.List<String> splitPathList(String raw) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String p : raw.split("\u0001")) {
            if (!p.isEmpty()) out.add(unescSep(p));
        }
        return out;
    }

    /** 把一组路径拼成存储串（逐项转义） */
    public static String joinPathList(java.util.List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String p : list) {
            if (p == null || p.isEmpty()) continue;
            sb.append(escSep(p)).append('\u0001');
        }
        return sb.toString();
    }

    public static void removeExcluded(String dirPath, int scope) {
        StringBuilder sb = new StringBuilder();
        for (String p : getExcludedRaw(scope).split("\u0001")) {
            if (p.isEmpty() || unescSep(p).equals(dirPath)) continue;
            sb.append(p).append('\u0001');
        }
        setExcludedRaw(scope, sb.toString());
    }

    /**
     * 1.21.8 一次性迁移：把 1.21.7 及之前那份共用的 {@code excluded}
     * 复制到两份新名单里，谁的条目都不丢，然后把旧键置空。
     *
     * <p>为什么两边都复制而不是只给 PDF：旧版本那条名单**同时**影响
     * PDF 和漫画（{@code Util.walk} 当时不看归属），只给一边等于悄悄
     * 取消掉另一边的排除。宁可让用户手动删掉多余的，也别替他丢。
     */
    private static void migrateExcludedOnce() {
        if (sp.getBoolean("excluded_split_done", false)) return;
        String legacy = sp.getString("excluded", "");
        android.content.SharedPreferences.Editor e = sp.edit();
        if (legacy != null && !legacy.isEmpty()) {
            if (sp.getString("excluded_pdf", "").isEmpty()) e.putString("excluded_pdf", legacy);
            if (sp.getString("excluded_comic", "").isEmpty()) e.putString("excluded_comic", legacy);
            e.putString("excluded", "");
        }
        e.putBoolean("excluded_split_done", true);
        e.apply();
    }

    // ---------- 内部 ----------

    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final int KEY_CACHE_MAX = 2048;
    private static final java.util.LinkedHashMap<String, String> KEY_CACHE =
            new java.util.LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, String> eldest) {
                    return size() > KEY_CACHE_MAX;
                }
            };

    /** 路径 -> 稳定短键（SHA-256 前 16 位十六进制，带内存 LRU 缓存与查表格式化） */
    static String keyOf(String path) {
        if (path == null) return "null";
        synchronized (KEY_CACHE) {
            String cached = KEY_CACHE.get(path);
            if (cached != null) return cached;
        }
        String computed;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(path.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            char[] out = new char[16];
            for (int i = 0; i < 8; i++) {
                int v = d[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            computed = new String(out);
        } catch (Throwable t) {
            // 极端情况（provider 缺失）退回 hashCode，至少不崩
            computed = "h" + Integer.toHexString(path.hashCode());
        }
        synchronized (KEY_CACHE) {
            KEY_CACHE.put(path, computed);
        }
        return computed;
    }

    /** 该路径上次打开时间（供排序用） */
    public static long lastOpen(String path) {
        return getOpenTime(path);
    }

    // ================= 每日阅读时长（1.12.7） =================
    //
    // 为什么要单独记「哪一天的」：
    //   原来只有 rt_<key>（每本书的累计秒数），能回答「这本书我读了多久」，
    //   回答不了「我今天读了多久」。而「每天读一会儿」是这类工具最容易做
    //   也最有用的反馈——数据本来就在手上，只是没按天拆开。
    //
    // 存法：ds_<yyyy-MM-dd> = 当天秒数。键里带日期，读今天不用解析，
    //   清理也简单（按前缀扫一遍、只留最近 KEEP_DAYS 天）。
    //   不存成「一条大 JSON」是有意的：条目会天长日久地长，而
    //   SharedPreferences 每次读写都是整份 XML，宁可多几个小键。

    /** 每日记录保留天数（超过就丢，够「最近一周」和「累计」用） */
    static final int KEEP_DAYS = 60;

    private static String dayKey(long atMs) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(atMs);
        return String.format(java.util.Locale.US, "%04d-%02d-%02d",
                c.get(java.util.Calendar.YEAR),
                c.get(java.util.Calendar.MONTH) + 1,
                c.get(java.util.Calendar.DAY_OF_MONTH));
    }

    /** 今天（本地时区）的日期键，形如 2026-10-28 */
    public static String todayKey() {
        return dayKey(System.currentTimeMillis());
    }

    /** 某一天的阅读秒数；键是 {@link #dayKey} 格式的日期 */
    public static long getDaySeconds(String day) {
        if (day == null || day.length() == 0) return 0;
        return sp.getLong("ds_" + day, 0);
    }

    /** 今天已读秒数 */
    public static long getTodaySeconds() {
        return getDaySeconds(todayKey());
    }

    /**
     * 给「某一天」加阅读秒数。
     *
     * <p>用 {@code commit()} 而不是 {@code apply()}：调用点全在 onPause / 切书
     * 这类「马上就要被系统杀进程」的时刻，异步落盘有丢最后一段的风险；
     * 单次写入量极小，同步写不心疼。
     */
    public static void addDaySeconds(String day, long sec) {
        if (day == null || day.length() == 0 || sec <= 0) return;
        long cur = getDaySeconds(day);
        // 单日上限 24 小时，防计时器异常把数字写飞
        long next = Math.min(cur + Math.min(sec, 24 * 3600L), 24 * 3600L);
        sp.edit().putLong("ds_" + day, next).apply();
        pruneDays();
    }

    /** 把当前这段阅读秒数记到今天这一栏（失败/0 秒直接忽略） */
    public static void addTodaySeconds(long sec) {
        addDaySeconds(todayKey(), sec);
    }

    /**
     * 把一段阅读秒数记到「这段阅读开始的那一天」。
     *
     * <p>🔴 1.13.2 修的真 bug：原来结算一律走 {@link #addTodaySeconds}，
     * 用的是**结算那一刻**的日期。而结算点只有 onPause / onDestroy / 切书
     * 三处 —— 睡前 23:50 开始看、00:10 退出，整段 20 分钟会全部记进
     * **第二天**，前一天反而是 0。而且方向是恒定的（总往「更晚的一天」错），
     * 所以「昨天读了 0 分钟」「今天一睁眼就 20 分钟」这种记录一眼就能看出歪。
     *
     * <p>跨零点的那一段怎么分？这里按**开始那天整体入账**，不做拆分：
     * 拆分需要知道中间每一秒的落点，而计时本身只有一个开始时刻和一个结束时刻，
     * 硬拆只会得到一串看起来精确、其实是猜的数字。整段归开始那天，
     * 至少保证「每天有没有读」这个判断是准的。
     *
     * <p>{@code startMs} 为 0 或者已经不合法（负数、比现在还晚）时退回今天。
     */
    public static void addReadingSpan(long startMs, long sec) {
        long now = System.currentTimeMillis();
        if (startMs <= 0 || startMs > now) {
            addTodaySeconds(sec);
            return;
        }
        addDaySeconds(dayKey(startMs), sec);
    }

    /** 最近 N 天（含今天）的每日秒数，下标 0 = 今天，1 = 昨天…… */
    public static long[] getRecentDaysSeconds(int n) {
        long[] out = new long[Math.max(0, n)];
        java.util.Calendar c = java.util.Calendar.getInstance();
        // 日历按「日」回退，避开手动算月份天数、闰年、夏令时那些坑
        for (int i = 0; i < out.length; i++) {
            out[i] = getDaySeconds(dayKey(c.getTimeInMillis()));
            c.add(java.util.Calendar.DAY_OF_MONTH, -1);
        }
        return out;
    }

    /** 单次快照同时统计累计阅读秒数与活跃天数，避免连调两次 sp.getAll()。 */
    public static long[] getTotalAndActiveDays() {
        long sum = 0;
        long days = 0;
        for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (!e.getKey().startsWith("ds_")) continue;
            Object v = e.getValue();
            if (v instanceof Long) {
                long sec = (Long) v;
                sum += sec;
                if (sec > 0) days++;
            }
        }
        return new long[]{sum, days};
    }

    /** 目前记了几天（有非零秒数的天数） */
    public static int getActiveDays() {
        return (int) getTotalAndActiveDays()[1];
    }

    /** 累计阅读秒数（所有天加起来，不等于「每本书之和」——换设备/清记录后可能有差） */
    public static long getTotalSeconds() {
        return getTotalAndActiveDays()[0];
    }

    /**
     * 只保留最近 {@link #KEEP_DAYS} 天，其余删掉。
     *
     * <p>不清理的话，一天一个键，几年后就是几百上千个键躺在
     * 那份 XML 里，每次读写都得整份解析。这里按日期字符串比较即可
     * （yyyy-MM-dd 定长、字典序就是时间序，不需要真的解析回 Date）。
     */
    private static void pruneDays() {
        // ⚠️ 1.13.2 修：这里原来是 `for (String k : sp.getAll().keySet())`。
        //
        // getAll() 每次都 synchronized 地**整份深拷贝**（new HashMap(mMap)），
        // 而它写在 for 的**条件**里 —— 每轮迭代都重新调用一次。键有 N 个就是
        // N 次全量拷贝，退化成 O(N²)。更糟的是调用链在**主线程**：
        // settleReadSeconds → addTodaySeconds → addDaySeconds → pruneDays，
        // 而 addDaySeconds 里面还是同步 commit()（再写一次盘）。
        // 每退出一次阅读页都要付这笔账，键多时就是可感知的卡顿。
        //
        // 现在：循环前只取一次快照。另外加一道「一天最多扫一次」的闸，
        // 同一天里反复进出阅读页不再重复扫。
        String today = todayKey();
        if (today.equals(lastPrunedDay)) return;
        lastPrunedDay = today;

        java.util.Calendar c = java.util.Calendar.getInstance();
        c.add(java.util.Calendar.DAY_OF_MONTH, -(KEEP_DAYS - 1));
        String oldest = dayKey(c.getTimeInMillis());
        // 先落到局部变量：只深拷贝一次，循环里反复调用 getAll() 是 1.13.2 前的老 bug
        java.util.Map<String, ?> snapshot = sp.getAll();
        SharedPreferences.Editor ed = null;
        for (String k : snapshot.keySet()) {
            if (!k.startsWith("ds_") || k.length() != 13) continue;   // ds_ + 10 位日期
            if (k.substring(3).compareTo(oldest) >= 0) continue;
            if (ed == null) ed = sp.edit();
            ed.remove(k);
        }
        if (ed != null) ed.apply();
    }

    /** 上一次执行 pruneDays 的日期键（同一天不重复扫，见 pruneDays 里的注释） */
    private static volatile String lastPrunedDay = "";

    /** 清零所有每日记录（「更多 → 阅读统计」里的重置按钮用） */
    public static void clearDailyStats() {
        SharedPreferences.Editor ed = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("ds_")) ed.remove(k);
        }
        ed.apply();
    }
}
