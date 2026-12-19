package com.rita.pdftool;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** 设置首页只呈现分类入口；各分类进入后才创建对应设置行。 */
public class MoreView extends LinearLayout {
    private enum Page {
        APPEARANCE("外观", "界面预设 · 深浅模式", R.drawable.ic_settings_appearance),
        QUICK("常用开关", "常亮 · 续播 · 连播 · 预览", R.drawable.ic_tune),
        TYPOGRAPHY("排版与阅读", "小说排版 · TXT 编码 · 翻页方式", R.drawable.ic_typography),
        READING("翻页与自动阅读", "阅读方式 · 页间距 · 裁边与自动收起", R.drawable.ic_settings_reading),
        LIBRARY("书库与扫描", "智能书库 · 重复检测 · 目录管理", R.drawable.ic_folder),
        VIDEO("视频", "缩略图 · 续播 · 自动播放与目录", R.drawable.ic_media_video),
        RECORDS("记录与备份", "导出 / 导入 · 重新关联 · 清空记录", R.drawable.ic_settings_records),
        ADVANCED("高级与维护", "渲染 · 缓存 · 清理与重置", R.drawable.ic_gear),
        ABOUT("关于", "版本 · 更新 · 引擎 · 诊断", R.drawable.ic_settings_records);

        final String title, subtitle;
        final int icon;

        Page(String title, String subtitle, int icon) {
            this.title = title;
            this.subtitle = subtitle;
            this.icon = icon;
        }
    }

    private final Context ctx;
    private final TextView heading;
    private final TextView subtitle;
    private final ImageView back;
    private final LinearLayout rootActions;
    private final ScrollView scroll;
    private final LinearLayout body;
    private Page page;
    private TextView excludedPdfValue;
    private TextView excludedComicValue;
    private TextView excludedNovelValue;
    private TextView videoCacheValue;
    private boolean checkingVideoRecords;
    private boolean clearingVideoCache;

