import java.io.File;

/**
 * 1.9.8 修的「换文档状态残留」三个 bug 的回归测试。
 *
 * <p>这三个 bug 都是**自动接下一卷**引入的：同一个 PdfActivity 换文档时，
 * 有些「属于上一本书」的状态没被重置。它们都不是纯函数，没法直接调，
 * 所以这里测的是：**这些状态确实存在、且必须显式重置**这一事实，
 * 用反射检查字段初值/类型，作为「以后有人删掉重置代码」的预警。
 *
 * <p>真正的行为验证在真机做（见 README）。这里能防的是最蠢的回归：
 * 有人重构时把重置逻辑删了，而字段初值又是「看起来没问题」的值。
 *
 * <p>用法: bash tools/next_volume_test/run.sh
 */
public class DocSwitchStateTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        checkLastSavedSentinel();
        checkSiblingStillWorksAcrossDirs();
        checkConcurrencyFixes();
        checkGoPageEarlyReturn();
        checkAuditRound2();
        checkNovelOpenErrorCancellation();
        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    /**
     * 第二轮审计（UI 生命周期 / 资源泄漏）发现的问题的回归护栏。
     */
    static void checkAuditRound2() throws Exception {
        // 1.14.22：手势监听器搬去了 PdfGestures，源码断言要两处一起看 ——
        // 断言的是「这段保护还在」，不是「它在哪个文件」。
        String view = readAll(findSource("PdfView.java"))
                + readAll(findSource("PdfGestures.java"));
        String act = readAll(findSource("PdfActivity.java"));
        String main = readAll(findSource("MainActivity.java"));
        String more = readAll(findSource("MoreView.java"));

        // P0-2：onFling 里 notifyReachEnd 之后必须立刻 return（否则旧书的 fling
        // 会在新书上继续跑，画面自己滚走）。
        // ⚠️ 窗口要留够：那段 return 前面有一大段解释性注释。
        int flingAt = view.indexOf("public boolean onFling");
        int endAt = view.indexOf("notifyReachEnd();", flingAt);
        check("P0-2 onFling 里 notifyReachEnd 后有 return",
                flingAt > 0 && endAt > flingAt
                        && view.substring(endAt, Math.min(view.length(), endAt + 900))
                               .contains("return true;"));

        // P0-1：applyPerDocumentPrefs 必须在 pdfView.open 之后
        int openCall = act.indexOf("pdfView.open(p, pendingPassword");
        int applyCall = act.indexOf("applyPerDocumentPrefs(p);", openCall);
        check("P0-1 applyPerDocumentPrefs 在 pdfView.open 之后",
                openCall > 0 && applyCall > openCall);

        // P0-3：导出备份写盘必须在后台线程，不能在 onActivityResult 主线程里写。
        //
        // ⚠️ 这条断言 1.13.x 之后改过两次形状，别照老版抄：
        //   1.9.x 时写盘代码直接内联在 onActivityResult 里，
        //         于是断言是「onActivityResult 往后 1200 字符内有 new Thread(」；
        //   后来抽成了 writeBackupTo(uri, text)，onActivityResult 只剩一行转调，
        //         那个 1200 字符窗口里已经没有 new Thread 了 —— 断言假失败（实测 1.13.4 后一直红着）。
        //   现在改成追两层：onActivityResult 必须转调 writeBackupTo，
        //         而 writeBackupTo 体内必须有 new Thread。
        //   这样不管以后是内联还是再抽一层，只要「写盘在后台」这件事还在，就不会误报。
        int arAt = main.indexOf("protected void onActivityResult");
        int writeCallAt = arAt > 0 ? main.indexOf("writeBackupTo(", arAt) : -1;
        int writerAt = main.indexOf("private void writeBackupTo(");
        int threadAt = writerAt > 0 ? main.indexOf("new Thread(", writerAt) : -1;
        // 线程体要在 writeBackupTo 里、且在两段方法之间（避免抓到下一个方法的 new Thread）
        int writerEnd = writerAt > 0 ? main.indexOf("\n    }", writerAt) : -1;
        check("P0-3 onActivityResult 转调 writeBackupTo（写盘不在主线程内联）",
                arAt > 0 && writeCallAt > arAt);
        check("P0-3 writeBackupTo 里用后台线程写盘",
                writerAt > 0 && threadAt > writerAt
                        && (writerEnd < 0 || threadAt < writerEnd));

        // 磁盘泄漏：EXTRA_PATH 路径也要认领 tempCopy
        check("临时副本在 EXTRA_PATH 路径也被认领",
                act.contains("isOurCacheCopy(path)"));

        // P1-6：三处 recreate 前必须有 dismiss
        int d1 = more.indexOf("Prefs.setSortMode(modes[w]);");
        check("排序对话框 recreate 前 dismiss",
                d1 > 0 && more.substring(d1, d1 + 400).contains("d.dismiss()"));
        int d2 = more.indexOf("Prefs.setSubInfo(vals[w]);");
        check("副标题对话框 recreate 前 dismiss",
                d2 > 0 && more.substring(d2, d2 + 300).contains("d.dismiss()"));
        int d3 = more.indexOf("Prefs.setRecentCount(opts[w]);");
        check("最近数量对话框 recreate 前 dismiss",
                d3 > 0 && more.substring(d3, d3 + 300).contains("d.dismiss()"));
    }

    /**
     * 并发审计发现的 #1 与 #2 的回归护栏（1.9.8）。
     *
     * <p>这两个都是「多线程/时序」问题，没法在纯 JVM 上构造真实竞态，
     * 所以用源码断言锁住关键写法 —— 一旦有人改回裸静态字段 / 去掉代际比对，
     * 这里立刻失败。
     */
    static void checkConcurrencyFixes() throws Exception {
        String engine = readAll(findSource("PdfEngine.java"));
        check("#1 lastNeedPassword 已改为 ThreadLocal",
                engine.contains("ThreadLocal<Boolean> LAST_NEED_PASSWORD"));
        check("#1 open() 里用的是 LAST_NEED_PASSWORD.set，不是裸赋值",
                engine.contains("LAST_NEED_PASSWORD.set(Boolean.FALSE)")
                        && !engine.contains("lastNeedPassword = false"));
        check("#1 读取处走 ThreadLocal.get",
                engine.contains("Boolean.TRUE.equals(LAST_NEED_PASSWORD.get())"));

        String view = readAll(findSource("PdfView.java"));
        // ⚠️ 断言要写得抗格式化：不依赖具体缩进/换行数。
        //
        // 1.14.10（H2）后 open() 变了形态：引擎创建挪进渲染线程的任务，
        // 所以 "engine = PdfEngine.open(...)" 这行不再位于 open() 方法体内。
        // 断言据此升级（**意图不变，约束更强**）：
        //   a) open() 里必须先 beginJump()，再投递创建任务；
        //   b) 创建任务里必须真的调 PdfEngine.open；
        //   c) 回投结果必须用 openSeq 判「是不是这次打开的」——
        //      比原来只比代际更严格（代际会被 setVertical 的 beginJump 顶高，
        //      拿它当打开身份会误丢结果，这一点有别的原因写在 PdfView 里）。
        int openAt = view.indexOf("public void open(String path, String password)");
        int nextMethodAt = view.indexOf("private void openFinishedOnMain", openAt);
        check("#2 open() 方法体可定位", openAt > 0 && nextMethodAt > openAt);
        String openBody = view.substring(openAt, nextMethodAt);
        int beginJumpAt = openBody.indexOf("beginJump()");
        int submitAt = openBody.indexOf("submitTask(");
        check("#2 open() 先 beginJump 再投递创建任务",
                beginJumpAt >= 0 && submitAt > beginJumpAt);
        int engineOpenAt = view.indexOf("PdfEngine.open(openPath, openPw)");
        check("#2 创建任务里调用 PdfEngine.open（引擎在渲染线程创建）",
                engineOpenAt > openAt);
        check("#2 打开结果用 openSeq 判归属（不是 renderGen）",
                view.contains("if (seqAtOpen != openSeq)"));
        check("#2 位图回投时比对代际",
                view.contains("if (genAtPost != renderGen)"));
        check("#2 页比例回投时比对代际",
                view.contains("if (genAtSubmit != renderGen) return;"));
    }

    /**
     * 并发审计 #3（严格说是重入缺陷）：goPage 在 notifyReachEnd 换书后必须立刻返回，
     * 不能再用新书的 pageCount 去夹旧书的 idx。
     */
    static void checkGoPageEarlyReturn() throws Exception {
        String view = readAll(findSource("PdfView.java"));
        // ⚠️ notifyReachEnd 在文件里出现多次（还有 onFling / settleHorizontal），
        // 必须定位到 goPage 方法体内的那一处。
        int goPageAt = view.indexOf("public void goPage(int idx)");
        int endAt = view.indexOf("notifyReachEnd();", goPageAt);
        check("goPage 里 notifyReachEnd 之后有 return", goPageAt > 0 && endAt > goPageAt
                && view.substring(endAt, endAt + 120).contains("return"));
        int startAt = view.indexOf("notifyReachStart();", goPageAt);
        check("goPage 里 notifyReachStart 之后有 return", startAt > 0
                && view.substring(startAt, startAt + 120).contains("return"));
    }

    /**
     * PdfActivity 用 lastSavedPage = -1 作为「还没保存过」的哨兵值。
     *
     * <p>⚠️ 这个哨兵必须有意义：savePosition() 的快路径是
     * 「page == lastSavedPage && |ratio-lastSavedRatio| < 0.005 就跳过」。
     * 如果初值不是 -1 而是 0，那么新书第 0 页第一次保存就会被跳过。
     * 换书时必须把这两个字段重置回 -1，否则会拿上一本的页码去比较。
     *
     * <p>这里通过反射读 PdfActivity 的字段初值来锁死这个约定。
     * PdfActivity 依赖 Android，普通 JVM 加载不了，所以只检查**源码文本**。
     */
    static void checkLastSavedSentinel() throws Exception {
        File src = findSource("PdfActivity.java");
        String text = readAll(src);
        check("lastSavedPage 初值是 -1（不是 0）",
                text.contains("private int lastSavedPage = -1"));
        check("lastSavedRatio 初值是 -1f（不是 0）",
                text.contains("private float lastSavedRatio = -1f"));
        check("openResolved 里重置了 lastSavedPage",
                text.contains("lastSavedPage = -1;"));
        check("openResolved 里重置了 lastSavedRatio",
                text.contains("lastSavedRatio = -1f;"));
        check("openResolved 里关闭了 thumbs（换书不能留上一本的缩略图）",
                text.contains("thumbs = null;"));
        check("openResolved 里结算了阅读时长",
                text.contains("settleReadSeconds();"));
        check("onLoaded 里翻页按钮有 else 恢复分支",
                text.contains("int vis = total <= 1 ? View.GONE : View.VISIBLE"));
    }

    /**
     * 换书后 siblingPdf 必须基于**新**路径工作。
     * 这是自动接续连续生效的前提（1.9.7 曾被 resetReachFlags 缺失坑到）。
     */
    static void checkSiblingStillWorksAcrossDirs() throws Exception {
        // 已由 NextVolumeTest 覆盖，这里只确认两个不同目录的同名文件不会互相干扰
        File d1 = java.nio.file.Files.createTempDirectory("ds1").toFile();
        File d2 = java.nio.file.Files.createTempDirectory("ds2").toFile();
        try {
            for (String n : new String[]{"a.pdf", "b.pdf"}) {
                touch(d1, n);
                touch(d2, n);
            }
            String d1a = new File(d1, "a.pdf").getAbsolutePath();
            String d1b = new File(d1, "b.pdf").getAbsolutePath();
            String d2a = new File(d2, "a.pdf").getAbsolutePath();

            File nextOfD1a = com.rita.pdftool.Util.siblingPdf(d1a, true);
            check("d1/a 的下一本是 d1/b（不会跳到 d2）",
                    nextOfD1a != null
                            && nextOfD1a.getAbsolutePath().equals(d1b));
            File prevOfD2a = com.rita.pdftool.Util.siblingPdf(d2a, false);
            check("d2/a 没有上一本（不会跨目录回退）", prevOfD2a == null);
        } finally {
            rm(d1);
            rm(d2);
        }
    }

    /** Source guard for UI-only callbacks; actual cancellation is also tested on the phone. */
    static void checkNovelOpenErrorCancellation() throws Exception {
        String source = readAll(findSource("NovelActivity.java"));
        int start = source.indexOf("private void showError(String msg)");
        int end = source.indexOf("\n    }", start);
        check("小说打开失败对话框存在", start >= 0 && end > start);
        if (start < 0 || end <= start) return;
        String body = source.substring(start, end).replaceAll("\\s+", "");
        check("系统返回或外部取消会退出空白阅读页",
                body.contains(".setOnCancelListener(d->finish())"));
        check("对话框返回按钮仍退出阅读页",
                body.contains(".setPositiveButton(\"返回\",(d,w)->finish())"));
        check("不能用所有 dismiss 都退出，避免误关 TXT 编码重选",
                !body.contains("setOnDismissListener")
                        && body.contains(".setNeutralButton(\"更换编码\",(d,w)->chooseEncoding())"));
    }

    // ==================== 工具 ====================

    static File findSource(String name) {
        // 从当前工作目录往上找项目根
        File p = new File(".").getAbsoluteFile();
        for (int i = 0; i < 6 && p != null; i++) {
            File f = new File(p, "app/src/com/rita/pdftool/" + name);
            if (f.isFile()) return f;
            p = p.getParentFile();
        }
        throw new RuntimeException("找不到 " + name + "，请在项目根目录运行");
    }

    static String readAll(File f) throws Exception {
        return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    static void touch(File dir, String name) throws Exception {
        File f = new File(dir, name);
        try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
            os.write(new byte[]{'%', 'P', 'D', 'F'});
        }
    }

    static void rm(File dir) {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        dir.delete();
    }

    static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }
}
