package com.rita.pdftool;

import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

/**
 * {@link PdfView} 的手势监听器（1.14.22 从 PdfView 的构造函数里搬出）。
 *
 * <h3>为什么搬</h3>
 *
 * <p>PdfView 原来 3547 行，两个匿名监听器（缩放 33 行 + 手势 175 行）嵌在构造函数里，
 * 跟 20 多个 view 内部状态纠缠，读一次要来回翻。搬出来之后：
 * 手势**怎么判**集中在这个文件，PdfView 只负责**怎么做**（滚动、翻页、重排）。
 *
 * <h3>约定</h3>
 *
 * <ul>
 *   <li>两个监听器都持有 {@code v}（那个 PdfView），所有状态读写都走 {@code v.xxx}；
 *       为此 PdfView 里一部分字段/方法从 private 放宽到**包内可见**，
 *       原因同 1.14.20 的 ReaderDialogs：同包工具类比造回调接口实在。</li>
 *   <li>⚠️ 这里**绝不**碰渲染线程/引擎句柄——手势回调跑在主线程。</li>
 *   <li>行为与搬家前**逐字一致**：包括那些「为什么不这样写」的注释，都是踩坑记录，别删。</li>
 * </ul>
 */
final class PdfGestures {

    private PdfGestures() { }

    /** 双指缩放 */
    static final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        private final PdfView v;
        ScaleListener(PdfView v) { this.v = v; }

