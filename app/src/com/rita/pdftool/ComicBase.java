package com.rita.pdftool;

import android.content.Context;
import android.widget.LinearLayout;

/**
 * 漫画页的公共外壳（1.18.0）。
 *
 * <p>为什么需要它：漫画页现在是「标题 + 页签 + SwipePager（两页）」的结构，
 * 两页各是一个只画内容的 {@link ComicView}（asPage 模式）。主界面（{@link MainActivity}）
 * 只关心三件事——刷新、权限回来、返回键——这两层都得答得上来，于是抽出这个基类，
 * 让外面不用区分「外壳」还是「单页」。
 */
public abstract class ComicBase extends LinearLayout {

    ComicBase(Context c) {
        super(c);
    }

    /** 进页面/回前台时刷新（缓存过期就重扫） */
    public abstract void refreshIfStale();

    /** 存储权限回来之后 */
    public abstract void onPermissionResult();

    /** 返回键：消费掉了返回 true */
    public abstract boolean onBack();

    /**
     * 丢掉扫描结果、立刻重扫一次（1.21.7）。
     *
     * <p>给「屏蔽 / 恢复文件夹」用：排除名单变了之后，光靠缓存过期不够快 ——
     * {@code ScanCache.FRESH_MS} 是 60 秒，用户当场看不出变化。
     */
    public abstract void rescanNow();
}