    public MoreView(Context c) {
        super(c);
        ctx = c;
        setOrientation(VERTICAL);
        setBackgroundColor(Palette.canvasBg(c));

        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(dp(20), dp(10), dp(18), dp(8));
        header.setMinimumHeight(dp(64));
        header.setBackgroundColor(Palette.canvasBg(c));
        back = Ui.iconButton(c, R.drawable.ic_back, "返回设置列表", this::onBack);
        LayoutParams bp = new LayoutParams(dp(48), dp(48));
        bp.setMarginEnd(dp(12));
        header.addView(back, bp);

        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(VERTICAL);
        heading = Ui.title(c, "", 26);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        subtitle = Ui.text(c, "", 12.5f, Palette.textSub(c));
        subtitle.setPadding(0, dp(5), 0, 0);
        titles.addView(heading);
        titles.addView(subtitle);
        header.addView(titles, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        rootActions = new LinearLayout(c);
        rootActions.setVisibility(GONE);
        header.addView(rootActions);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        scroll = new ScrollView(c);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, Glass.navInsetPx(c));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> header.setElevation(y > dp(10) ? dp(5) : 0));
        body = new LinearLayout(c);
        body.setOrientation(VERTICAL);
        body.setPadding(0, dp(4), 0, dp(24));
        scroll.addView(body);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        showPage(null, 0);
    }

    boolean onBack() {
        if (page == null) return false;
        showPage(page == Page.READING ? Page.TYPOGRAPHY : page == Page.VIDEO ? Page.QUICK : null, 0);
        return true;
    }

    private void addRootAction(int icon, String label, Runnable action) {
        LayoutParams space = new LayoutParams(dp(46), dp(46));
        space.setMarginStart(dp(4));
        rootActions.addView(Ui.iconButton(ctx, icon, label, action), space);
    }

    private void scrollToOverviewTop() { scroll.smoothScrollTo(0, 0); }

    boolean isDetailPage() { return page != null; }

    void saveNavigation(android.os.Bundle state) {
        if (page == null) return;
        state.putString("more_page", page.name());
        state.putInt("more_scroll", scroll.getScrollY());
    }

    void restoreNavigation(android.os.Bundle state) {
        String name = state.getString("more_page");
        if (name == null) return;
        try {
            showPage(Page.valueOf(name), state.getInt("more_scroll"));
        } catch (IllegalArgumentException ignored) {
            // 旧版分类的名字失效时留在首页。
        }
    }

    void showLibrarySettings() { showPage(Page.LIBRARY, 0); }

    private void showPage(Page next, int scrollY) {
        Page previous = page;
        page = next;
        back.setVisibility(next == null ? GONE : VISIBLE);
        rootActions.setVisibility(GONE);
        heading.setTextSize(next == null ? 26 : 20);
        heading.setText(next == null ? "更多" : next.title);
        subtitle.setText(next == null ? "预设 · 阅读 · 书库 · 视频 · 备份" : pageSubtitle(next));
        body.removeAllViews();
        excludedPdfValue = null;
        excludedComicValue = null;
        excludedNovelValue = null;
        videoCacheValue = null;
        if (next == null) buildOverview();
        else buildSettings(next);
        ((MainActivity) ctx).settingsChromeChanged(next != null);
        scroll.scrollTo(0, 0);
        if (scrollY > 0) scroll.post(() -> {
            if (page == next) scroll.scrollTo(0, scrollY);
        });
        if (previous != next) {
            PageMotion.enter(body, next == null ? -14 : 26, 0, 0);
            PageMotion.stagger(body, 0);
        }
    }

    private String appearanceModeLabel() {
        if (Prefs.isAutoNight()) return "跟随系统深色";
        return ((BaseActivity) ctx).isDarkNow() ? "深色模式" : "浅色模式";
    }

    private String pageSubtitle(Page dest) {
        if (dest == Page.APPEARANCE) return "界面预设 · " + appearanceModeLabel();
        return dest.subtitle;
    }

    private void buildOverview() {
        LinearLayout identity = new LinearLayout(ctx);
        identity.setGravity(Gravity.CENTER_VERTICAL);
        identity.setPadding(dp(14), dp(14), dp(14), dp(14));
        Ui.card(identity, 18);
        UiPreset colors = Palette.preset(ctx);
        android.widget.FrameLayout iconBox = new android.widget.FrameLayout(ctx);
        iconBox.setBackground(Ui.rect(0xFFF6F2E8, dp(14)));
        iconBox.setClipToOutline(true);
        ImageView bg = new ImageView(ctx);
        bg.setImageResource(R.drawable.ic_launcher_background);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconBox.addView(bg, new android.widget.FrameLayout.LayoutParams(-1, -1));
        ImageView fg = new ImageView(ctx);
        fg.setImageResource(R.drawable.ic_launcher_foreground);
        fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconBox.addView(fg, new android.widget.FrameLayout.LayoutParams(-1, -1));
        LayoutParams avatarSpace = new LayoutParams(dp(48), dp(48));
        avatarSpace.setMarginEnd(dp(13));
        identity.addView(iconBox, avatarSpace);
        LinearLayout copy = new LinearLayout(ctx);
        copy.setOrientation(VERTICAL);
        TextView title = Ui.text(ctx, ctx.getString(R.string.app_name), 15.5f, Palette.textMain(ctx));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        copy.addView(title);
        TextView hint = Ui.text(ctx, "版本 " + BuildConfig.VERSION_NAME + " · 离线阅读 · 无广告",
                12, Palette.textSub(ctx));
        hint.setPadding(0, dp(4), 0, 0);
        copy.addView(hint);
        identity.addView(copy, new LayoutParams(0, -2, 1));
        place(identity, 4, 8);
        addGroup("全部设置",
                entry(Page.APPEARANCE, colors.title),
                entry(Page.QUICK, quickCount() + " / 6 已开启"),
                entry(Page.TYPOGRAPHY, ""),
                entry(Page.LIBRARY, ""),
                entry(Page.RECORDS, ""),
                entry(Page.ADVANCED, ""),
                entry(Page.ABOUT, BuildConfig.VERSION_NAME));
    }

    private View entry(Page dest, String value) {
        return detailRow(dest.icon, dest.title, pageSubtitle(dest), value, v -> showPage(dest, 0));
    }

    private void buildSettings(Page next) {
        switch (next) {
            case APPEARANCE:
                place(new PresetPanel((MainActivity) ctx), 4, 8);
                addGroup(null,
                        switchRow(R.drawable.ic_settings_appearance, "跟随系统深色模式", "随 Android 明暗模式切换", Prefs.isAutoNight(), v -> {
                            Prefs.setAutoNight(v);
                            ((MainActivity) ctx).recreateAppearance();
                        }),
                        switchRow(R.drawable.ic_settings_appearance, "应用深色模式", "手动选择应用的明暗模式",
                                ((BaseActivity) ctx).isDarkNow(), v -> {
                            Prefs.setAutoNight(false);
                            Prefs.setDark(v);
                            ((MainActivity) ctx).recreateAppearance();
                        }));
                place(settingButton("恢复默认外观", () -> {
                    Prefs.resetAppearance();
                    ((MainActivity) ctx).recreateAppearance();
                }), 2, 4);
                addGroup("阅读画面",
                        detailRow(R.drawable.ic_sun, "阅读亮度", "调整阅读器独立亮度", Math.round(Prefs.getBrightness() * 100) + "%", v -> pickBrightness()),
                        switchRow(R.drawable.ic_settings_appearance, "夜间反色（黑底白字）", "深色环境阅读扫描版更护眼", Prefs.isNightInvert(), v -> {
                            Prefs.setNightInvert(v);
                            ((MainActivity) ctx).toast(v ? "已开启夜间反色" : "已关闭夜间反色");
                        }));
                break;
            case QUICK:
                buildQuickSettings();
                break;
            case TYPOGRAPHY: {
                MainActivity main = (MainActivity) ctx;
                addGroup(null,
                        detailRow(R.drawable.ic_typography, "小说排版（默认）", "字体、字号、间距和纸色",
                                Math.round(Prefs.getNovelTextSize()) + " sp", v -> main.showDefaultNovelStyle(this::refreshCurrentSettings)),
                        detailRow(R.drawable.ic_media_pdf, "TXT 编码", "自动识别 UTF-8、GBK 与 BOM，可在阅读页按本书切换", "自动", null));
                addGroup("阅读方式", entry(Page.READING, ""));
                break;
            }
            case READING:
                addGroup("翻页与滚动",
                        switchRow("纵向连续滚动", Prefs.isVertical(), Prefs::setVertical),
                        switchRow("横向翻页从右往左", Prefs.isRtlPage(), v -> {
                            Prefs.setRtlPage(v);
                            ((MainActivity) ctx).toast(v ? "日式漫画方向：从右往左" : "从左往右");
                        }),
                        clickRow("页间距", Prefs.pageGapLabel(Prefs.getPageGap()), v -> pickPageGap()),
                        switchRow("自动裁白边", Prefs.isAutoCrop(), v -> {
                            Prefs.setAutoCrop(v);
                            ((MainActivity) ctx).toast(v ? "已开启，阅读时自动裁掉页面白边" : "已关闭自动裁白边");
                        }));
                addGroup("阅读辅助",
                        switchRow("读完接下一卷", Prefs.isAutoNext(), Prefs::setAutoNext),
                        clickRow("自动阅读速度", Prefs.autoReadSpeedLabel(Prefs.getAutoReadSpeed()), v -> pickAutoReadSpeed()),
                        clickRow("工具栏自动收起", Prefs.autoHideLabel(Prefs.getAutoHideSec()), v -> pickAutoHide()),
                        switchRow("漫画动图自动播放", Prefs.isComicAnimAutoPlay(), v -> {
                            Prefs.setComicAnimAutoPlay(v);
                            ((MainActivity) ctx).toast(v
                                    ? "已开启，阅读漫画时自动播放 GIF 与动图 WebP"
                                    : "已关闭动图自动播放，长按仍可查看动图");
                        }),
                        switchRow("漫画单击图片放大查看", Prefs.isComicTapZoom(), v -> {
                            Prefs.setComicTapZoom(v);
                            ((MainActivity) ctx).toast(v
                                    ? "已开启，单击漫画图片可放大查看并保存（轻点屏幕正中仍唤出工具栏）"
                                    : "已关闭单击图片放大查看，长按仍可放大查看");
                        }),
                        switchRow("阅读时屏幕常亮", Prefs.isKeepOn(), Prefs::setKeepOn));
                break;
            case LIBRARY:
                addGroup(null, detailRow(R.drawable.ic_settings_library, "智能书库",
                        "重复文件检测 · 空间统计 · 未读与异常文件", "",
                        v -> ((MainActivity) ctx).showSmartLibrary()));
                addGroup(null,
                        scanRootRow("PDF", Prefs.SCOPE_PDF), scanRootRow("漫画", Prefs.SCOPE_COMIC),
                        scanRootRow("小说", Prefs.SCOPE_NOVEL),
                        detailRow(R.drawable.ic_folder, "视频库目录", "可只授予一个目录的读取权限",
                                videoDirectoryLabel(), v -> ((MainActivity) ctx).manageVideoFolder()),
                        detailRow(R.drawable.ic_refresh, "重新扫描", "刷新四个书库的目录与文件",
                                "", v -> rescan()));
                View pdf = clickRow("PDF 排除目录", excludedCount(Prefs.SCOPE_PDF) + " 个",
                        v -> manageExcluded(Prefs.SCOPE_PDF));
                View comics = clickRow("漫画屏蔽文件夹", excludedCount(Prefs.SCOPE_COMIC) + " 个",
                        v -> manageExcluded(Prefs.SCOPE_COMIC));
                View novels = clickRow("小说排除文件夹", excludedCount(Prefs.SCOPE_NOVEL) + " 个",
                        v -> manageExcluded(Prefs.SCOPE_NOVEL));
                excludedNovelValue = valueText(novels);
                excludedPdfValue = valueText(pdf);
                excludedComicValue = valueText(comics);
                addGroup("排除与屏蔽", pdf, comics, novels,
                        detailRow(R.drawable.ic_media_video, "视频屏蔽文件夹", "选择文件夹恢复显示",
                                new VideoFolderBlocks(ctx).entries().size() + " 个",
                                v -> showBlockedVideoFolders((MainActivity) ctx)));
                addGroup("列表显示",
                        clickRow("排序方式", sortLabel(), v -> pickSort()),
                        clickRow("副标题显示", Prefs.subInfoLabel(Prefs.getSubInfo()), v -> pickSubInfo()),
                        switchRow("显示阅读进度", Prefs.isShowProgress(), v -> {
                            Prefs.setShowProgress(v);
                            ((MainActivity) ctx).toast(v ? "已在列表显示阅读进度" : "已隐藏阅读进度");
                        }),
                        clickRow("最近列表数量", Prefs.getRecentCount() + " 条", v -> pickRecentCount()),
                        switchRow("按系列合并同名文件", Prefs.isFoldSeries(), v -> {
                            Prefs.setFoldSeries(v);
                            ((MainActivity) ctx).toast(v ? "已开启：同目录同名文件会折成一条" : "已关闭：恢复逐个显示");
                            ((MainActivity) ctx).recreate();
                        }));
                break;
            case VIDEO: {
                VideoPrefs video = new VideoPrefs(ctx);
                MainActivity main = (MainActivity) ctx;
                addGroup("播放",
                        switchRow("打开视频时自动播放", video.autoplay(), video::setAutoplay),
                        switchRow("从上次位置续播", video.resume(), video::setResume),
                        switchRow("播完自动播放同文件夹下一集", video.autoNext(), video::setAutoNext),
                        switchRow("播放时屏幕常亮", video.keepAwake(), video::setKeepAwake));
                addGroup("视频库",
                        clickRow("视频库目录", videoDirectoryLabel(), v -> main.manageVideoFolder()),
                        clickRow("已屏蔽文件夹", new VideoFolderBlocks(ctx).entries().size() + " 个", v -> showBlockedVideoFolders(main)),
                        switchRow("显示视频缩略图", video.thumbnails(), video::setThumbnails),
                        videoCacheRow("清理预览缓存"));
                break;
            }
            case RECORDS:
                addGroup(null,
                        detailRow(R.drawable.ic_settings_records, "导出记录", "阅读和视频记录 · 原文件另行复制",
                                backupSummary(), v -> exportBackup()),
                        detailRow(R.drawable.ic_import, "导入记录", "先预览再确认，支持旧版备份", "", v -> importBackup()),
                        detailRow(R.drawable.ic_media_novel, "重新关联书籍", "文件移位后核对同名候选", "", v -> {
                            MainActivity main = (MainActivity) ctx;
                            AppDialogs.builder(main).setTitle("重新关联书籍")
                                    .setMessage("请先把书籍另行复制到手机，再选择本地书库目录。只建议同名文件，每一项都由你确认。")
                                    .setPositiveButton("选择书库目录", (d, w) -> main.pickRelinkRoot())
                                    .setNegativeButton("取消", null).show();
                        }),
                        detailRow(R.drawable.ic_media_video, "重新关联视频", "逐条选文件或批量核对目录",
                                new VideoBackup(ctx).pendingSummary(), v -> ((MainActivity) ctx).showVideoRelink()),
                        detailRow(R.drawable.ic_delete, "清空阅读记录", "清除最近、阅读进度与时长", "", v -> confirmClear()));
                addGroup("阅读统计", clickRow("阅读统计", todayStatLabel(), v -> showReadStats()));
                break;
            case ADVANCED:
                addGroup("性能与缓存",
                        detailRow(R.drawable.ic_tune, "渲染质量", "调节阅读画质和内存占用",
                                Prefs.renderQualityLabel(Prefs.getRenderQuality()), v -> pickRenderQuality()),
                        detailRow(R.drawable.ic_refresh, "屏幕刷新率", "选择阅读时的刷新率",
                                Prefs.refreshRateLabel(Prefs.getRefreshRate()), v -> pickRefreshRate()),
                        detailRow(R.drawable.ic_doc, "阅读缩略图缓存", "清理书架预览图",
                                Util.size(ThumbLoader.diskBytes()), v -> confirmClearThumbs()),
                        videoCacheRow("视频缩略图缓存"));
                addGroup("清理与重置",
                        detailRow(R.drawable.ic_delete, "清理已删除书的记录", "检查进度索引，清理旧的按书记录",
                                "", v -> confirmPruneOrphans()),
                        detailRow(R.drawable.ic_settings_reading, "清空阅读记录", "清除 PDF、漫画和小说的最近、进度与时长",
                                "", v -> confirmClear()),
                        detailRow(R.drawable.ic_delete, "清理失效的视频记录", "勾选要从最近移出的失效视频",
                                "", v -> reviewUnavailableVideos()),
                        detailRow(R.drawable.ic_video, "清空视频观看记录", "清除最近、续播位置和看完状态",
                                "", v -> confirmClearVideoHistory()),
                        detailRow(R.drawable.ic_refresh, "恢复默认设置", "还原界面、阅读和视频播放偏好",
                                "", v -> confirmResetDefaults()));
                addGroup("排查",
                        detailRow(R.drawable.ic_settings_records, "导出诊断信息", "保存版本、引擎、缓存和日志摘要",
                                "", v -> exportDiagnostics()));
                break;
            case ABOUT:
                addGroup(null,
                        detailRow(R.drawable.ic_leaf, "版本", "64 位 · Android 7.0 及以上", BuildConfig.VERSION_NAME, v -> showAbout()),
                        detailRow(R.drawable.ic_refresh, "检查更新", "从 GitHub Releases 检查和下载版本",
                                "", v -> ((MainActivity) ctx).checkForUpdates()),
                        detailRow(R.drawable.ic_media_pdf, "包名", ctx.getPackageName(), "", null),
                        detailRow(R.drawable.ic_tune, "渲染与解码", "PDF · Rust / hayro，视频 · 系统与 LibVLC", engineLabel(), v -> showEngineDetail()),
                        detailRow(R.drawable.ic_settings_records, "导出诊断信息", "版本、机型和引擎状态", "", v -> exportDiagnostics()));
                break;
        }
    }

    private void addLabel(String text) {
        TextView label = Ui.text(ctx, text, 17, Palette.textMain(ctx));
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dp(22), dp(11), dp(22), dp(9));
        body.addView(label);
    }

    private void addGroup(String title, View... rows) {
        if (title != null) addLabel(title);
        LinearLayout group = card();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) group.addView(divider());
            group.addView(rows[i]);
        }
        body.addView(group);
    }

    private void place(View child, int top, int bottom) {
        LayoutParams space = new LayoutParams(-1, -2);
        space.setMargins(dp(20), dp(top), dp(20), dp(bottom));
        body.addView(child, space);
    }

    private int quickCount() {
        return (Prefs.isKeepOn() ? 1 : 0) + new VideoPrefs(ctx).quickEnabledCount();
    }

    private void buildQuickSettings() {
        VideoPrefs video = new VideoPrefs(ctx);
        LinearLayout group = card();
        TextView count = Ui.text(ctx, quickCount() + " / 6 已开启", 12, Palette.accent(ctx));
        count.setPadding(dp(14), dp(12), dp(14), dp(5));
        count.setTypeface(Typeface.DEFAULT_BOLD);
        group.addView(count);
        addQuickHeader(group, "阅读");
        group.addView(quickSwitch(R.drawable.ic_sun, "阅读时保持屏幕常亮", "用于 PDF、漫画和小说",
                Prefs.isKeepOn(), Prefs::setKeepOn, count));
        group.addView(divider());
        addQuickHeader(group, "视频播放");
        group.addView(quickSwitch(R.drawable.ic_refresh, "从上次位置续播", "从上次保存的时间点继续",
                video.resume(), video::setResume, count));
        group.addView(divider());
        group.addView(quickSwitch(R.drawable.ic_media_video, "同目录连播", "按当前排序顺序播放下一集",
                video.autoNext(), video::setAutoNext, count));
        group.addView(divider());
        group.addView(quickSwitch(R.drawable.ic_sun, "播放时保持常亮", "播放期间屏幕保持开启",
                video.keepAwake(), video::setKeepAwake, count));
        group.addView(divider());
        group.addView(quickSwitch(R.drawable.ic_play, "自动播放", "打开视频后开始播放",
                video.autoplay(), video::setAutoplay, count));
        group.addView(divider());
        group.addView(quickSwitch(R.drawable.ic_media_video, "显示缩略图", "在视频书库显示画面预览",
                video.thumbnails(), video::setThumbnails, count));
        body.addView(group);
        LinearLayout actions = new LinearLayout(ctx);
        String[] labels = {"全部开启", "全部关闭", "恢复默认"};
        Boolean[] values = {true, false, null};
        for (int i = 0; i < labels.length; i++) {
            Boolean value = values[i];
            LayoutParams lp = new LayoutParams(0, -1, 1);
            if (i > 0) lp.setMarginStart(dp(7));
            actions.addView(settingButton(labels[i], () -> {
                Prefs.setKeepOn(Boolean.TRUE.equals(value));
                video.setQuickOptions(value);
                refreshCurrentSettings();
            }), lp);
        }
        place(actions, 4, 12);
        addGroup(null, videoCacheRow("清理预览缓存"),
                detailRow(R.drawable.ic_folder, "视频目录与屏蔽", "管理视频目录与屏蔽列表",
                        videoDirectoryLabel(), v -> showPage(Page.VIDEO, 0)));
    }

    private View quickSwitch(int icon, String title, String description, boolean initial, OnToggle action, TextView count) {
        return switchRow(icon, title, description, initial, value -> {
            int previous = quickCount();
            action.onToggle(value);
            PageMotion.count(count, previous, quickCount(), number -> number + " / 6 已开启");
        });
    }

    private void addQuickHeader(LinearLayout group, String title) {
        TextView label = Ui.text(ctx, title, 12, Palette.textSub(ctx));
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setPadding(dp(14), dp(12), dp(14), dp(2));
        group.addView(label);
    }

    private TextView settingButton(String title, Runnable action) {
        TextView button = Ui.text(ctx, title, 12.5f, Palette.textMain(ctx));
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setPaddingRelative(dp(10), dp(8), dp(10), dp(8));
        button.setMinimumHeight(dp(46));
        if (Palette.isLiquid(ctx)) {
            button.setBackground(LiquidGlass.interactiveSurface(ctx, LiquidGlass.Material.FROSTED, 22, Palette.dark(ctx), 0));
            LiquidGlass.bindSpringPress(button);
        } else {
            button.setBackground(Ui.touch(ctx, Palette.chip(ctx), Palette.press(ctx), 22));
        }
        button.setFocusable(true);
        PageMotion.click(button, v -> action.run());
        return button;
    }

    /** 书架侧可能改了排除名单；只更新当前已创建的值，不重置页面。 */
    public void refreshFileSummary() {
        if (page == Page.VIDEO || page == Page.LIBRARY || page == Page.RECORDS) refreshCurrentSettings();
        else refreshVideoCacheSize();
        if (excludedPdfValue != null) excludedPdfValue.setText(excludedCount(Prefs.SCOPE_PDF) + " 个");
        if (excludedComicValue != null) excludedComicValue.setText(excludedCount(Prefs.SCOPE_COMIC) + " 个");
        if (excludedNovelValue != null) excludedNovelValue.setText(excludedCount(Prefs.SCOPE_NOVEL) + " 个");
    }

    private String videoDirectoryLabel() {
        android.net.Uri tree = new VideoHistory(ctx).tree();
        if (!VideoHistory.isDocument(tree)) return "全局扫描";
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
            int slash = Math.max(id.lastIndexOf('/'), id.lastIndexOf(':'));
            return slash < id.length() - 1 ? id.substring(slash + 1) : "已选择";
        } catch (IllegalArgumentException e) { return "已选择"; }
    }

    private void showBlockedVideoFolders(MainActivity main) {
        VideoFolderBlocks blocks = new VideoFolderBlocks(main);
        java.util.Map<String, String> entries = blocks.entries();
        android.app.AlertDialog.Builder dialog = AppDialogs.builder(main).setTitle("已屏蔽文件夹");
        if (entries.isEmpty()) {
            dialog.setMessage("还没有屏蔽任何文件夹。可在视频库长按文件夹进行屏蔽。")
                    .setPositiveButton("知道了", null).show();
            return;
        }
        String[] keys = entries.keySet().toArray(new String[0]);
        String[] labels = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            labels[i] = entries.get(keys[i]);
            if (keys[i].startsWith("path:")) labels[i] += "\n" + keys[i].substring(5);
        }
        dialog.setItems(labels, (d, i) -> AppDialogs.builder(main).setTitle("取消屏蔽？")
                .setMessage(labels[i]).setNegativeButton("取消", null)
                .setPositiveButton("恢复显示", (confirm, which) -> {
                    blocks.remove(keys[i]);
                    main.videoFolderBlocksChanged();
                    showBlockedVideoFolders(main);
                }).show()).setNegativeButton("关闭", null).show();
    }

    private View videoCacheRow(String title) {
        View row = detailRow(R.drawable.ic_delete, title, "清理预览图，浏览时自动重建",
                Util.size(VideoThumbnails.diskBytes(ctx)), v -> confirmClearVideoThumbnails());
        videoCacheValue = valueText(row);
        return row;
    }

    private void refreshVideoCacheSize() {
        if (videoCacheValue != null) videoCacheValue.setText(Util.size(VideoThumbnails.diskBytes(ctx)));
    }

    private void confirmClearVideoThumbnails() {
        if (clearingVideoCache) return;
        MainActivity main = (MainActivity) ctx;
        String size = Util.size(VideoThumbnails.diskBytes(ctx));
        AppDialogs.builder(ctx).setTitle("清理视频缩略图缓存？")
                .setMessage("当前占用 " + size + "。清理本机生成的预览图，浏览时可重新生成。视频、观看进度和收藏会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清理", (d, w) -> {
                    clearingVideoCache = true;
                    VideoThumbnails.clear(ctx, cleared -> {
                        clearingVideoCache = false;
                        if (main.isFinishing() || main.isDestroyed()) return;
                        refreshVideoCacheSize();
                        main.toast(cleared ? "已清理视频缩略图缓存" : "部分视频预览缓存未能清理，请重试");
                    });
                }).show();
    }

    private void refreshCurrentSettings() {
        if (page != null) showPage(page, scroll.getScrollY());
    }

    // ---------- 行构造 ----------

    private LinearLayout card() {
        LinearLayout g = new LinearLayout(ctx);
        g.setOrientation(VERTICAL);
        Ui.card(g, 18);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(20), 0, dp(20), dp(12));
        g.setLayoutParams(lp);
        return g;
    }

    private View divider() {
        View v = new View(ctx);
        v.setBackgroundColor(Palette.isLiquid(ctx)
                ? (Palette.dark(ctx) ? 0x1EFFFFFF : 0x16000000)
                : Palette.divider(ctx));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(0.6f));
        lp.leftMargin = dp(16);
        lp.rightMargin = Palette.isLiquid(ctx) ? dp(16) : 0;
        v.setLayoutParams(lp);
        return v;
    }

    private View clickRow(String title, String value, View.OnClickListener l) {
        return detailRow(page == null ? R.drawable.ic_gear : page.icon, title, "", value, l);
    }

    private View detailRow(int iconId, String title, String description, String value, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(dp(14), dp(11), dp(14), dp(11));
        row.setMinimumHeight(dp(58));
        if (l != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setBackground(Ui.touch(ctx, 0x00000000, Palette.press(ctx), 0));
            PageMotion.click(row, l);
            PageMotion.coverHover(row, 0f);
        }
        TextView t = Ui.text(ctx, title, 14f, Palette.textMain(ctx));
        ImageView icon = Ui.icon(ctx, iconId, Palette.accent(ctx), 19, 36);
        icon.setBackground(Palette.isLiquid(ctx)
                ? Ui.rect(LiquidGlass.withAlpha(Palette.primary(ctx), Palette.dark(ctx) ? 0x26 : 0x18), dp(11))
                : Ui.rect(Palette.surface(ctx), dp(11)));
        LayoutParams iconLayout = new LayoutParams(dp(36), dp(36));
        iconLayout.setMarginEnd(dp(12));
        row.addView(icon, iconLayout);
        LinearLayout labels = new LinearLayout(ctx);
        labels.setOrientation(VERTICAL);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        labels.addView(t);
        if (!description.isEmpty()) {
            TextView hint = Ui.text(ctx, description, 11.5f, Palette.textSub(ctx));
            hint.setPadding(0, dp(3), 0, 0);
            hint.setLineSpacing(dp(2), 1f);
            labels.addView(hint);
        }
        row.addView(labels, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.text(ctx, value, 12f, Palette.textSub(ctx));
            v.setGravity(Gravity.END);
            v.setTypeface(Typeface.DEFAULT_BOLD);
            v.setMaxWidth(dp(96));
            v.setMaxLines(2);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LayoutParams vp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            vp.setMarginStart(dp(8));
            row.addView(v, vp);
        }
        if (l != null) {
            TextView chevron = Ui.text(ctx, "›", 23f, Palette.textSub(ctx));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(18), dp(32));
            cp.setMarginStart(dp(8));
            chevron.setGravity(Gravity.CENTER);
            chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(chevron, cp);
        }
        return row;
    }

    /**
     * 取一行里显示「值」的那个 TextView（标题那个带 weight=1，跳过）。
     *
     * <p>为什么不改 clickRow 的返回值：那是个通用构造器，被十几个设置行用着，
     * 为一个行改签名不值当。这里按布局参数认一下最稳。
     */
    private static TextView valueText(View row) {
        if (!(row instanceof android.view.ViewGroup)) return null;
        android.view.ViewGroup g = (android.view.ViewGroup) row;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (!(c instanceof TextView)) continue;
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams
                    && ((LinearLayout.LayoutParams) lp).weight < 1f) {
                return (TextView) c;
            }
        }
        return null;
    }

    private View switchRow(String title, boolean init, OnToggle cb) {
        return switchRow(page == null ? R.drawable.ic_tune : page.icon, title, "", init, cb);
    }

    private View switchRow(int icon, String title, String hint, boolean init, OnToggle cb) {
        LinearLayout row = (LinearLayout) detailRow(icon, title, hint, "", null);
        row.setBackground(Ui.touch(ctx, 0x00000000, Palette.press(ctx), 0));
        row.setFocusable(true);
        PageMotion.coverHover(row, 0f);
        TextView status = Ui.text(ctx, init ? "已开启" : "已关闭", 11, init ? Palette.accent(ctx) : Palette.textSub(ctx));
        if (page == Page.QUICK || page == Page.APPEARANCE) {
            status.setPaddingRelative(dp(7), 0, dp(7), 0);
            row.addView(status);
        }
        android.widget.Switch sw = Ui.toggle(ctx, init, null);
        // 整行仍是唯一的点击入口，避免 Switch 与父容器各触发一次回调。
        sw.setClickable(false);
        sw.setFocusable(false);
        sw.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(sw);

        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(sw.isChecked());
                info.setContentDescription(title);
            }
        });

        PageMotion.click(row, v -> {
            boolean enabled = !sw.isChecked();
            sw.setChecked(enabled);
            status.setText(enabled ? "已开启" : "已关闭");
            status.setTextColor(enabled ? Palette.accent(ctx) : Palette.textSub(ctx));
            PageMotion.pop(sw);
            cb.onToggle(enabled);
        });
        return row;
    }

    interface OnToggle { void onToggle(boolean v); }

    // ---------- 交互 ----------

    private void rescan() {
        ((MainActivity) ctx).rescanAllShelves();
        ((MainActivity) ctx).toast("正在更新已打开的书架；其他书架会在下次进入时重扫");
    }

    /** 清除缩略图磁盘缓存（下次进九宫格会重新渲染） */
    private void confirmClearThumbs() {
        long bytes = ThumbLoader.diskBytes();
        AppDialogs.builder(ctx)
                .setTitle("缩略图缓存")
                .setMessage("当前占用：" + Util.size(bytes) + "\n\n"
                        + "缩略图会缓存到本地，冷启动时不用重新渲染 PDF 首页。\n"
                        + "清除后下次进九宫格会重新生成（不影响你的 PDF 文件）。")
                .setNegativeButton("关闭", null)
                .setPositiveButton("清除", (d, w) -> {
                    ThumbLoader.clear();
                    ((MainActivity) ctx).toast("已清除缩略图缓存");
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    // ---------- 新增设置项 ----------

    private static String sortLabel() {
        switch (Prefs.getSortMode()) {
            case Prefs.SORT_TIME: return "修改时间";
            case Prefs.SORT_SIZE: return "文件大小";
            case Prefs.SORT_READ: return "最近阅读";
            default:              return "文件名";
        }
    }

    private void pickSort() {
        final int[] modes = {Prefs.SORT_NAME, Prefs.SORT_TIME, Prefs.SORT_SIZE, Prefs.SORT_READ};
        final String[] labels = {"文件名", "修改时间", "文件大小", "最近阅读"};
        int checked = 0;
        for (int i = 0; i < modes.length; i++) if (modes[i] == Prefs.getSortMode()) checked = i;
        AppDialogs.builder(ctx)
                .setTitle("排序方式")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setSortMode(modes[w]);
                    // ⚠️ 必须先 dismiss（1.9.8）：AlertDialog 不是 DialogFragment，
                    // Activity recreate 时不会自动关；它的点击闭包还持有已死的 ctx，
                    // 表现为「新界面出来了、旧对话框还浮在上面、点它没反应」，
                    // 或 WindowLeaked。同文件 pickAutoHide 本来就有 d.dismiss()，
                    // 这三处是漏的。
                    d.dismiss();
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    /** 列表行的副标题显示什么：大小时间 / 阅读进度 / 阅读时长 / 所在文件夹 */
    private void pickSubInfo() {
        final int[] vals = {Prefs.SUB_AUTO, Prefs.SUB_SIZE_TIME, Prefs.SUB_PROGRESS,
                Prefs.SUB_READ_TIME, Prefs.SUB_FOLDER};
        final String[] labels = {"自动（按页面）", "大小 · 修改时间", "阅读进度", "阅读时长", "所在文件夹"};
        int checked = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i] == Prefs.getSubInfo()) checked = i;
        AppDialogs.builder(ctx)
                .setTitle("副标题显示")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setSubInfo(vals[w]);
                    d.dismiss();          // ⚠️ 先关再 recreate（1.9.8，理由同 pickSort）
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    // ---------- 阅读统计（1.13.0） ----------

    /** 「记录」分组里那行右侧的摘要：今天读了多久 */
    private String todayStatLabel() {
        long today = Prefs.getTodaySeconds();
        return today <= 0 ? "今天还没读" : ("今天 " + Prefs.formatDuration(today));
    }

    // ---------- 备份 / 恢复（1.13.1） ----------

    /** 「导出备份」右侧摘要：有多少东西可导 */
    private String backupSummary() {
        return "阅读与观看进度、最近、收藏";
    }

    /**
     * 导出：走系统「创建文档」，让用户自己选存哪儿。
     *
     * <p>为什么不直接写 Download 目录：那要么申请存储权限（老系统）、
     * 要么受分区存储限制（新系统），两头都得判版本分支。
     * SAF 是唯一在 Android 7~15 上行为一致的写法，而且**不需要任何权限**。
     */
    private void exportBackup() {
        AppDialogs.builder(ctx).setTitle("导出备份")
                .setMessage("备份 PDF、漫画、小说和视频的进度、最近与收藏，也保存视频屏蔽名单。不包含原文件或存储授权。"
                        + "\n\n换手机时请另外复制书籍和视频，导入后按需重新关联。")
                .setPositiveButton("选择保存位置", (d, w) -> writeBackup())
                .setNegativeButton("取消", null).show();
    }

    private void writeBackup() {
        MainActivity host = (MainActivity) ctx;
        String appName = host.getString(R.string.app_name);
        host.toast("正在整理备份…");
        new Thread(() -> {
            try {
                android.content.Context app = host.getApplicationContext();
                for (String kind : new String[]{"pdf", "comic", "novel"}) {
                    ScanCache.Snapshot snap = ScanCache.load(app, kind);
                    if (snap != null) Prefs.recoverLibraryPaths(snap.files);
                }
                java.util.List<java.io.File> pins = new java.util.ArrayList<>();
                for (HomeResumePins.Pin pin : new HomeResumePins(app).entries()) {
                    if (pin.path != null && !pin.path.isEmpty()) pins.add(new java.io.File(pin.path));
                }
                Prefs.recoverLibraryPaths(pins);
                BackupFormat.Backup backup = Prefs.exportBackup();
                org.json.JSONObject payloadObject = new org.json.JSONObject(BackupFormat.toJson(backup, appName));
                payloadObject.put("video", new VideoBackup(host.getApplicationContext()).exportData());
                String payload = payloadObject.toString(2);
                if (payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8 * 1024 * 1024)
                    throw new java.io.IOException("记录超过 8 MB");
                String name = appName + "备份-" + android.text.format.DateFormat
                        .format("yyyyMMdd-HHmm", System.currentTimeMillis()) + ".json";
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                    i.setType("application/json");
                    i.putExtra(android.content.Intent.EXTRA_TITLE, name);
                    if (backup.unresolvedRecords > 0) {
                        AppDialogs.builder(host).setTitle("部分旧版记录缺少路径")
                                .setMessage("有 " + backup.unresolvedRecords
                                        + " 条旧版记录缺少原路径，无法导出。可先刷新各书库后再试，也可以只导出其余记录。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("导出其余记录", (d, w) ->
                                        host.requestBackup(MainActivity.REQ_BACKUP_SAVE, i, payload)).show();
                    } else host.requestBackup(MainActivity.REQ_BACKUP_SAVE, i, payload);
                });
            } catch (Exception error) {
                host.runOnUiThread(() -> {
                    if (!host.isDestroyed() && !host.isFinishing()) host.toast("导出失败：" + error.getMessage());
                });
            }
        }, "backup-export").start();
    }

    /** 导入：选文件 → 解析 → 合并（不是覆盖） */
    private void importBackup() {
        android.content.Intent i = new android.content.Intent(
                android.content.Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        ((MainActivity) ctx).requestBackup(MainActivity.REQ_BACKUP_LOAD, i, null);
    }

    /**
     * 导入完成后由 MainActivity 回调进来：解析 + 合并 + 给用户一句实话。
     *
     * <p>放到 MoreView 里是因为「合并结果怎么说」属于界面层的活；
     * 真正的合并逻辑在 {@link Prefs#mergeBackup}。
     */
    void onBackupText(String text) {
        MainActivity host = (MainActivity) ctx;
        new Thread(() -> {
            try {
                org.json.JSONObject root = new org.json.JSONObject(text);
                BackupFormat.Backup backup = Prefs.parseBackup(root);
                org.json.JSONObject videos = root.optJSONObject("video");
                Prefs.MergeResult preview = Prefs.previewBackup(backup);
                int books = BookRelink.missing(backup).size();
                int pending = new VideoBackup(ctx).previewPending(videos);
                String message = preview.summary() + "\n\n待定位书籍：" + books + " 本 · 待关联视频：" + pending + " 条"
                        + (backup.badEntries > 0 ? "\n会跳过 " + backup.badEntries + " 条格式不正确的记录。" : "")
                        + "\n\n确认前不会写入记录，不会复制文件或授予访问权限。";
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    AppDialogs.builder(ctx).setTitle("导入预览").setMessage(message)
                            .setNegativeButton("取消", null)
                            .setPositiveButton("确认导入", (d, w) -> applyBackup(host, backup, videos)).show();
                });
            } catch (Exception error) {
                host.runOnUiThread(() -> {
                    if (!host.isFinishing() && !host.isDestroyed()) host.toast("无法读取有效的备份");
                });
            }
        }, "backup-preview").start();
    }

    private boolean applyingBackup;

    private void applyBackup(MainActivity host, BackupFormat.Backup backup, org.json.JSONObject videos) {
        if (applyingBackup) return;
        applyingBackup = true;
        host.toast("正在导入备份…");
        new Thread(() -> {
            try {
                Prefs.MergeResult result = Prefs.mergeBackup(backup);
                int pending = new VideoBackup(ctx.getApplicationContext()).importData(videos);
                host.runOnUiThread(() -> {
                    applyingBackup = false;
                    if (host.isFinishing() || host.isDestroyed()) return;
                    HomeView.clearCache();
                    android.app.AlertDialog.Builder dialog = AppDialogs.builder(ctx).setTitle("导入完成")
                            .setMessage(result.summary() + "\n\n有 " + pending + " 条视频待关联。书籍和视频原文件需另外复制。")
                            .setPositiveButton("完成", (d, w) -> host.recreate()).setOnCancelListener(d -> host.recreate());
                    if (pending > 0) dialog.setNeutralButton("关联视频", (d, w) -> host.showVideoRelink());
                    dialog.show();
                });
            } catch (Exception error) {
                host.runOnUiThread(() -> {
                    applyingBackup = false;
                    if (!host.isFinishing() && !host.isDestroyed()) host.toast("保存备份记录未全部完成，请重试");
                });
            }
        }, "backup-apply").start();
    }

    /**
     * 阅读统计面板：今天 / 最近 7 天柱状 / 累计 / 有记录的天数。
     *
     * <p>为什么做成一个弹窗而不是单独一页：数据一共就四行，值不上一整页导航。
     * 柱状图用轻量 View 手画（{@link SparkBars}），不引入图表库——
     * 这个 APK 一直保持在 1MB 上下，为一张 7 根柱子拖进一个依赖不划算。
     */
    private void showReadStats() {
        long[] week = Prefs.getRecentDaysSeconds(7);   // [0]=今天
        long today = week[0];
        long sum7 = 0;
        for (long v : week) sum7 += v;
        long[] totalAndDays = Prefs.getTotalAndActiveDays();
        long total = totalAndDays[0];
        int days = (int) totalAndDays[1];

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(6), dp(20), dp(2));

        TextView big = new TextView(ctx);
        big.setText(today <= 0 ? "0 分钟" : Prefs.formatDuration(today));
        big.setTextSize(26);
        big.setTextColor(Palette.textMain(ctx));
        box.addView(big);

        TextView cap = new TextView(ctx);
        cap.setText("今天已读");
        cap.setTextSize(12.5f);
        cap.setTextColor(Palette.textSub(ctx));
        cap.setPadding(0, dp(2), 0, dp(14));
        box.addView(cap);

        SparkBars bars = new SparkBars(ctx, week);
        box.addView(bars, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(96)));

        TextView foot = new TextView(ctx);
        foot.setText(fmtRow("最近 7 天", sum7 <= 0 ? "0 分钟" : Prefs.formatDuration(sum7))
                + fmtRow("累计", total <= 0 ? "0 分钟" : Prefs.formatDuration(total))
                + fmtRow("读过书的日子", days + " 天"));
        foot.setTextSize(13.5f);
        foot.setTextColor(Palette.textMain(ctx));
        foot.setLineSpacing(dp(6), 1f);
        foot.setPadding(0, dp(12), 0, 0);
        box.addView(foot);

        AppDialogs.builder(ctx)
                .setTitle("阅读统计")
                .setView(box)
                .setPositiveButton("好", null)
                .setNegativeButton("清零", (d, w) -> confirmClearStats())
                .show();
    }

    private String fmtRow(String k, String v) {
        return k + "　" + v + "\n";
    }

    private void confirmClearStats() {
        AppDialogs.builder(ctx)
                .setTitle("清空阅读统计")
                .setMessage("会把这台设备上按天记录的阅读时长全部清零。\n"
                        + "每本书的累计时长和阅读进度不受影响。")
                .setPositiveButton("清空", (d, w) -> {
                    Prefs.clearDailyStats();
                    ((MainActivity) ctx).toast("已清空阅读统计");
                    ((MainActivity) ctx).recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 最近 7 天的柱状图（从旧到新，最右是今天）。
     *
     * <p>全为 0 时画一排等高的灰色短柱当占位，而不是什么都不画——
     * 空白的框看起来像出 bug 了。
     * 高度按「最大值」归一，不按绝对时长：不然读了 5 分钟和 3 小时的图
     * 前六天全贴地，看不出趋势。
     */
    private static class SparkBars extends android.view.View {
        private final long[] days;     // [0]=今天
        private final android.graphics.Paint barPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint txtPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        SparkBars(android.content.Context c, long[] days) {
            super(c);
            this.days = days;
            txtPaint.setTextSize(dp(10));
            txtPaint.setTextAlign(android.graphics.Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            android.graphics.Paint p = barPaint;
            float w = getWidth(), h = getHeight();
            int n = days.length;
            if (n == 0 || w <= 0) return;
            float gap = w * 0.05f;
            float bw = (w - gap * (n + 1)) / n;
            float baseY = h - dp(16);          // 底部留给日期文字
            long max = 1;
            for (long v : days) if (v > max) max = v;
            boolean allZero = true;
            for (long v : days) if (v > 0) { allZero = false; break; }

            android.graphics.Paint txt = txtPaint;

            for (int i = 0; i < n; i++) {
                // days[0] 是今天，要画在最右边
                int idxFromLeft = n - 1 - i;
                float left = gap + idxFromLeft * (bw + gap);
                // 没数据的日子也给一根「底座」，让整排看着是 7 天而不是 1 天 + 空白。
                // 但底座和真数据必须一眼分得开：底座固定 3dp 高、走灰色；
                // 有数据的最矮也给 10% 高度，不然「读了 3 分钟」和「没读」长得一样。
                boolean hasData = days[i] > 0;
                float bh;
                if (allZero || !hasData) bh = dp(3);
                else bh = Math.max(baseY * 0.10f, (baseY - dp(4)) * (days[i] / (float) max));
                boolean today = i == 0;
                if (!hasData) {
                    p.setColor(Palette.textSub(getContext()));
                    p.setAlpha(70);
                } else {
                    p.setColor(today ? Palette.accent(getContext()) : Palette.primary(getContext()));
                    p.setAlpha(today ? 255 : 150);
                }
                cv.drawRoundRect(left, baseY - bh, left + bw, baseY, dp(4), dp(4), p);

                String lab = today ? "今天" : (idxFromLeft == 0 ? "" : (n - 1 - idxFromLeft) + "天前");
                if (lab.length() > 0) {
                    txt.setColor(Palette.textSub(getContext()));
                    cv.drawText(lab, left + bw / 2f, h - dp(3), txt);
                }
            }
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    /** 阅读页工具栏自动收起多久：1/2/3/5/10 秒或不自动收 */
    private void pickAutoHide() {
        final int[] vals = {1, 2, 3, 5, 10, 0};
        final String[] labels = {"1 秒", "2 秒", "3 秒（默认）", "5 秒", "10 秒", "不自动收起"};
        int checked = 2;
        for (int i = 0; i < vals.length; i++) {
            if (vals[i] == Prefs.getAutoHideSec()) checked = i;
        }
        // ⚠️ 不能用 setMessage：AlertDialog 同时设 message 与选项列表时，
        // AOSP 见到 mMessage != null 就 return，选项永远不显示（本仓库踩过两次）。
        // 说明文字并进标题即可。
        AppDialogs.builder(ctx)
                .setTitle("工具栏自动收起\n\n阅读页的上下工具栏在几秒后自动隐藏，\n"
                        + "点屏幕中间可随时召回。")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setAutoHideSec(vals[w]);
                    ((MainActivity) ctx).toast("已设为：" + Prefs.autoHideLabel(vals[w]));
                    d.dismiss();
                    ((MainActivity) ctx).recreate();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 自动阅读速度（1.14.0）。
     *
     * <p>只有四档，不给一个 0~100 的滑杆：速度这种事用户说不出具体数值，
     * 但"慢/正常/快/很快"一听就知道选哪个。而且档位是枚举，
     * 存档只存个 0..3，以后调手感改内核常量即可，不动存档。
     */
    /**
     * 挑屏幕刷新率（1.14.4）。
     *
     * <p>选项是动态的：除"最高"和"跟随系统"两条语义项外，其余按本机
     * {@code getSupportedModes()} 实际支持的档位生成——所以同一个设置页
     * 在 90Hz 的机器上只列 60/90，不会凭空冒出 120。
     *
     * <p>选项文字里写死「实际可能被系统限制」：本机厂商控制器会把非白名单
     * 应用钉在 60Hz（README 1.14.3 第二节有完整证据），事先讲清楚，
     * 免得选了 120 发现没变还以为设置没生效。
     */
    /**
     * 页间距档位选择（1.14.12 / E6）。
     *
     * <p>为什么不给更细的连续滑块：页间距只有「连页 / 有分隔」这个二选一的
     * 真实需求，4 档已经覆盖；连续滑块反而每次都要试。
     */
    private void pickPageGap() {
        final int[] vals = {0, 1, 2, 3};
        final String[] labels = {
                "无间距（连页漫画用）",
                "标准（默认，与原来一致）",
                "宽",
                "很宽（文档用）",
        };
        int checked = 1;
        for (int i = 0; i < vals.length; i++) if (vals[i] == Prefs.getPageGap()) checked = i;
        AppDialogs.builder(ctx)
                .setTitle("页间距")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setPageGap(vals[w]);
                    ((MainActivity) ctx).toast(
                            "页间距：" + Prefs.pageGapLabel(vals[w]) + "（回到阅读页生效）");
                    d.dismiss();
                    refreshCurrentSettings();
                    // ⚠️ 阅读页是**另一个 Activity**，从这里（更多页）够不到它的 View。
                    // 偏好只落盘，由 PdfActivity.onResume() 读出来并应用——
                    // 这样「从阅读页返回改设置再进去」和「先改设置再打开书」两条路都生效。
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /**
     * 渲染质量档位选择（1.14.12 / F7）。
     *
     * <p>⚠️ 必须在选项里把「代价」写出来：省内存 = 放大后偏糊，
     * 高清 = 吃更多内存。不写清楚，用户只会觉得「高清怎么变卡了」。
     */
    private void pickRenderQuality() {
        final int[] vals = {0, 1, 2};
        final String[] labels = {
                "省内存（放大后偏糊，老机器防 OOM）",
                "标准（默认，与原来一致）",
                "高清（放大更锐利，占更多内存）",
        };
        int checked = 1;
        for (int i = 0; i < vals.length; i++) if (vals[i] == Prefs.getRenderQuality()) checked = i;
        AppDialogs.builder(ctx)
                .setTitle("渲染质量")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setRenderQuality(vals[w]);
                    ((MainActivity) ctx).toast(
                            "渲染质量：" + Prefs.renderQualityLabel(vals[w]) + "（回到阅读页生效）");
                    d.dismiss();
                    refreshCurrentSettings();
                    // 同 pickPageGap：由 PdfActivity.onResume() 读取并应用
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void pickRefreshRate() {
        final int[] vals;
        final String[] labels;
        // 收集本机支持的刷新率（去重、升序）
        java.util.TreeMap<Integer, Boolean> rates = new java.util.TreeMap<>();
        try {
            android.view.Display d = ((android.app.Activity) ctx).getWindowManager()
                    .getDefaultDisplay();
            android.view.Display.Mode[] modes = d.getSupportedModes();
            if (modes != null) {
                for (android.view.Display.Mode m : modes) {
                    int hz = Math.round(m.getRefreshRate());
                    if (hz > 0) rates.put(hz, Boolean.TRUE);
                }
            }
        } catch (Throwable ignored) {
            // 取不到就退化成「只有两条语义项」
        }
        vals = new int[rates.size() + 2];
        labels = new String[rates.size() + 2];
        vals[0] = -1;
        labels[0] = "最高（设备支持的最高档）";
        vals[1] = 0;
        labels[1] = "跟随系统（本应用不表态）";
        int i = 2;
        for (int hz : rates.keySet()) {
            vals[i] = hz;
            labels[i] = hz + " Hz（实际可能被系统限制）";
            i++;
        }

        int checked = 0;
        for (int k = 0; k < vals.length; k++) {
            if (vals[k] == Prefs.getRefreshRate()) checked = k;
        }

        // ⚠️ 不能用 setMessage（见 pickAutoHide）；标题也不能带换行
        // （AlertDialog 标题一行高，换行会被压成一行再省略成「…」）。
        AppDialogs.builder(ctx)
                .setTitle("屏幕刷新率")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setRefreshRate(vals[w]);
                    ((MainActivity) ctx).toast("刷新率：" + Prefs.refreshRateLabel(vals[w]));
                    d.dismiss();
                    refreshCurrentSettings();
                    // 不 recreate：偏好是下次进阅读页时读取并写进窗口属性的，
                    // 设置页自己不需要重建。回到阅读页即生效。
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void pickAutoReadSpeed() {
        final int[] vals = {0, 1, 2, 3};
        final String[] labels = {
                "慢（一屏约 22 秒）",
                "正常（一屏约 10 秒）",
                "快（一屏约 6 秒）",
                "很快（一屏约 4 秒）",
        };
        int checked = 1;
        for (int i = 0; i < vals.length; i++) {
            if (vals[i] == Prefs.getAutoReadSpeed()) checked = i;
        }
        // ⚠️ 同样不能用 setMessage（见 pickAutoHide 的注释）。
        // 标题也**不带换行说明**：AlertDialog 的标题只有一行高，
        // 换行会被压成一行再省略成「…」（真机实测，2026-11-06）。
        // 说明文字放进每个选项本身，选项一看就懂。
        AppDialogs.builder(ctx)
                .setTitle("自动阅读速度")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    Prefs.setAutoReadSpeed(vals[w]);
                    ((MainActivity) ctx).toast("自动阅读速度：" + Prefs.autoReadSpeedLabel(vals[w]));
                    d.dismiss();
                    refreshCurrentSettings();
                    // 不 recreate：速度是读的时候才用，改完回到阅读页按一下「自动」就生效，
                    // 没必要为它重建整个设置界面。
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void pickBrightness() {
        int pad = dp(18);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        final android.widget.SeekBar sb = new android.widget.SeekBar(ctx);
        sb.setMax(80);      // 20% ~ 100%
        sb.setProgress(Math.round((Prefs.getBrightness() - 0.2f) * 100));
        box.addView(sb);

        final TextView label = new TextView(ctx);
        label.setTextSize(13);
        label.setPadding(0, pad / 2, 0, 0);
        label.setText("当前：" + Math.round(Prefs.getBrightness() * 100) + "%");
        box.addView(label);

        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) {
                float v = 0.2f + p / 100f;
                Prefs.setBrightness(v);
                label.setText("当前：" + Math.round(v * 100) + "%");
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) { }
        });

        AppDialogs.builder(ctx)
                .setTitle("阅读亮度")
                .setView(box)
                .setPositiveButton("完成", (d, w) -> ((MainActivity) ctx).recreate())
                .show();
    }

    /**
     * 已排除目录的条数。
     *
     * <p>用 {@link Prefs#splitPathList} 而不是裸 split：那套存储做过转义，
     * 裸 split 拿到的是未还原的串（含反斜杠的路径会对不上）。
     * 这里只数个数，但如果以后要按序号对应列表项，必须口径一致。
     */
    private int excludedCount(int scope) {
        return Prefs.excludedDirs(scope).size();
    }

    /** 管理某一类名单（PDF 排除目录 / 漫画屏蔽文件夹）：逐个取消，或清空 */
    private void manageExcluded(final int scope) {
        final boolean comic = (scope == Prefs.SCOPE_COMIC);
        final boolean novel = scope == Prefs.SCOPE_NOVEL;
        final String title = novel ? "小说排除文件夹" : comic ? "漫画屏蔽文件夹" : "PDF 排除目录";
        final String where = novel ? "小说页" : comic ? "漫画页" : "PDF 页";
        // ⚠️ 必须走 Prefs.splitPathList（1.9.1 修）。
        //
        // 存进去时做过 escSep 转义（`\` → `\\`、U+0001 → `\1`），
        // 而 removeExcluded() 会先 unescSep 还原再比较。
        // 原来这里直接 `raw.split("\u0001")` 拿到的是**未还原**的串，于是：
        //   ① 含反斜杠的路径在列表里显示成双反斜杠；
        //   ② 点它取消时 removeExcluded("a\\b") 内部解出 "a\b" ≠ 传入值，
        //      匹配失败 → 条目根本删不掉，但已经弹了「已取消排除」，
        //      然后递归重开列表，条目还在——用户会以为界面卡了。
        final java.util.List<String> dirs = Prefs.excludedDirs(scope);
        if (dirs.isEmpty()) {
            AppDialogs.builder(ctx)
                    .setTitle(title)
                    .setMessage("还没有" + (comic ? "屏蔽" : "排除") + "任何文件夹。\n\n"
                            + "在" + where + "的「全部」里长按某个文件夹，就能把它加进这份名单——"
                            + "扫描时会整棵跳过。\n\n"
                            + "名单仅影响当前类别，不会删除文件。\n\n"
                            + "（这里也是恢复的唯一入口：点一项即可取消。）")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        final String[] names = new String[dirs.size()];
        for (int i = 0; i < dirs.size(); i++) {
            String p = dirs.get(i);
            int slash = p.lastIndexOf('/');
            names[i] = (slash >= 0 ? p.substring(slash + 1) : p) + "\n" + p;
        }
        AppDialogs.builder(ctx)
                .setTitle(title + "（点一项取消）")
                .setItems(names, (d, w) -> {
                    Prefs.removeExcluded(dirs.get(w), scope);
                    // 1.14.18：不是「等下次扫描」，而是当场重扫 —— 列表立刻变
                    // 1.21.7：改调 rescanLibraryNow，首页与漫画页一起回来
                    ((MainActivity) ctx).rescanLibraryNow();
                    refreshFileSummary();
                    ((MainActivity) ctx).toast("已取消，正在重新扫描…");
                    manageExcluded(scope);
                })
                .setPositiveButton("全部恢复", (d, w) -> {
                    Prefs.setExcludedRaw(scope, "");
                    ((MainActivity) ctx).rescanLibraryNow();
                    refreshFileSummary();
                    ((MainActivity) ctx).toast("已全部恢复，正在重新扫描…");
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void pickRecentCount() {
        final int[] opts = {20, 50, 100, 200};
        String[] labels = {"20 条", "50 条", "100 条", "200 条"};
        AppDialogs.builder(ctx)
                .setTitle("最近列表数量")
                .setItems(labels, (d, w) -> {
                    Prefs.setRecentCount(opts[w]);
                    d.dismiss();          // ⚠️ 先关再 recreate（1.9.8，理由同 pickSort）
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    private void confirmClear() {
        AppDialogs.builder(ctx)
                .setTitle("提示")
                .setMessage("确定清空阅读记录吗？\n\n"
                        + "会清空 PDF、漫画和小说的最近记录、阅读进度与时长，不会删除收藏、原文件或视频记录。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    Prefs.clearAllProgress();
                    // 1.14.11 / L10：密码是明文存在内存里的（加密 PDF 的缩略图要用），
                    // 「清空阅读记录」在用户理解里就是抹掉全部痕迹，密码不该留着。
                    PdfEngine.clearPasswordCache();
                    ((MainActivity) ctx).toast("已清空阅读记录、进度与时长");
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    private void confirmClearVideoHistory() {
        MainActivity main = (MainActivity) ctx;
        AppDialogs.builder(ctx).setTitle("清空视频观看记录？")
                .setMessage("清空视频最近记录、播放时间点和看完状态。收藏和首页固定的视频仍可打开，下次从头播放。\n\n"
                        + "原文件、视频库目录、待关联的备份和阅读记录会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    boolean cleared = new VideoHistory(ctx).clearWatchHistory();
                    if (cleared) main.videoHistoryChanged();
                    main.toast(cleared ? "已清空视频观看记录" : "没有视频观看记录可清空");
                })
                .show();
    }

    private void reviewUnavailableVideos() {
        if (checkingVideoRecords) return;
        MainActivity main = (MainActivity) ctx;
        VideoHistory history = new VideoHistory(ctx);
        List<VideoHistory.Entry> recent = history.entries();
        if (recent.isEmpty()) {
            main.toast("视频最近列表为空");
            return;
        }

        checkingVideoRecords = true;
        main.toast("正在检查最近视频…");
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            boolean localAccess = Util.hasAllFiles(app);
            List<VideoHistory.Entry> candidates = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for (VideoHistory.Entry entry : recent) {
                if (!VideoHistory.isUnavailable(app, entry.uri, localAccess)) continue;
                candidates.add(entry);
                String path = LocalDocuments.path(entry.uri, false);
                labels.add(entry.title + "\n" + (path != null ? path : entry.uri.getLastPathSegment()));
            }
            main.runOnUiThread(() -> {
                checkingVideoRecords = false;
                if (main.isFinishing() || main.isDestroyed() || !isShown() || page != Page.ADVANCED) return;
                if (candidates.isEmpty()) main.toast("没有发现可清理的视频记录");
                else showUnavailableVideoChoices(main, history, candidates, labels);
            });
        }, "video-record-check").start();
    }

    private void showUnavailableVideoChoices(MainActivity main, VideoHistory history,
            List<VideoHistory.Entry> candidates, List<String> labels) {
        List<VideoHistory.Entry> selected = new ArrayList<>();
        AppDialogs.builder(ctx).setTitle("勾选要移出最近的视频")
                .setMultiChoiceItems(labels.toArray(new String[0]), null, (d, i, checked) -> {
                    if (checked) selected.add(candidates.get(i));
                    else selected.remove(candidates.get(i));
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("移出所选", (d, w) -> {
                    if (selected.isEmpty()) return;
                    int removed = history.removeRecentEntries(selected);
                    if (removed > 0) main.videoHistoryChanged();
                    main.toast(removed > 0 ? "已移出 " + removed + " 条最近视频记录" : "所选记录已更新，请重新检查");
                })
                .show();
    }

    /**
     * 清理「已删除的 PDF」留下的按书记录（1.14.11 / L2）。
     *
     * <p>为什么需要手动触发而不是启动时自动跑：判据是「路径的哈希不在存活集合里」，
     * 而哈希不可逆、最近列表又有数量上限，所以它只能做到「大概率对」。
     * 自动跑会悄悄抹掉一本书的阅读模式/亮度；放在这里让用户自己决定更稳妥。
     * 判据的完整局限写在 {@link Prefs#pruneOrphanDocKeys()} 的注释里。
     */
    /**
     * 导出诊断信息（1.24.18）。
     *
     * <p>为什么要确认框：这台机器的 logcat 被厂商掐了，出问题时唯一能看的就是
     * 这份文件。但它**包含环境信息与日志末尾**，发给别人之前主人应该知道里面有什么、
     * 没有什么。对话框里把这两点写清楚，比事后解释便宜。
     */
    private void exportDiagnostics() {
        AppDialogs.builder(ctx)
                .setTitle("导出诊断信息")
                .setMessage("会生成一份文本，包含：\n"
                        + "· 版本、机型、Android 版本、屏幕参数\n"
                        + "· Rust 内核是否加载、渲染质量档位\n"
                        + "· 缓存与扫描快照的大小\n"
                        + "· 日志文件末尾 400 行\n"
                        + "· 偏好项**数量**（只数键名，不含任何路径或书名）\n\n"
                        + "⚠️ 不含阅读进度、书名、目录路径，也不含任何书籍内容。\n"
                        + "文件存在应用私有目录，不联网、不自动上传。")
                .setPositiveButton("导出", (d, w) -> {
                    MainActivity host = (MainActivity) ctx;
                    host.toast("正在导出诊断信息…");
                    new Thread(() -> {
                        java.io.File f = Diagnostics.export(host.getApplicationContext());
                        if (f != null) {
                            Debug.log("diagnostics exported -> " + f.getName());
                            Debug.flush();
                        }
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            if (f == null) host.toast("导出失败（写文件出错）");
                            else host.toast("已导出：" + f.getName() + "（" + Util.size(f.length()) + "）");
                        });
                    }, "diag-export").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmPruneOrphans() {
        AppDialogs.builder(ctx)
                .setTitle("清理已删除书的记录")
                .setMessage("只清理能确认已删除的书籍记录，包括进度、时长和单书设置。不会删除书籍文件。\n\n"
                        + "保留最近、收藏、首页固定项，以及缺少原路径、权限不足或目录无法访问的记录。")
                .setPositiveButton("清理", (d, w) -> {
                    MainActivity host = (MainActivity) ctx;
                    new Thread(() -> {
                        java.util.List<String> pinned = new java.util.ArrayList<>();
                        try {
                            for (HomeResumePins.Pin pin : new HomeResumePins(host.getApplicationContext()).entries()) {
                                if (pin.path != null && !pin.path.isEmpty()) pinned.add(pin.path);
                            }
                        } catch (Throwable ignored) { }
                        int n = Prefs.pruneOrphanDocKeys(pinned);
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            host.toast(n == 0 ? "没有可清理的记录" : "已清理 " + n + " 条记录");
                            host.recreate();
                        });
                    }, "prune-orphans").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 恢复默认设置（1.13.5）。
     *
     * <p>确认框里把「不会动什么」写清楚——用户看到「恢复默认」四个字，
     * 最怕的就是自己的进度被一起清掉。这里逐项点名说清楚没有被动，
     * 比一句「放心，不会删数据」有用得多。
     */
    private View scanRootRow(String title, int scope) {
        String path = Prefs.scanRoot(scope);
        return detailRow(R.drawable.ic_folder, title + " 书库目录", "指定目录及其子目录",
                path.isEmpty() ? "全局扫描" : Util.displayName(path),
                v -> ((MainActivity) ctx).chooseScanRoot(scope, title));
    }

    private void confirmResetDefaults() {
        AppDialogs.builder(ctx)
                .setTitle("恢复默认设置")
                .setMessage("把所有设置项改回刚装好时的样子。\n\n"
                        + "会改的：阅读模式、亮度、裁边、反色、排序、副标题、"
                        + "排除目录、界面排布和视频播放、显示偏好等设置。\n\n"
                        + "不会动的：阅读和观看进度、最近、收藏、视频库目录、缩略图缓存及原文件。")
                .setNegativeButton("取消", null)
                .setPositiveButton("恢复默认", (d, w) -> {
                    String[] roots = {Prefs.scanRoot(Prefs.SCOPE_PDF), Prefs.scanRoot(Prefs.SCOPE_COMIC),
                            Prefs.scanRoot(Prefs.SCOPE_NOVEL)};
                    int n = Prefs.resetToDefaults() + new VideoPrefs(ctx).reset();
                    for (int scope = 0; scope < roots.length; scope++) {
                        if (!roots[scope].isEmpty()) ((MainActivity) ctx).invalidateScanRoot(scope);
                    }
                    ((MainActivity) ctx).toast(n > 0
                            ? "已恢复默认设置"
                            : "当前就是默认设置");
                    // 必须 recreate：亮度/深色这些是构造时读的，
                    // 不重建界面会继续显示旧值，用户会以为没生效。
                    ((MainActivity) ctx).recreate();
                })
                .show();
    }

    /** 当前阅读引擎的描述（同时用于验证 native 库是否加载成功） */
    private String engineLabel() {
        if (RustBridge.available()) {
            try {
                String v = RustBridge.nativeVersion();
                // 顺手做一次链路自检：2+3 必须等于 5
                if (RustBridge.nativeAdd(2, 3) == 5 && v != null && !v.isEmpty()) {
                    return "Rust 内核";
                }
                return "Rust 内核（自检异常）";
            } catch (Throwable t) {
                return "Rust 内核（调用失败）";
            }
        }
        return "系统 PdfRenderer";
    }

    /**
     * 点「阅读引擎」时的详情。
     *
     * <p>⚠️ 1.14.11：**默认只显示内核与版本两行**。
     * 原来这里一口气列出「版本 / 链路自检 / panic 拦截 / 原理说明」四段，
     * 而绝大多数用户点进来只是想确认「现在用的是哪个引擎」——
     * 自检数据是排查用的，不该占着正文。改成折叠到「自检」按钮里，
     * 需要证据时按一下才展开。
     */
    private void showEngineDetail() {
        final String summary;
        if (RustBridge.available()) {
            String v;
            try {
                v = RustBridge.nativeVersion();
            } catch (Throwable t) {
                v = "调用失败";
            }
            summary = "当前内核：Rust（hayro）\n版本：" + v;
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("当前内核：系统 PdfRenderer\n");
            sb.append("Rust 内核未启用");
            String why = RustBridge.unavailableReason();
            if (why != null && !why.isEmpty()) sb.append("\n原因：").append(why);
            summary = sb.toString();
        }

        AlertDialog.Builder b = AppDialogs.builder(ctx)
                .setTitle("阅读引擎")
                .setMessage(summary)
                .setPositiveButton("知道了", null);
        // Rust 可用时才给「自检」入口——系统引擎没有 native 链路可自检
        if (RustBridge.available()) {
            b.setNeutralButton("自检", (d, w) -> showEngineSelfTest());
        }
        b.show();
    }

    /**
     * 引擎自检详情（1.14.10 / H3 引入，1.14.11 从主弹窗折进来）。
     *
     * <p>三项都是「修好了也看不出来」的能力，所以留一个可主动触发的入口：
     * 链路自检（2+3=5 证明 JNI 通）、panic 拦截（故意在 native 里 panic，
     * 看进程还在不在）、设备 ABI。
     */
    private void showEngineSelfTest() {
        StringBuilder sb = new StringBuilder();
        String v;
        try {
            v = RustBridge.nativeVersion();
        } catch (Throwable t) {
            v = "调用失败: " + t;
        }
        int chk = -1;
        try {
            chk = RustBridge.nativeAdd(2, 3);
        } catch (Throwable ignored) { }
        int panicChk = -1;
        boolean survived = false;
        try {
            panicChk = RustBridge.nativeSelfTestPanic();
            survived = true;
        } catch (Throwable ignored) { }

        sb.append("链路自检：2+3=").append(chk)
          .append(chk == 5 ? " ✓" : " ✗").append("\n")
          .append("panic 拦截：")
          .append(!survived ? "取不到（异常）"
                  : panicChk == 1 ? "✓ 已拦下" : "✗ 未拦下").append("\n")
          .append("设备 ABI：").append(NativeProbe.abiInfo());

        AppDialogs.builder(ctx)
                .setTitle("引擎自检")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null)
                .show();
    }

    private void showAbout() {
        String engine;
        if (RustBridge.available()) {
            String v;
            try {
                v = RustBridge.nativeVersion();
            } catch (Throwable t) {
                v = "调用失败: " + t;
            }
            engine = "Rust 内核（" + v + "）";
        } else {
            engine = "Android 系统自带的 PdfRenderer";
        }
        AppDialogs.builder(ctx)
                .setTitle("关于软件")
                .setMessage(ctx.getString(R.string.app_name) + " " + BuildConfig.VERSION_NAME
                        + "\n\n离线阅读 PDF、漫画和小说，也可播放本地视频。"
                        + "\n• PDF：支持缩放、目录跳转和自动裁边。"
                        + "\n• 漫画：支持 CBZ、ZIP、7Z、RAR 和图片文件夹。"
                        + "\n• 小说：支持 TXT 和 EPUB，可上下滚动或左右翻页。"
                        + "\n• 视频：支持浏览文件夹、收藏和续播，使用 LibVLC 播放多种本地格式。"
                        + "\n\n备份包含阅读和观看进度、最近记录、收藏及视频屏蔽名单。原文件需另行复制。"
                        + "\n\n阅读文件和记录保存在本机。应用通过 GitHub 检查和下载更新。"
                        + "\n\nPDF 阅读内核\n" + engine)
                .setPositiveButton("知道了", null)
                .show();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
