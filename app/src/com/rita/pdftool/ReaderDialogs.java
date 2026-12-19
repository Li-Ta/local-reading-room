package com.rita.pdftool;

import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/**
 * 阅读页的各类对话框（1.14.20 从 {@code PdfActivity} 搬出）。
 *
 * <h3>为什么搬</h3>
 *
 * <p>{@code PdfActivity} 原来 2300 行，里面掺着三种东西：界面装配、阅读状态、和
 * 十几个对话框。对话框是**叶子**——它们只往下调 {@link Prefs} / {@link PdfView} /
 * {@link PageBrowser}，不会反过来被别处调用，所以最适合整体搬走。
 * 搬完 {@code PdfActivity} 从 2307 行降到 1840 行。
 *
 * <h3>约定</h3>
 *
 * <ul>
 *   <li>PDF 与漫画的对话框接收 {@link PdfActivity}，通用对话框接收阅读页的宿主。</li>
 *   <li>换卷的状态和进度由宿主更新。</li>
 *   <li>⚠️ 别在这里碰渲染线程或引擎句柄：对话框跑在主线程，碰了就是另一种 bug。</li>
 * </ul>
 */
final class ReaderDialogs {

    /** 纯静态工具类，不实例化 */
    private ReaderDialogs() { }

    static AlertDialog offerAutoNextVolume(BaseActivity activity, File next, Runnable onConfirm) {
        AlertDialog dialog = AppDialogs.builder(activity)
                .setTitle("读完接下一卷")
                .setMessage(next.getName())
                .setPositiveButton("开启并跳到下一章", (ignored, which) -> onConfirm.run())
                .setNegativeButton("取消", null)
                .show();
        Button action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        int padding = activity.dp(14);
        action.setPadding(padding, action.getPaddingTop(), padding, action.getPaddingBottom());
        return dialog;
    }