        @Override public boolean onScale(ScaleGestureDetector d) {
            float old = v.scale;
            v.scale = Math.max(0.5f, Math.min(6f, v.scale * d.getScaleFactor()));
            if (v.vertical) {
                float focus = d.getFocusY();
                v.scrollY = (v.scrollY + focus) * (v.scale / old) - focus;
                v.clampScroll();
            } else {
                // 横向：以双指中心相对视图中线的偏移为锚点缩放，再夹住平移范围
                float focus = d.getFocusX() - v.getWidth() / 2f;
                v.panX = (v.panX - focus) * (v.scale / old) + focus;
                v.clampPanX();
            }
            v.invalidate();
            return true;
        }
        @Override public void onScaleEnd(ScaleGestureDetector d) {
            // 缩放结束后按新尺寸重排并重渲染可见页
            if (v.getWidth() > 0) {
                // 缩放级别变了 → 放行之前渲染失败的页（1.14.9）。
                // 同一页在 1.0 倍下 OOM，不代表 3.0 倍下也必然 OOM；
                // 但反过来，若缩放没变就什么都别做，让黑名单继续生效。
                v.maybeRetryFailedOnScaleChange();
                v.computeLayout();
                v.clampPanX();      // 缩回 1 倍时把平移量清掉
                v.invalidate();
            }
            v.notifyZoomChanged();
        }
    }

    /** 点击 / 双击 / 长按 / 拖动 / 甩动 */
    static final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        private final PdfView v;
        GestureListener(PdfView v) { this.v = v; }

        @Override public boolean onDown(MotionEvent e) {
            v.scroller.forceFinished(true);
            v.flinging = false;
            return true;
        }
        @Override public boolean onSingleTapUp(MotionEvent e) {
            // ⚠️ 边缘点击翻页已【整体移除】（1.8.9，按主人要求）。
            //
            // 演变过程：
            //   1.8.8 之前 —— 左右边缘点击翻页对纵向也生效，长条漫画一页跨
            //     5~6 屏时，手指在左侧轻点一下就被判成「上一页」，
            //     goPage 又把视口吸附到那页页首 → 画面唰地退回好几屏。
            //     主人报「看着看着，突然就跳到前面去了」。
            //   1.8.8 —— 加 `!v.vertical` 守卫，纵向不再误触（横向保留）。
            //   1.8.9 —— 主人要求「把左右上下的点击效果去掉，只留中间的
            //     点击唤起和收起状态栏」。于是**横向也不再点边缘翻页**。
            //
            // 现在屏幕上**只有中间区域**的点击有动作（见 onSingleTapConfirmed）。
            // 翻页请用：横向滑动手势 / 底栏「上一页 · 下一页」/
            // 进度条 / 总览 / 跳页 —— 够用了，而且不会误触。
            // （音量键翻页已于 1.14.5 移除，见 PdfActivity 同名注释。）
            return true;
        }
        @Override public boolean onSingleTapConfirmed(MotionEvent e) {
            // 只有**中间这块矩形**才唤起/收起工具栏；四周（左/右/上/下）一律不响应。
            //
            // 原来是「只看横向比例」——x 在 32%~68% 之间就触发，纵向不限。
            // 于是屏幕最上面和最下面（中间那一列）点了也会切工具栏，
            // 侧躺看、或者手指搭在屏幕下缘时很容易误触。
            // 1.8.9 按主人要求收紧成矩形：横向 30%~70%、纵向 25%~75%。
            // 这块约 40%×50% 屏面（1116×2480 上约 446×1240 px），够大、好点中。
            if (v.listener != null) {
                float x = e.getX(), y = e.getY();
                float w = v.getWidth(), h = v.getHeight();
                boolean inX = x >= w * 0.30f && x <= w * 0.70f;
                boolean inY = y >= h * 0.25f && y <= h * 0.75f;
                if (inX && inY) {
                    v.performClick();
                    v.listener.onCenterTap();
                }
            }
            return true;
        }
        @Override public boolean onDoubleTap(MotionEvent e) {
            float old = v.scale;
            if (v.scale > 1.5f) {
                // ⚠️⚠️ **还原到当前页，不是回到文档开头**（1.9.1 修的真 bug）。
                //
                // 原来这里写的是 `v.scale = 1f; v.scrollY = 0; v.pageScrollX = 0;`。
                // 纵向模式下 v.scrollY 是**全文档连续坐标**（第 50 页的页首
                // 可能是 300 多万像素），清 0 就等于把视口搬回第 1 页页首。
                // 而 v.current 又没跟着改 → 页码还显示第 50 页、画面却在第 1 页，
                // 接着按「下一页」会 v.goPage(51)，跳到一半的位置上。
                // 真机实测：滚到第 19 页双击放大再双击还原，v.current 恒为 1。
                //
                // 正解就是同文件 v.resetZoom() 的算法：按当前页页首定位。
                v.scale = 1f;
                v.pageScrollX = 0;
                v.scroller.forceFinished(true);
                v.flinging = false;
                if (v.vertical && v.pageTops != null && v.current < v.pageTops.length) {
                    v.scrollY = v.pageTops[v.current] * v.scale;
                    v.clampScroll();
                } else {
                    v.scrollY = 0;
                }
            } else {
                v.scale = 2f;
                if (v.vertical) {
                    float fy = e.getY();
                    v.scrollY = (v.scrollY + fy) * (v.scale / old) - fy;
                    v.clampScroll();
                }
            }
            if (v.getWidth() > 0) v.computeLayout();
            // 双击缩放同样改变缩放级别 → 放行失败页（1.14.9）。
            // 必须在 computeLayout 之后判：computeLayout 会按新 v.scale 算页高，
            // 而 maybeRetryFailedOnScaleChange 比较的正是 v.scale 的值。
            v.maybeRetryFailedOnScaleChange();
            v.invalidate();
            v.notifyZoomChanged();      // 让「复位」按钮跟着亮/灰
            return true;
        }
        /**
         * 长按页面（1.13.4）：给调用方一个「在这一页做记号」的入口。
         *
         * <p>⚠️ 拖动过就不算长按。GestureDetector 在手指按住不动时也会先
         * 判出 onScroll（微小抖动），单靠它自己的判定会误触；这里用
         * {@link #v.moved}（ACTION_MOVE 里超过 10px 才置位）二次过滤，
         * 保证「长按拖动看图」不会弹加书签框。
         *
         * <p>也没在缩放中响应：双指按住时 GestureDetector 照样会走
         * onLongPress，那时候用户是在量尺寸，不是要加书签。
         */
        @Override public void onLongPress(MotionEvent e) {
            if (v.moved || v.scaleDetector.isInProgress()) return;
            if (v.listener == null || !v.isPositionReady()) return;
            float[] pos = v.getPosition();
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            v.listener.onLongPressPage((int) pos[0], pos[1]);
        }
        @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            if (v.scaleDetector.isInProgress()) return false;
            v.moved = true;
            if (v.vertical) {
                v.scrollY += dy;
                v.clampScroll();
            } else {
                // ⚠️ 横向模式放大后：拖动应该是「平移当前页」，不是翻页（1.9.2）。
                //
                // 原来横向模式的 v.pageScrollX 只服务于「翻页手势」，
                // 松手必定 v.settleHorizontal() 吸附回整页——于是放大到 2 倍后
                // 只能看到页面中间那一块，两边永远够不着，等于没法读。
                // 这也是我上一轮说的「真缺陷」，不是新功能。
                //
                // 判据用 `v.scale > 1.01`：1 倍时保持原来的翻页手感不变，
                // 放大后才切成平移。
                if (v.zoomedPanning()) {
                    v.panX -= dx;
                    v.clampPanX();
                } else {
                    v.pageScrollX -= dx;
                }
            }
            v.invalidate();
            return true;
        }
        @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            if (v.scaleDetector.isInProgress() || e1 == null) return false;
            if (v.vertical) {
                int maxY = (int) Math.max(0, v.contentH * v.scale - v.getHeight());
                // 已经在底部还继续往上拉 = 想继续读（1.9.7）。
                // 单页完整显示时 maxY 为零，仍可以接下一卷。
                if (v.isPositionReady() && vy < -700 && v.scrollY >= maxY - 2f) {
                    v.notifyReachEnd();
                    // 🔴 通知完必须**立刻 return**（1.9.8 补，与 goPage 同一个坑）。
                    //
                    // v.notifyReachEnd() 是同步回调，PdfActivity.onReachEnd()
                    // 会在里面 openResolved() 换掉整个文档：v.scrollY 被清零、
                    // v.contentH/maxY 变成新书的。如果这里继续往下走，
                    // 下面那句 v.scroller.fling(...) 用的是**旧书的 maxY**，
                    // 而 v.flinging=true 会让 onDraw 每帧 `v.scrollY = v.scroller.getCurrY()`，
                    // 于是新书一打开就自己往下滚，还会每帧覆盖 v.pendingRestore
                    // 设置的恢复位置 —— 用户看到「接续后画面自己滚走」。
                    return true;          // 手势已被消费，换书后不该再 fling
                }
                if (maxY <= 0) return false;
                v.flinging = true;
                v.scroller.fling(0, (int) v.scrollY, 0, (int) -vy, 0, 0, 0, maxY);
                v.postInvalidateOnAnimation();
                return true;
            } else {
                // 放大状态下，横向快速滑动是「继续平移」而不是翻页
                if (v.zoomedPanning()) {
                    float maxX = v.maxPanX();
                    if (maxX <= 0) return false;
                    int half = Math.max(1, (int) (maxX / 2f));
                    v.flinging = true;
                    v.scroller.fling((int) v.panX, 0, (int) vx, 0,
                            -half, half, 0, 0);
                    v.postInvalidateOnAnimation();
                    return true;
                }
                if (Math.abs(vx) > 700) {
                    // 左滑（vx<0）在 LTR 下是「下一页」；RTL 下降级方向要反过来
                    boolean next = vx < 0;
                    if (v.rtlPage) next = !next;
                    // goPage 内部会判越界并通知（1.9.7），不用在这里重复判
                    v.goPage(next ? v.current + 1 : v.current - 1);
                    return true;
                }
            }
            return false;
        }
    }
}
