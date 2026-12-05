package com.rita.pdftool;

/**
 * 「再滑一次接下一本」的两段式确认（1.14.16 从 {@code PdfActivity} 里抽出的纯类）。
 *
 * <h3>为什么要有它</h3>
 *
 * <p>1.14.15 之前是「末页再越界一次就换书」，实测被手指惯性带跑过两次；
 * 于是改成「第一次只提示、第二次才真换」。但这条规则原来是
 * 两个字段（{@code lastReachEndMs} / {@code lastReachEndPath}）加一句比较，
 * 藏在 {@code PdfActivity} 的匿名 {@code Listener} 里，**没有任何测试**——
 * 而它恰好是「同一目标 + 时间窗」的组合判据，边界最容易写错，也确实写错了
 * （见 CHANGELOG 1.14.16：{@code PdfView} 的 1.8 秒去重复位把第二次越界
 * 吞掉了，用户按提示再滑一次毫无反应）。
 *
 * <p>抽成纯类的第二个理由：这类「浮在界面里的状态机」在 Android 上跑不了单测，
 * 只能在真机上凭手感试；纯类可以在 PC 上把边界全部钉死（{@code tools/next_volume_test}）。
 *
 * <h3>判据</h3>
 *
 * <ul>
 *   <li>第一次越界 → {@code false}（调用方给提示，不换书）；</li>
 *   <li>同一目标、距上一次不超过 {@code windowMs} 的第二次越界 → {@code true}；</li>
 *   <li>目标变了（下一本不同）→ 重新计数，永远先提示；</li>
 *   <li>确认成功后立刻重新计数 —— 否则连滑三次会连换两本。</li>
 * </ul>
 *
 * <p>⚠️ 本类**不加锁、也不读系统时间**：时间由调用方传进来
 * （{@code SystemClock.uptimeMillis()}，单调时钟），测试可以任意拨表。
 */
public final class ReachEndGate {

    /** 两次越界之间允许的最大间隔（毫秒） */
    private final long windowMs;

    /** 上一次越界的目标；null = 没有待确认的越界 */
    private String lastPath;
    /** 上一次越界的时间（调用方传入的单调时钟） */
    private long lastMs;
    /** 是否记着一次未确认的越界 */
    private boolean armed;

    public ReachEndGate(long windowMs) {
        this.windowMs = Math.max(0L, windowMs);
    }

    /**
     * 记一次越界，并判断是否该真的换书。
     *
     * @param path  这次要接的下一本（绝对路径；{@code null} 视为「没有下一本」）
     * @param nowMs 单调时钟（{@link android.os.SystemClock#uptimeMillis()}）
     * @return true = 这次是确认过的第二次，调用方可以换书
     */
    public boolean accept(String path, long nowMs) {
        if (path == null) {
            disarm();
            return false;
        }
        // 时钟倒流（理论上 uptimeMillis 不会）一律当作「没确认」，
        // 宁可多问一次，也别在异常状态下无声换书。
        long dt = nowMs - lastMs;
        if (armed && path.equals(lastPath) && dt >= 0 && dt <= windowMs) {
            disarm();
            return true;
        }
        armed = true;
        lastPath = path;
        lastMs = nowMs;
        return false;
    }

    /** 忘掉上一次越界（换书成功、退出阅读器、打开另一本文档时调） */
    public void disarm() {
        armed = false;
        lastPath = null;
        lastMs = 0L;
    }
}
