package com.rita.pdftool;

import android.content.Context;
import android.widget.LinearLayout;

/**
 * 小说页的公共外壳（与 {@link ComicBase} 同一角色、同一套接口）。
 *
 * <p>为什么要有它：小说页和漫画页一样是「标题 + 页签 + SwipePager（两页）」结构，
 * 两页各是一个只画内容的 {@link NovelView}。主界面（{@link MainActivity}）
 * 只关心三件事——刷新、权限回来、返回键——两层都得答得上来，
 * 于是抽出基类，让外面不用区分「外壳」还是「单页」。
 *
 * <p>⚠️ 与 {@code ComicBase} 刻意**不合并**：两个页面的业务完全独立
 * （漫画认压缩包，小说认文本），合并成一个基类会把两边的字段全搅在一起，
 * 变成又一个「什么都管」的类。项目里 {@code ComicBase} 的注释也是这个立场。
 */
public abstract class NovelBase extends LinearLayout {

    NovelBase(Context c) {
        super(c);
    }

    /** 进页面/回前台时刷新（缓存过期就重扫） */
    public abstract void refreshIfStale();

    /** 存储权限回来之后 */
    public abstract void onPermissionResult();

    /** 返回键：消费掉了返回 true */
    public abstract boolean onBack();

    /** 丢掉扫描结果、立刻重扫一次 */
    public abstract void rescanNow();
}