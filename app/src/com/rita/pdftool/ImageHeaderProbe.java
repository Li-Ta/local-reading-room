package com.rita.pdftool;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 纯 Java 轻量图片头解析器（PNG / JPEG+EXIF / WebP / GIF / BMP），零 Android 依赖。
 *
 * <p>单次流式扫描前几 KB 即可拿到像素宽高与 EXIF 方向，
 * 避免 {@code ComicIndex} 建索引时为每张图分配大缓冲、二次打开或调用 JNI {@code BitmapFactory}/{@code ExifInterface}。
 * 遇到不常见编码时返回 {@code null}，由调用方安全回退 {@code BitmapFactory}。
 */
public final class ImageHeaderProbe {

    public static final byte ANIM_NONE = 0;
    public static final byte ANIM_GIF = 1;
    public static final byte ANIM_WEBP = 2;

    public static final class Info {
        /** 已按 EXIF 90°/270° 交换后的视觉宽、高 */
        public final int width;
        public final int height;
        /** 0=正常 3=180° 6=90° 8=270° */
        public final byte orient;
        /** 0=静态 1=GIF 2=动图 WebP */
        public final byte anim;

        Info(int width, int height, byte orient) {
            this(width, height, orient, ANIM_NONE);
        }

        Info(int width, int height, byte orient, byte anim) {
            this.width = width;
            this.height = height;
            this.orient = orient;
            this.anim = anim;
        }
    }

    /** 动图角标文案；静态图返回 null。 */
    public static String badgeText(byte anim) {
        if (anim == ANIM_GIF) return "GIF";
        if (anim == ANIM_WEBP) return "WEBP";
        return null;
    }

    public static boolean isGif(byte[] data) {
        return data != null && data.length >= 10 && data[0] == 'G' && data[1] == 'I' && data[2] == 'F'
                && data[3] == '8' && (data[4] == '7' || data[4] == '9') && data[5] == 'a';
    }

    /**
     * 精确判定完整字节是否为动图 WebP（RIFF WEBP + VP8X 动画标志位 + 合法 ANIM/ANMF 块）。
     * 静态 WebP（VP8 / VP8L / 未置动画位的 VP8X）一律返回 false。
     */
    public static boolean isAnimatedWebp(byte[] data) {
        if (data == null || data.length < 30) return false;
        if (data[0] != 'R' || data[1] != 'I' || data[2] != 'F' || data[3] != 'F'
                || data[8] != 'W' || data[9] != 'E' || data[10] != 'B' || data[11] != 'P') {
            return false;
        }
        if (data[12] != 'V' || data[13] != 'P' || data[14] != '8' || data[15] != 'X') {
            return false;
        }
        long vp8xSize = le32(data, 16) & 0xFFFFFFFFL;
        if (vp8xSize < 10 || 20L + vp8xSize > data.length) return false;
        if ((data[20] & 0x02) == 0) return false;
        long pos = 20L + ((vp8xSize + 1L) & ~1L);
        for (int chunks = 0; chunks < 32 && pos + 8L <= data.length; chunks++) {
            int o = (int) pos;
            long size = le32(data, o + 4) & 0xFFFFFFFFL;
            long next = pos + 8L + ((size + 1L) & ~1L);
            if (next < pos || pos + 8L + size > data.length) return false;
            if (data[o] == 'A' && data[o + 1] == 'N' && data[o + 2] == 'I' && data[o + 3] == 'M' && size >= 6) {
                return true;
            }
            if (data[o] == 'A' && data[o + 1] == 'N' && data[o + 2] == 'M' && data[o + 3] == 'F' && size >= 16) {
                return true;
            }
            pos = next;
        }
        return false;
    }

    public static byte detectAnimated(byte[] data) {
        if (isGif(data)) return ANIM_GIF;
        if (isAnimatedWebp(data)) return ANIM_WEBP;
        return ANIM_NONE;
    }

    public static boolean isAnimated(byte[] data) {
        return detectAnimated(data) != ANIM_NONE;
    }

    private static final int MAX_JPEG_SCAN_BYTES = 256 * 1024;

    private ImageHeaderProbe() { }

    public static Info probe(File file) {
        if (file == null || !file.isFile() || file.length() < 10) return null;
        try (InputStream in = new FileInputStream(file)) {
            return probe(in);
        } catch (IOException ignored) {
            return null;
        }
    }

