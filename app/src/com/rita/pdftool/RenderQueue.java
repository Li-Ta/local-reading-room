package com.rita.pdftool;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 渲染任务队列（1.14.11 / L3 从 {@code PdfView} 里抽出来的纯类）。
 *
 * <h3>为什么要抽</h3>
 * 这段逻辑原来是 {@code PdfView} 的内部类 + 两个字段，而它**最容易出错**：
 * 「滑快了加载不过来」当年就是这里算错距离造成的。可它依赖 Android 跑不起来，
 * 所以测试只能在 {@code RenderQueueTest} 里**照抄一份**同构实现来验语义——
 * 那等于「测的是复制品，生产代码改了测试不会红」，给人虚假安全感。
 *
 * <p>抽成独立类后：生产代码与测试**共用同一份实现**，改坏立刻红。
 * 这个类刻意只依赖 {@code java.util}，不 import 任何 android.*，
 * 所以能在普通 JVM 上直接跑（这也是它能被测的前提）。
 *
 * <h3>语义要点（都是踩过坑的）</h3>
 * <ul>
 *   <li><b>按距当前页的距离排序</b>，不是 FIFO。用户正看的那页必须排第一；</li>
 *   <li><b>已在队列的页要重排</b>：{@code PriorityQueue} 不会因为字段变化自动
 *       重新定位元素，所以更新 {@code dist} 后必须 remove + add；</li>
 *   <li><b>超距任务要丢弃</b>：快速滑动后队列里会积满「当初离得近、现在滑远了」
 *       的页，它们占着队首 —— 这是「要等一下才加载出来」的直接原因；</li>
 *   <li><b>代际校验</b>：翻页/跳页后旧任务作废，靠 {@code gen} 判断。</li>
 * </ul>
 *
 * <p>⚠️ 本类**不加锁**：调用方（PdfView）自己用 {@code taskLock} 保护。
 * 把锁留在外面是有意的——队列操作常和「清理待渲集合 / 唤醒渲染线程」
 * 组合在同一个临界区里，锁在这里会导致反复进出。
 */
public final class RenderQueue {

    /** 一个待渲染的页任务（public 以便 PC 侧测试直接构造/断言） */
    public static final class Job implements Comparable<Job> {
        public final int page;
        public final int gen;
        public final long seq;
        public int dist;

        public Job(int page, int gen, int dist, long seq) {
            this.page = page;
            this.gen = gen;
            this.dist = dist;
            this.seq = seq;
        }

        @Override public int compareTo(Job o) {
            if (dist != o.dist) return Integer.compare(dist, o.dist);
            // 同距离按先来后到：保证排序稳定，位图落地的顺序可预期
            return Long.compare(seq, o.seq);
        }
    }

    private final PriorityQueue<Job> queue = new PriorityQueue<>();
    private final HashMap<Integer, Job> byPage = new HashMap<>();
    /** 入队序号，用于同距离时的稳定排序 */
    private long seq = 0;

    /**
     * 入队（或更新已在队列里的那一页）。
     *
     * @param page 页索引
     * @param gen  渲染代际
     * @param dist 与当前页的距离（0 = 当前页）
     * @return true = 新增了一个任务；false = 只是更新了已有任务的位置
     */
    public boolean offer(int page, int gen, int dist) {
        Job old = byPage.get(page);
        if (old != null) {
            // ⚠️ PriorityQueue 不会因为字段变化自动重排，必须 remove + add。
            // 少了这一步，拖进度条时停下的那一页虽然标成 priority，
            // 却仍留在队尾 —— 表现是「拖完黑屏、要等一会」。
            queue.remove(old);
            old.dist = Math.min(old.dist, dist);
            queue.add(old);
            return false;
        }
        Job job = new Job(page, gen, dist, seq++);
        queue.add(job);
        byPage.put(page, job);
        return true;
    }

    /** 看一眼队首（不取出）；空队列返回 null。测试与调试用 */
    public Job peek() {
        return queue.peek();
    }

    /** 取队首（最该渲的那页）；空队列返回 null */
    public Job poll() {
        Job j = queue.poll();
        if (j != null) byPage.remove(j.page);
        return j;
    }

    /**
     * 按新的当前页重算距离，并丢掉超出 radius 的任务。
     *
     * <p>「丢掉」不是遗漏：{@code onDraw} 每帧都会重新预取可见页，
     * 真正需要的页自己会回来。
     *
     * @return 丢掉的任务数
     */
    public int reprioritize(int currentPage, int radius) {
        if (queue.isEmpty()) return 0;
        List<Job> keep = new ArrayList<>(queue.size());
        int dropped = 0;
        for (Job j : queue) {
            int d = Math.abs(j.page - currentPage);
            if (d > radius) {
                byPage.remove(j.page);
                dropped++;
                continue;
            }
            j.dist = d;
            keep.add(j);
        }
        queue.clear();
        queue.addAll(keep);
        return dropped;
    }

    public boolean isEmpty() { return queue.isEmpty(); }

    public int size() { return queue.size(); }

    public boolean contains(int page) { return byPage.containsKey(page); }

    public void clear() {
        queue.clear();
        byPage.clear();
    }
}