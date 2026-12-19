package com.rita.pdftool;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * 缩略图有界 LIFO 队列与图片目录首图快路径单测。
 */
public final class ThumbQueueTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        // 1) LIFO 顺序：最新入队的先弹出
        ThumbQueue<String, Integer> q = new ThumbQueue<>(3);
        check("压入 a 不触发淘汰", q.pushFront("a", 1) == null);
        check("压入 b 不触发淘汰", q.pushFront("b", 2) == null);
        check("压入 c 不触发淘汰", q.pushFront("c", 3) == null);
        check("队列大小为 3", q.size() == 3);

        // 2) 去重 + 置顶：重新压入最老的 a 应移至队首并更新值，不触发淘汰
        check("重复压入 a 不淘汰", q.pushFront("a", 10) == null);
        check("队列大小仍为 3", q.size() == 3);
        ThumbQueue.Entry<String, Integer> e1 = q.popFront();
        check("队首为更新后的 a(10)", e1 != null && "a".equals(e1.key) && e1.value == 10);

        // 3) 超量淘汰队尾最老项（当前队列：c(3) -> b(2)）
        check("压入 d 不淘汰", q.pushFront("d", 4) == null);
        ThumbQueue.Entry<String, Integer> evicted = q.pushFront("e", 5);
        check("压入 e 淘汰队尾 b(2)", evicted != null && "b".equals(evicted.key) && evicted.value == 2);
        check("被淘汰项不再存在于队列", !q.contains("b"));

        // 4) bump 提升已有项到队首（当前：e -> d -> c）
        check("bump c 返回 true", q.bump("c"));
        check("bump 不存在的键返回 false", !q.bump("z"));
        ThumbQueue.Entry<String, Integer> e2 = q.popFront();
        check("bump 后队首是 c", e2 != null && "c".equals(e2.key));

        // 5) remove 与 drainAll（当前：e -> d）
        check("remove d 返回 4", Integer.valueOf(4).equals(q.remove("d")));
        check("压入 f 后 drainAll 保持 [f, e] 顺序", q.pushFront("f", 6) == null);
        List<ThumbQueue.Entry<String, Integer>> drained = q.drainAll();
        check("drainAll 长度为 2", drained.size() == 2);
        check("drainAll 顺序为 f -> e", "f".equals(drained.get(0).key) && "e".equals(drained.get(1).key));
        check("drainAll 后队列为空", q.isEmpty() && q.popFront() == null);

        // 6) ImageFolder.firstImage 与全量排序 list().get(0) 一致
        File dir = new File(System.getProperty("java.tmpdir", System.getProperty("java.io.tmpdir")),
                "thumb-first-img-" + System.nanoTime());
        dir.mkdirs();
        try {
            touch(new File(dir, "page10.jpg"));
            touch(new File(dir, "page2.jpg"));
            touch(new File(dir, "page1.png"));
            touch(new File(dir, ".hidden0.jpg"));
            touch(new File(dir, "000readme.txt"));
            File first = ImageFolder.firstImage(dir);
            List<File> all = ImageFolder.list(dir);
            check("firstImage 找到 page1.png", first != null && "page1.png".equals(first.getName()));
            check("firstImage 与 ImageFolder.list().get(0) 完全一致",
                    first != null && !all.isEmpty() && first.equals(all.get(0)));
        } finally {
            File[] kids = dir.listFiles();
            if (kids != null) for (File k : kids) k.delete();
            dir.delete();
        }

        // 7) ImageHeaderProbe（PNG / GIF / BMP / JPEG+EXIF 90° / WebP VP8L）
        byte[] png = {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0x03, 0x20, // width = 800
                0, 0, 0x04, (byte) 0xB0 // height = 1200
        };
        ImageHeaderProbe.Info pngInfo = ImageHeaderProbe.probe(new java.io.ByteArrayInputStream(png));
        check("ImageHeaderProbe 解析 PNG 800x1200",
                pngInfo != null && pngInfo.width == 800 && pngInfo.height == 1200 && pngInfo.orient == 0);

        byte[] gif = {'G', 'I', 'F', '8', '9', 'a', 0x40, 0x01, (byte) 0xF0, 0x00}; // 320x240
        ImageHeaderProbe.Info gifInfo = ImageHeaderProbe.probe(new java.io.ByteArrayInputStream(gif));
        check("ImageHeaderProbe 解析 GIF 320x240 且标为 GIF 动图",
                gifInfo != null && gifInfo.width == 320 && gifInfo.height == 240
                        && gifInfo.anim == ImageHeaderProbe.ANIM_GIF
                        && ImageHeaderProbe.isGif(gif)
                        && ImageHeaderProbe.detectAnimated(gif) == ImageHeaderProbe.ANIM_GIF
                        && "GIF".equals(ImageHeaderProbe.badgeText(gifInfo.anim)));

        // 动图 WebP（RIFF WEBP + VP8X animation bit 0x02 + ANIM chunk，640x480）
        byte[] animWebp = {
                'R', 'I', 'F', 'F', 36, 0, 0, 0, 'W', 'E', 'B', 'P',
                'V', 'P', '8', 'X', 10, 0, 0, 0,
                0x02, 0, 0, 0, // flags: Animation bit = 1
                (byte) 0x7F, 0x02, 0x00, // width - 1 = 639 -> 640
                (byte) 0xDF, 0x01, 0x00, // height - 1 = 479 -> 480
                'A', 'N', 'I', 'M', 6, 0, 0, 0,
                0, 0, 0, 0, 0, 0
        };
        ImageHeaderProbe.Info animWebpInfo = ImageHeaderProbe.probe(new java.io.ByteArrayInputStream(animWebp));
        check("ImageHeaderProbe 解析动图 WebP 640x480 并标为 ANIM_WEBP",
                animWebpInfo != null && animWebpInfo.width == 640 && animWebpInfo.height == 480
                        && animWebpInfo.anim == ImageHeaderProbe.ANIM_WEBP
                        && ImageHeaderProbe.isAnimatedWebp(animWebp)
                        && ImageHeaderProbe.isAnimated(animWebp)
                        && "WEBP".equals(ImageHeaderProbe.badgeText(animWebpInfo.anim)));

        // 静态扩展 WebP（VP8X 仅带 Alpha 位 0x10，无动画位 0x02）
        byte[] staticVp8xWebp = {
                'R', 'I', 'F', 'F', 22, 0, 0, 0, 'W', 'E', 'B', 'P',
                'V', 'P', '8', 'X', 10, 0, 0, 0,
                0x10, 0, 0, 0, // Alpha only, no Animation
                (byte) 0x8F, 0x01, 0x00, // 400
                (byte) 0x2B, 0x01, 0x00  // 300
        };
        ImageHeaderProbe.Info staticVp8xInfo = ImageHeaderProbe.probe(new java.io.ByteArrayInputStream(staticVp8xWebp));
        check("ImageHeaderProbe 识别静态 VP8X WebP 400x300 不误判为动图",
                staticVp8xInfo != null && staticVp8xInfo.width == 400 && staticVp8xInfo.height == 300
                        && staticVp8xInfo.anim == ImageHeaderProbe.ANIM_NONE
                        && !ImageHeaderProbe.isAnimatedWebp(staticVp8xWebp)
                        && !ImageHeaderProbe.isAnimated(staticVp8xWebp));

        // 静态无损 WebP（VP8L）与截断的伪造 VP8X（有 0x02 标志但无 ANIM/ANMF 块）
        byte[] staticVp8lWebp = {
                'R', 'I', 'F', 'F', 16, 0, 0, 0, 'W', 'E', 'B', 'P',
                'V', 'P', '8', 'L', 5, 0, 0, 0,
                0x2F, 0x63, 0x00, 0x19, 0x00
        };
        byte[] fakeAnimWebp = java.util.Arrays.copyOf(animWebp, 30);
        check("静态 VP8L 与无 ANIM/ANMF 块的截断 WebP 不判定为可播放动图",
                !ImageHeaderProbe.isAnimatedWebp(staticVp8lWebp)
                        && !ImageHeaderProbe.isAnimatedWebp(fakeAnimWebp));

        byte[] jpegExif90 = {
                (byte) 0xFF, (byte) 0xD8,
                // APP1 EXIF with little-endian TIFF, 1 entry: tag 0x0112 (Orientation) = 6 (90°)
                (byte) 0xFF, (byte) 0xE1, 0x00, 0x22,
                'E', 'x', 'i', 'f', 0x00, 0x00,
                'I', 'I', 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00,
                0x01, 0x00,
                0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00,
                // SOF0: raw 1000x600 -> rotated 90° => visual 600x1000
                (byte) 0xFF, (byte) 0xC0, 0x00, 0x0B, 0x08,
                0x02, 0x58, // height 600
                0x03, (byte) 0xE8, // width 1000
                0x03, 0x01, 0x11, 0x00
        };
        ImageHeaderProbe.Info jpgInfo = ImageHeaderProbe.probe(new java.io.ByteArrayInputStream(jpegExif90));
        check("ImageHeaderProbe 解析 JPEG+EXIF90° 并交换宽高为 600x1000",
                jpgInfo != null && jpgInfo.width == 600 && jpgInfo.height == 1000 && jpgInfo.orient == 6);

        // 8) FileStatCache 预热、命中与失效
        File tmpFile = File.createTempFile("stat-cache-", ".pdf");
        try {
            try (FileOutputStream out = new FileOutputStream(tmpFile)) { out.write(new byte[123]); }
            FileStatCache.clear();
            FileStatCache.Stat s1 = FileStatCache.of(tmpFile);
            check("FileStatCache 读取大小 123", s1.exists && s1.isFile && s1.length == 123);
            tmpFile.delete();
            FileStatCache.invalidate(tmpFile.getAbsolutePath());
            FileStatCache.Stat s2 = FileStatCache.of(tmpFile);
            check("FileStatCache invalidate 后识别已删除", !s2.exists && !s2.isFile);
        } finally {
            tmpFile.delete();
            FileStatCache.clear();
        }

        FileStatCache.Stat copied = new FileStatCache.Stat(true, true, false, 123, 100, 300, 400);
        check("保留旧修改时间的副本仍能标新", copied.changedAfter(200));
        check("基线前已有的文件不标新", !copied.changedAfter(350));

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    private static void touch(File f) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(1);
        }
    }
}