    public static Info probe(InputStream in) {
        if (in == null) return null;
        try {
            byte[] head = new byte[12];
            int got = readFullyUpTo(in, head, 0, 12);
            if (got < 10) return null;

            // PNG: 89 50 4E 47 0D 0A 1A 0A
            if (head[0] == (byte) 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                    && head[4] == 0x0D && head[5] == 0x0A && head[6] == 0x1A && head[7] == 0x0A) {
                byte[] rest = new byte[12];
                if (readFullyUpTo(in, rest, 0, 12) < 12) return null;
                int w = be32(rest, 4);
                int h = be32(rest, 8);
                return (w > 0 && h > 0) ? new Info(w, h, (byte) 0) : null;
            }

            // GIF: GIF87a / GIF89a
            if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F'
                    && head[3] == '8' && (head[4] == '7' || head[4] == '9') && head[5] == 'a') {
                int w = le16(head, 6);
                int h = le16(head, 8);
                return (w > 0 && h > 0) ? new Info(w, h, (byte) 0, ANIM_GIF) : null;
            }

            // BMP: BM
            if (head[0] == 'B' && head[1] == 'M') {
                byte[] rest = new byte[14];
                if (readFullyUpTo(in, rest, 0, 14) < 14) return null;
                int w = le32(rest, 6);
                int h = Math.abs(le32(rest, 10));
                return (w > 0 && h > 0) ? new Info(w, h, (byte) 0) : null;
            }

            // WebP: RIFF .... WEBP
            if (got >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
                return probeWebp(in);
            }

            // JPEG: FF D8
            if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) {
                return probeJpeg(head, got, in);
            }
        } catch (IOException ignored) { }
        return null;
    }

    private static Info probeWebp(InputStream in) throws IOException {
        byte[] chunk = new byte[18];
        int got = readFullyUpTo(in, chunk, 0, 18);
        if (got < 14) return null;
        // VP8X (extended): chunkSize(4)+flags(1)+reserved(3)+width-1(3)+height-1(3)
        if (chunk[0] == 'V' && chunk[1] == 'P' && chunk[2] == '8' && chunk[3] == 'X' && got >= 18) {
            long chunkSize = le32(chunk, 4) & 0xFFFFFFFFL;
            if (chunkSize < 10) return null;
            byte anim = (chunk[8] & 0x02) != 0 ? ANIM_WEBP : ANIM_NONE;
            int w = 1 + ((chunk[12] & 0xFF) | ((chunk[13] & 0xFF) << 8) | ((chunk[14] & 0xFF) << 16));
            int h = 1 + ((chunk[15] & 0xFF) | ((chunk[16] & 0xFF) << 8) | ((chunk[17] & 0xFF) << 16));
            return (w > 0 && h > 0) ? new Info(w, h, (byte) 0, anim) : null;
        }
        // VP8L (lossless): signature 0x2F at byte 8, then 14-bit w-1, 14-bit h-1
        if (chunk[0] == 'V' && chunk[1] == 'P' && chunk[2] == '8' && chunk[3] == 'L'
                && (chunk[8] & 0xFF) == 0x2F && got >= 13) {
            int b0 = chunk[9] & 0xFF;
            int b1 = chunk[10] & 0xFF;
            int b2 = chunk[11] & 0xFF;
            int b3 = chunk[12] & 0xFF;
            int w = 1 + (b0 | ((b1 & 0x3F) << 8));
            int h = 1 + (((b1 >>> 6) | (b2 << 2) | ((b3 & 0x0F) << 10)));
            return (w > 0 && h > 0) ? new Info(w, h, (byte) 0) : null;
        }
        // VP8 (lossy): start code 9D 01 2A at bytes 11..13, then 14-bit w, 14-bit h
        if (chunk[0] == 'V' && chunk[1] == 'P' && chunk[2] == '8' && chunk[3] == ' '
                && got >= 18 && (chunk[11] & 0xFF) == 0x9D && (chunk[12] & 0xFF) == 0x01
                && (chunk[13] & 0xFF) == 0x2A) {
            int w = le16(chunk, 14) & 0x3FFF;
            int h = le16(chunk, 16) & 0x3FFF;
            return (w > 0 && h > 0) ? new Info(w, h, (byte) 0) : null;
        }
        return null;
    }

    private static Info probeJpeg(byte[] prefix, int prefixLen, InputStream in) throws IOException {
        ByteCursor cur = new ByteCursor(prefix, 2, prefixLen, in, MAX_JPEG_SCAN_BYTES);
        byte orient = 0;
        boolean exifSeen = false;
        while (true) {
            int b = cur.readByte();
            if (b < 0) return null;
            if (b != 0xFF) continue;
            int marker;
            do {
                marker = cur.readByte();
                if (marker < 0) return null;
            } while (marker == 0xFF);

            if (marker == 0xD9 || marker == 0xDA) return null; // EOI / SOS 之前还没见到 SOF
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) continue; // 无长度段

            int segLen = cur.readU16BE();
            if (segLen < 2) return null;
            int payloadLen = segLen - 2;

            if (isSofMarker(marker)) {
                if (payloadLen < 5) return null;
                cur.skip(1); // precision
                int h = cur.readU16BE();
                int w = cur.readU16BE();
                if (w <= 0 || h <= 0) return null;
                if (orient == 6 || orient == 8) {
                    int t = w; w = h; h = t;
                }
                return new Info(w, h, orient);
            } else if (marker == 0xE1 && !exifSeen && payloadLen >= 14 && payloadLen <= 65536) {
                byte[] app1 = new byte[payloadLen];
                if (!cur.readExact(app1)) return null;
                if (app1[0] == 'E' && app1[1] == 'x' && app1[2] == 'i' && app1[3] == 'f'
                        && app1[4] == 0 && app1[5] == 0) {
                    exifSeen = true;
                    orient = parseTiffOrientation(app1, 6, payloadLen - 6);
                }
            } else {
                if (!cur.skip(payloadLen)) return null;
            }
        }
    }

    private static boolean isSofMarker(int m) {
        return (m >= 0xC0 && m <= 0xC3)
                || (m >= 0xC5 && m <= 0xC7)
                || (m >= 0xC9 && m <= 0xCB)
                || (m >= 0xCD && m <= 0xCF);
    }

    private static byte parseTiffOrientation(byte[] buf, int off, int len) {
        if (len < 8) return 0;
        boolean le;
        if (buf[off] == 'I' && buf[off + 1] == 'I') le = true;
        else if (buf[off] == 'M' && buf[off + 1] == 'M') le = false;
        else return 0;
        int magic = read16(buf, off + 2, le);
        if (magic != 42) return 0;
        int ifdOffset = read32(buf, off + 4, le);
        if (ifdOffset < 8 || ifdOffset > len - 2) return 0;
        int pos = off + ifdOffset;
        int entries = read16(buf, pos, le);
        pos += 2;
        int end = off + len;
        for (int i = 0; i < entries && pos + 12 <= end; i++, pos += 12) {
            int tag = read16(buf, pos, le);
            if (tag == 0x0112) {
                int val = read16(buf, pos + 8, le);
                if (val == 3) return 3;
                if (val == 6) return 6;
                if (val == 8) return 8;
                return 0;
            }
        }
        return 0;
    }

    private static final class ByteCursor {
        private final byte[] prefix;
        private int pPos;
        private final int pEnd;
        private final InputStream in;
        private final byte[] buf = new byte[4096];
        private int bPos;
        private int bEnd;
        private int remaining;

        ByteCursor(byte[] prefix, int start, int end, InputStream in, int budget) {
            this.prefix = prefix;
            this.pPos = start;
            this.pEnd = end;
            this.in = in;
            this.remaining = budget;
        }

        int readByte() throws IOException {
            if (pPos < pEnd) return prefix[pPos++] & 0xFF;
            if (bPos < bEnd) return buf[bPos++] & 0xFF;
            if (remaining <= 0) return -1;
            int toRead = Math.min(buf.length, remaining);
            int n = in.read(buf, 0, toRead);
            if (n <= 0) return -1;
            remaining -= n;
            bPos = 0;
            bEnd = n;
            return buf[bPos++] & 0xFF;
        }

        int readU16BE() throws IOException {
            int hi = readByte();
            int lo = readByte();
            if (hi < 0 || lo < 0) throw new EOFException();
            return (hi << 8) | lo;
        }

        boolean readExact(byte[] out) throws IOException {
            int off = 0;
            int need = out.length;
            while (need > 0) {
                if (pPos < pEnd) {
                    int take = Math.min(need, pEnd - pPos);
                    System.arraycopy(prefix, pPos, out, off, take);
                    pPos += take; off += take; need -= take;
                } else if (bPos < bEnd) {
                    int take = Math.min(need, bEnd - bPos);
                    System.arraycopy(buf, bPos, out, off, take);
                    bPos += take; off += take; need -= take;
                } else {
                    if (remaining <= 0) return false;
                    int toRead = Math.min(need, remaining);
                    int n = in.read(out, off, toRead);
                    if (n <= 0) return false;
                    remaining -= n; off += n; need -= n;
                }
            }
            return true;
        }

        boolean skip(int count) throws IOException {
            int need = count;
            while (need > 0) {
                if (pPos < pEnd) {
                    int take = Math.min(need, pEnd - pPos);
                    pPos += take; need -= take;
                } else if (bPos < bEnd) {
                    int take = Math.min(need, bEnd - bPos);
                    bPos += take; need -= take;
                } else {
                    if (remaining <= 0) return false;
                    int toRead = Math.min(Math.min(buf.length, need), remaining);
                    int n = in.read(buf, 0, toRead);
                    if (n <= 0) return false;
                    remaining -= n; need -= n;
                }
            }
            return true;
        }
    }

    private static int readFullyUpTo(InputStream in, byte[] dst, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(dst, off + total, len - total);
            if (n <= 0) break;
            total += n;
        }
        return total;
    }

    private static int read16(byte[] b, int o, boolean le) {
        return le ? le16(b, o) : (((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF));
    }

    private static int read32(byte[] b, int o, boolean le) {
        return le ? le32(b, o) : be32(b, o);
    }

    private static int le16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8)
                | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static int be32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16)
                | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }
}