    static void showPassword(PdfActivity a, final String wrongHint) {
        final android.widget.EditText input = new android.widget.EditText(a);
        input.setHint("输入打开密码");
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        // 密码框的字体要等宽，不然输入时字宽跳动很难看
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        int pad = a.dp(18);
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        AppDialogs.builder(a)
                .setTitle(wrongHint == null ? "这个 PDF 有密码" : "密码不对")
                .setMessage(wrongHint == null
                        ? "请输入打开密码。\n\n（密码只在本次打开时用，不会保存到任何地方）"
                        : wrongHint)
                .setView(box)
                .setNegativeButton("取消", (d, w) -> {
                    if (a.pdfView.getPageCount() <= 0) a.finish();
                })
                .setPositiveButton("打开", (d, w) -> {
                    String pw = input.getText().toString();
                    a.pendingPassword = pw;
                    // 重新走一遍打开流程（PdfView.open 会先 close 再 open，安全）
                    a.pdfView.open(a.path, pw);
                })
                .setCancelable(false)
                .show();
        // 自动聚焦并弹键盘，省一次点击
        input.requestFocus();
        input.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, 0);
        }, 200);
    }

    static void showJump(PdfActivity a) {
        final int total = a.pdfView.getPageCount();
        if (total <= 1) {
            a.toast("单页文档不需要跳页");
            return;
        }
        final android.widget.EditText input = new android.widget.EditText(a);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("1 ~ " + total);
        input.setText(String.valueOf(a.pdfView.getCurrentPage() + 1));
        input.setSelectAllOnFocus(true);
        int pad = a.dp(18);
        android.widget.FrameLayout box = new android.widget.FrameLayout(a);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

        AppDialogs.builder(a)
                .setTitle("跳转到第几页")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("跳转", (d, w) -> {
                    String s = input.getText().toString().trim();
                    try {
                        int n = Integer.parseInt(s);
                        if (n < 1 || n > total) {
                            a.toast("请输入 1 ~ " + total);
                            return;
                        }
                        a.jumpWithReturn(n - 1);
                    } catch (NumberFormatException e) {
                        a.toast("页码格式不对");
                    }
                })
                .show();
    }

    static void showPageBrowser(PdfActivity a) {
        final int total = a.pdfView.getPageCount();
        if (total <= 0) return;
        if (total == 1) {
            a.toast("单页文档不需要总览");
            return;
        }

        if (a.thumbs != null && a.thumbs.isReady()) {
            new PageBrowser(a, a.thumbs, a.pdfView.getCurrentPage(),
                    a::jumpWithReturn,
                    () -> showJump(a)).show();
            return;
        }
        if (a.thumbsLoading) {
            a.toast("正在准备缩略图，稍等一下");
            return;
        }

        a.thumbsLoading = true;
        a.toast("正在准备缩略图…");
        // 🔴 捕获「发起这次加载时的书」并在回调里比对（1.10.1 修）。
        //
        // PageThumbStore 绑死在构造时那个文件上。加载是异步的，
        // 期间用户完全可能滑到末页触发「自动接下一卷」，a.path 就变了；
        // 而 a.openResolved() 里只清「已经存在的 a.thumbs」，管不到这个在途的 store。
        // 回调回来后无条件 `a.thumbs = store` 的话，总览就会用**新书的页码**
        // 去索引**旧书的缩略图** —— 正是 1.9.8 修掉的现象从侧门又回来了。
        final String openedFor = a.path;
        final PageThumbStore store = new PageThumbStore(a, openedFor);
        store.setTargetWidth((int) (96 * a.getResources().getDisplayMetrics().density));
        store.open(ok -> {
            a.thumbsLoading = false;
            // ⚠️ 必须同时判 a.isDestroyed()，光判 a.isFinishing() 挡不住 a.recreate()。
            //
            // a.recreate()（改深色/夜间模式等设置时会走，MoreView 里有 7 处调用）
            // **不调用 a.finish()**，所以重建时 a.isFinishing() 恒为 false。
            // 那会出两件事：
            //   ① 在已销毁的 Activity 上 show() → WindowManager 抛
            //      BadTokenException: token is not valid → 主线程崩溃；
            //   ② `a.thumbs = store` 只写在已死的实例上，新实例拿不到它，
            //      而本实例的 onDestroy 早已跑完 → PageThumbStore 的引擎
            //      （hayro/PdfRenderer + mmap）永不关闭。
            // a.isDestroyed() 是 API 17+，本项目 minSdk 24，可用。
            if (a.isFinishing() || a.isDestroyed()) { store.close(); return; }
            // 🔴 期间换过书：这份缩略图属于上一本，直接丢弃（1.10.1）
            if (openedFor == null || !openedFor.equals(a.path)) { store.close(); return; }
            if (!ok) {
                store.close();
                a.toast("缩略图打不开这个文件");
                return;
            }
            a.thumbs = store;
            new PageBrowser(a, store, a.pdfView.getCurrentPage(),
                    a::jumpWithReturn,
                    () -> showJump(a)).show();
        });
    }

    static void showBrightness(PdfActivity a) {
        int pad = a.dp(18);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        final android.widget.SeekBar sb = new android.widget.SeekBar(a);
        sb.setMax(80);                                  // 20~100，步长 1
        sb.setProgress(Math.round((a.currentBrightness() - 0.2f) * 100));
        box.addView(sb);

        final TextView label = new TextView(a);
        label.setTextSize(13);
        label.setPadding(0, pad / 2, 0, 0);
        // 提示这是「只对这本书生效」，免得用户以为改了全局
        label.setText("当前：" + Math.round(a.currentBrightness() * 100) + "%（仅本书）");
        box.addView(label);

        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) {
                float v = 0.2f + p / 100f;
                // 只记这本书，不动全局默认（1.9.7）
                Prefs.setBrightnessFor(a.path, v);
                a.applyBrightness();
                label.setText("当前：" + Math.round(v * 100) + "%（仅本书）");
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) { }
        });

        AppDialogs.builder(a)
                .setTitle("阅读亮度")
                .setView(box)
                .setPositiveButton("完成", null)
                .show();
    }

    static void showReadingMode(PdfActivity a) {
        AppDialogs.builder(a).setTitle("阅读方式")
                .setSingleChoiceItems(new String[]{"上下连续滚动", "左右翻页"}, a.pdfView.isVertical() ? 0 : 1,
                        (d, which) -> {
                            boolean vertical = which == 0;
                            a.pdfView.setVertical(vertical);
                            Prefs.setVerticalFor(a.path, vertical);
                            a.refreshProgressUi();
                            d.dismiss();
                        }).setNegativeButton("取消", null).show();
    }

    static void showLocation(PdfActivity a) {
        if (a.isComicDocument()) {
            AppDialogs.builder(a).setTitle("漫画定位")
                    .setItems(new String[]{"页面总览", "跳页", "上一卷", "下一卷", "放大查看当前页（可保存）", "查看动图原图"}, (d, which) -> {
                        if (which == 0) showPageBrowser(a);
                        else if (which == 1) showJump(a);
                        else if (which == 4) a.openComicPageViewer(a.pdfView.getCurrentPage());
                        else if (which == 5) a.showReaderGifs(a.pdfView.getCurrentPage(), true);
                        else a.confirmSiblingVolume(which == 3);
                    }).setNegativeButton("取消", null).show();
        } else {
            AppDialogs.builder(a).setTitle("PDF 定位")
                    .setItems(new String[]{"页面总览", "跳页", "目录", "上一卷", "下一卷", "搜索 PDF 正文", "查看动图附件"}, (d, which) -> {
                        if (which == 0) showPageBrowser(a);
                        else if (which == 1) showJump(a);
                        else if (which == 2) showOutline(a);
                        else if (which == 3 || which == 4) a.confirmSiblingVolume(which == 4);
                        else if (which == 6) a.showReaderGifs(a.pdfView.getCurrentPage(), true);
                        else a.searchPdfText();
                    }).setNegativeButton("取消", null).show();
        }
    }

    static void showDisplay(PdfActivity a) {
        boolean comic = a.isComicDocument();
        String[] items = comic
                ? new String[]{
                        a.pdfView.isZoomed() ? "复位到 1 倍" : "缩放复位（当前 1 倍）",
                        Prefs.isAutoCrop() ? "关闭自动裁白边" : "开启自动裁白边",
                        Prefs.isNightInvert() ? "关闭夜间反色" : "开启夜间反色",
                        Prefs.isComicAnimAutoPlay() ? "关闭动图自动播放" : "开启动图自动播放",
                        Prefs.isComicTapZoom() ? "关闭单击图片放大查看" : "开启单击图片放大查看"
                }
                : new String[]{
                        a.pdfView.isZoomed() ? "复位到 1 倍" : "缩放复位（当前 1 倍）",
                        Prefs.isAutoCrop() ? "关闭自动裁白边" : "开启自动裁白边",
                        Prefs.isNightInvert() ? "关闭夜间反色" : "开启夜间反色"
                };
        AppDialogs.builder(a).setTitle("显示设置")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        a.pdfView.resetZoom();
                        a.toast("已复位到 1 倍");
                    } else if (which == 1) {
                        boolean crop = !Prefs.isAutoCrop();
                        Prefs.setAutoCrop(crop);
                        a.pdfView.setAutoCrop(crop);
                        a.toast(crop ? "已开启自动裁白边（重新渲染后生效）" : "已关闭自动裁白边");
                    } else if (which == 2) {
                        boolean invert = !Prefs.isNightInvert();
                        Prefs.setNightInvert(invert);
                        a.pdfView.setNightInvert(invert);
                        a.toast(invert ? "已开启夜间反色" : "已关闭夜间反色");
                    } else if (which == 3 && comic) {
                        boolean autoPlay = !Prefs.isComicAnimAutoPlay();
                        Prefs.setComicAnimAutoPlay(autoPlay);
                        a.pdfView.setComicAnimAutoPlay(autoPlay);
                        a.toast(autoPlay ? "已开启动图自动播放（支持 GIF / 动图 WebP）" : "已关闭动图自动播放，长按仍可查看动图");
                    } else if (which == 4 && comic) {
                        boolean tapZoom = !Prefs.isComicTapZoom();
                        Prefs.setComicTapZoom(tapZoom);
                        a.pdfView.setComicTapZoom(tapZoom);
                        a.toast(tapZoom ? "已开启单击图片放大查看（轻点屏幕正中仍唤出工具栏）" : "已关闭单击图片放大查看，长按仍可放大查看");
                    }
                }).setNegativeButton("取消", null).show();
    }

    static void showMenu(PdfActivity a) {
        boolean comic = a.isComicDocument();
        java.util.List<String> items = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        items.add("文件信息");
        actions.add(() -> showInfo(a));
        if (comic) {
            items.add("保存当前页到手机");
            actions.add(() -> saveCurrentComicPage(a));
        }
        items.add(Prefs.isKeepOn() ? "关闭屏幕常亮" : "开启屏幕常亮");
        actions.add(() -> {
            boolean keep = !Prefs.isKeepOn();
            Prefs.setKeepOn(keep);
            if (keep) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            a.toast(keep ? "已开启屏幕常亮" : "已关闭屏幕常亮");
        });
        items.add(a.pdfView.isRtlPage() ? "翻页方向：从右往左" : "翻页方向：从左往右");
        actions.add(() -> {
            boolean rtl = !a.pdfView.isRtlPage();
            if (comic) Prefs.setComicRtlFor(a.path, rtl);
            else Prefs.setRtlPage(rtl);
            a.pdfView.setRtlPage(rtl);
            a.toast(rtl ? "翻页方向：从右往左" : "翻页方向：从左往右");
        });
        items.add(Prefs.isAutoNext() ? "关闭读完自动接下一卷" : "开启读完自动接下一卷");
        actions.add(() -> {
            boolean next = !Prefs.isAutoNext();
            Prefs.setAutoNext(next);
            a.toast(next ? "读完自动接下一卷：开" : "读完自动接下一卷：关");
        });
        if (a.hasJumpReturn()) {
            items.add("返回跳转前位置");
            actions.add(a::returnFromJump);
        }
        AppDialogs.builder(a).setTitle(Util.displayName(a.path))
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("关闭", null).show();
    }

    private static void saveCurrentComicPage(PdfActivity a) {
        if (a.pdfView == null || a.pdfView.getPageCount() <= 0) return;
        final int page = a.pdfView.getCurrentPage();
        final String hint = Util.displayName(a.path) + "_p" + (page + 1);
        final android.content.Context app = a.getApplicationContext();
        a.pdfView.requestComicPageImage(page, raw -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if (raw == null || raw.length == 0) {
                a.toast("无法读取当前漫画页原图");
                return;
            }
            new Thread(() -> {
                ImageExport.Result res = ImageExport.saveToGallery(app, hint, raw);
                a.runOnUiThread(() -> {
                    if (!a.isFinishing() && !a.isDestroyed()) a.toast(res.message);
                });
            }, "comic-save-page").start();
        });
    }

    static void showOutline(PdfActivity a) {
        if (a.pdfView == null || a.pdfView.getPageCount() <= 0) {
            a.toast("页面还没准备好");
            return;
        }
        // ⚠️ 不直接 a.toast「正在读取目录…」（1.14.10 实测踩到）：
        // 读取通常会在一帧内完成，a.toast 和紧随其后的对话框会同屏叠着，
        // 关掉对话框后那条提示还挂着（截图实证）。
        // 改成延迟 400ms 才提示：正常情况根本看不到，只有慢文件才出现。
        final boolean[] arrived = {false};
        a.ui.postDelayed(() -> {
            if (!arrived[0] && !a.isFinishing() && !a.isDestroyed()) {
                a.toast("正在读取目录…");
            }
        }, 400);
        a.pdfView.requestOutline(entries -> {
            arrived[0] = true;
            if (a.isFinishing() || a.isDestroyed()) return;
            // ⚠️ 1.14.12（E3）：null 与空表是两件事，必须分开说。
            //   null   = 当前引擎（系统 PdfRenderer）不暴露大纲，读不了；
            //   空表   = 引擎支持，但这本书确实没有目录。
            // 原来两者都报「这本 PDF 没有目录」，等于把「我读不了」说成「它没有」。
            if (entries == null) {
                a.toast("当前引擎读不了目录（系统引擎不支持），换 Rust 内核可查看");
                return;
            }
            if (entries.isEmpty()) {
                a.toast("这本 PDF 没有目录");
                return;
            }
            final String[] labels = new String[entries.size()];
            for (int i = 0; i < entries.size(); i++) {
                PdfEngine.OutlineEntry e = entries.get(i);
                StringBuilder sb = new StringBuilder();
                // 缩进：每层两个全角空格（半角在中文标题里对齐不好看）
                for (int d = 0; d < e.depth && d < 8; d++) sb.append("　　");
                sb.append(e.title);
                if (e.page >= 0) {
                    sb.append("　· 第 ").append(e.page + 1).append(" 页");
                } else {
                    sb.append("　（无页码）");
                }
                labels[i] = sb.toString();
            }
            AppDialogs.builder(a)
                    .setTitle("目录（共 " + entries.size() + " 条）")
                    .setItems(labels, (d, w) -> {
                        PdfEngine.OutlineEntry e = entries.get(w);
                        if (e.page < 0) {
                            a.toast("这一条没有页码，跳不过去");
                            return;
                        }
                        a.setBarsVisible(false);
                        a.jumpWithReturn(e.page);
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        });
    }

    static void showInfo(PdfActivity a) {
        File f = new File(a.path);
        int cur = a.pdfView.getCurrentPage() + 1;
        int all = a.pdfView.getPageCount();
        AppDialogs.builder(a)
                .setTitle("文件信息")
                .setMessage("名称：" + f.getName()
                        + "\n大小：" + Util.size(f.length())
                        + "\n页数：" + all + "（当前第 " + cur + " 页）"
                        + "\n修改：" + Util.time(f.lastModified())
                        + "\n\n路径：\n" + a.path)
                .setPositiveButton("知道了", null)
                .show();
    }
}
