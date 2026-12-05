package com.rita.pdftool;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * 有界去重 LIFO 任务队列（纯 Java，无 Android 依赖，可在 PC 侧直接单测）。
 *
 * <p>用于缩略图加载（磁盘解码、渲染、延迟队列与视频缩略图）：
 * <ul>
 *   <li><b>LIFO 优先</b>：最近进入视口的新请求排在队首，快速滑动后当前屏立刻出图；</li>
 *   <li><b>按 key 去重 + 置顶</b>：同一路径重复请求直接提到队首，不重复排队；</li>
 *   <li><b>有界淘汰</b>：超出容量时从队尾丢弃最老的离屏任务并返回被淘汰项，
 *       方便调用方同步清理 waiting 表，避免回调悬空。</li>
 * </ul>
 *
 * <p>本类不加锁，由调用方在外部锁内统一协调队列与 waiting 表。
 */
public final class ThumbQueue<K, V> {

    public static final class Entry<K, V> {
        public final K key;
        public final V value;

        Entry(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    private static final class Node<K, V> {
        final K key;
        V value;
        Node<K, V> prev;
        Node<K, V> next;

        Node(K key, V value) {
            this.key = key;
            this.value = value;
        }
    }

    private final int maxSize;
    private final HashMap<K, Node<K, V>> byKey;
    private Node<K, V> head;
    private Node<K, V> tail;

    public ThumbQueue(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize must be > 0");
        this.maxSize = maxSize;
        this.byKey = new HashMap<>(maxSize * 2);
    }

    /**
     * 压入队首（LIFO）。若 key 已存在则更新值并提到队首；
     * 若超出容量则淘汰队尾最老项并返回，否则返回 null。
     */
    public Entry<K, V> pushFront(K key, V value) {
        Node<K, V> existing = byKey.get(key);
        if (existing != null) {
            existing.value = value;
            moveToHead(existing);
            return null;
        }
        Node<K, V> node = new Node<>(key, value);
        linkHead(node);
        byKey.put(key, node);
        if (byKey.size() > maxSize) {
            Node<K, V> old = tail;
            unlink(old);
            byKey.remove(old.key);
            return new Entry<>(old.key, old.value);
        }
        return null;
    }

    /** 若 key 已在队列中，将其提到队首；返回是否命中。 */
    public boolean bump(K key) {
        Node<K, V> node = byKey.get(key);
        if (node == null) return false;
        moveToHead(node);
        return true;
    }

    /** 弹出队首（最新请求）；队列为空返回 null。 */
    public Entry<K, V> popFront() {
        Node<K, V> first = head;
        if (first == null) return null;
        unlink(first);
        byKey.remove(first.key);
        return new Entry<>(first.key, first.value);
    }

    /** 按 key 摘除一项；不存在返回 null。 */
    public V remove(K key) {
        Node<K, V> node = byKey.remove(key);
        if (node == null) return null;
        unlink(node);
        return node.value;
    }

    /** 从队首到队尾取出全部条目并清空队列。 */
    public List<Entry<K, V>> drainAll() {
        List<Entry<K, V>> out = new ArrayList<>(byKey.size());
        Node<K, V> cur = head;
        while (cur != null) {
            out.add(new Entry<>(cur.key, cur.value));
            cur = cur.next;
        }
        head = tail = null;
        byKey.clear();
        return out;
    }

    public boolean contains(K key) {
        return byKey.containsKey(key);
    }

    public boolean isEmpty() {
        return byKey.isEmpty();
    }

    public int size() {
        return byKey.size();
    }

    private void linkHead(Node<K, V> node) {
        node.prev = null;
        node.next = head;
        if (head != null) head.prev = node;
        else tail = node;
        head = node;
    }

    private void unlink(Node<K, V> node) {
        Node<K, V> p = node.prev;
        Node<K, V> n = node.next;
        if (p != null) p.next = n;
        else head = n;
        if (n != null) n.prev = p;
        else tail = p;
        node.prev = null;
        node.next = null;
    }

    private void moveToHead(Node<K, V> node) {
        if (node == head) return;
        unlink(node);
        linkHead(node);
    }
}
