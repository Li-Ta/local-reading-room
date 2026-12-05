#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成带真实 PDF 大纲（书签/目录）的测试文件（1.14.10 / M6 验证用）。

为什么单独写一个：`make_test_pdfs.py` 产出的是「只有页面」的最小 PDF，
没有大纲，没法验证目录跳转。这里按 PDF 规范 §12.3.3 手写
`/Outlines` + `/First` + `/Next` + 嵌套 `/First` 结构，
并覆盖三种目标写法：

  1. `/Dest [12 0 R /XYZ 0 842 0]`   —— 显式目标数组（最常见）
  2. `/A << /D [12 0 R /Fit] >>`     —— 动作型（很多生成器用这个）
  3. UTF-16BE + BOM 的中文标题       —— 验证 decode_pdf_text

用法:
    python tools/make_outline_pdf.py <输出路径>
"""

import os
import sys
import zlib


def utf16be_bom(text):
    """PDF 里中文标题的标准写法：FE FF + UTF-16BE"""
    return b"\xfe\xff" + text.encode("utf-16-be")


def build(path, pages=12):
    # 对象号规划：
    #   1 Catalog, 2 Pages, 3 Outlines,
    #   10..(10+2*pages-1) 页面与内容流
    #   300.. 大纲节点
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}

    def put(num, body):
        offsets[num] = len(out)
        out.extend(b"%d 0 obj\n" % num)
        out.extend(body if isinstance(body, bytes) else body.encode("latin-1"))
        out.extend(b"\nendobj\n")

    page_ids = []
    for i in range(pages):
        pid = 10 + i * 2
        cid = pid + 1
        page_ids.append(pid)
        content = ("BT /F1 20 Tf 72 720 Td (Chapter page %d) Tj ET" % (i + 1)).encode("latin-1")
        comp = zlib.compress(content)
        put(pid, ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                  "/Contents %d 0 R >>" % cid).encode("latin-1"))
        put(cid, b"<< /Length %d /Filter /FlateDecode >>\nstream\n" % len(comp)
            + comp + b"\nendstream")

    kids = " ".join("%d 0 R" % p for p in page_ids)
    put(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 3 0 R >>")
    put(2, "<< /Type /Pages /Count %d /Kids [%s] >>" % (pages, kids))

    # ---- 大纲树 ----
    #  300 第一章           -> 第 1 页（显式数组）
    #  301   1.1 小节        -> 第 3 页（动作型）
    #  302   1.2 小节        -> 第 5 页（显式数组）
    #  303 第二章（中文UTF16） -> 第 7 页（动作型）
    #  304   2.1 小节        -> 无目标（验证 -1 显示）
    #  305 第三章           -> 第 12 页
    p = page_ids

    def dest_array(page_idx):
        return "[%d 0 R /XYZ 0 842 0]" % p[page_idx]

    def action(page_idx):
        return "<< /S /GoTo /D [%d 0 R /Fit] >>" % p[page_idx]

    n300 = ("<< /Title (Chapter 1) /Parent 3 0 R /First 301 0 R /Last 302 0 R "
            "/Next 303 0 R /Dest %s >>" % dest_array(0))
    n301 = ("<< /Title (1.1 Section) /Parent 300 0 R /Next 302 0 R /A %s >>"
            % action(2))
    n302 = ("<< /Title (1.2 Section) /Parent 300 0 R /Prev 301 0 R /Dest %s >>"
            % dest_array(4))
    # 中文标题：UTF-16BE + BOM，PDF 里用十六进制串写
    cn_title = utf16be_bom("第二章 中文标题").hex().upper()
    n303 = ("<< /Title <%s> /Parent 3 0 R /First 304 0 R /Last 304 0 R "
            "/Prev 300 0 R /Next 305 0 R /A %s >>" % (cn_title, action(6)))
    n304 = ("<< /Title (2.1 Section no-dest) /Parent 303 0 R >>")
    n305 = ("<< /Title (Chapter 3) /Parent 3 0 R /Prev 303 0 R /Dest %s >>"
            % dest_array(11))

    put(300, n300)
    put(301, n301)
    put(302, n302)
    put(303, n303)
    put(304, n304)
    put(305, n305)
    put(3, "<< /Type /Outlines /First 300 0 R /Last 305 0 R /Count 6 >>")

    total = max(offsets.keys()) + 1
    # xref 必须覆盖 0..total-1；缺号的条目写成 free
    xref_at = len(out)
    out.extend(b"xref\n0 %d\n" % total)
    out.extend(b"0000000000 65535 f \n")
    for n in range(1, total):
        off = offsets.get(n, 0)
        if off == 0:
            out.extend(b"0000000000 65535 f \n")
        else:
            out.extend(b"%010d 00000 n \n" % off)
    out.extend(b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"
               % (total, xref_at))

    with open(path, "wb") as f:
        f.write(bytes(out))
    return len(out)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "outline.pdf"
    n = build(out)
    print("%s  %d 字节（12 页，6 条大纲：3 层嵌套 / 中文标题 / 无目标条目）" % (out, n))


if __name__ == "__main__":
    main()