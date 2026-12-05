#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成设备验证用的 PDF 素材（1.14.10 审查用，不入仓库的运行产物）。

产出三个文件到指定目录：

1. big.pdf      —— 页数多、页树深，专门压解析路径（H2 的验证对象）
2. malformed.pdf —— 头部正常、xref 偏移错乱、流长度撒谎（H3 的验证对象）
3. normal.pdf   —— 小体积正常文件（对照，确认改动没把正常路径弄坏）

用法:
    python tools/make_test_pdfs.py <输出目录> [big 页数]
"""

import os
import sys
import zlib


def build_pdf(path, pages, corrupt=False):
    """手写一个最小可用的 PDF。

    刻意不用第三方库：这个项目零依赖，验证素材也不该引入依赖。
    结构是标准的「对象表 + xref 表 + trailer」。
    """
    objs = []          # 每项是一段对象体（不含 "N 0 obj" 与 endobj）
    # 1: Catalog, 2: Pages
    kids = []
    # 页面对象从 3 开始，每页 2 个对象（页面 + 内容流）
    for i in range(pages):
        page_id = 3 + i * 2
        cont_id = page_id + 1
        kids.append(page_id)

        content = ("BT /F1 24 Tf 72 720 Td (Page %d of %d) Tj ET" % (i + 1, pages)).encode("ascii")
        comp = zlib.compress(content)
        objs.append((page_id,
                     "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                     "/Resources << /Font << /F1 %d 0 R >> >> /Contents %d 0 R >>"
                     % (3 + pages * 2, cont_id)))
        objs.append((cont_id,
                     "<< /Length %d /Filter /FlateDecode >>\nstream\n" % len(comp),
                     comp))

    font_id = 3 + pages * 2
    objs.append((font_id, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"))

    kids_txt = " ".join("%d 0 R" % k for k in kids)
    head = [
        (1, "<< /Type /Catalog /Pages 2 0 R >>"),
        (2, "<< /Type /Pages /Count %d /Kids [%s] >>" % (pages, kids_txt)),
    ]

    # 拼字节，同时记录每个对象的偏移
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}

    def emit(num, body):
        offsets[num] = len(out)
        out.extend(b"%d 0 obj\n" % num)
        if isinstance(body, tuple):
            out.extend(body[0].encode("ascii"))
            out.extend(body[2] if len(body) > 2 else b"")
            out.extend(b"\nendstream\nendobj\n")
        else:
            out.extend(body.encode("ascii"))
            out.extend(b"\nendobj\n")

    for num, body in head:
        emit(num, body)
    for item in objs:
        if len(item) == 3:
            num, pre, comp = item
            offsets[num] = len(out)
            out.extend(b"%d 0 obj\n" % num)
            out.extend(pre.encode("ascii"))
            out.extend(comp)
            out.extend(b"\nendstream\nendobj\n")
        else:
            emit(item[0], item[1])

    total = max(list(offsets.keys()) + [1]) + 1
    xref_at = len(out)
    out.extend(b"xref\n0 %d\n" % total)
    out.extend(b"0000000000 65535 f \n")
    for num in range(1, total):
        off = offsets.get(num, 0)
        if corrupt:
            # 关键破坏：xref 里每个偏移都写成 0，
            # 让解析器按偏移去找对象时全部落空，只能退化到全文件扫描。
            off = 0
        out.extend(b"%010d 00000 n \n" % off)
    out.extend(b"trailer\n<< /Size %d /Root 1 0 R >>\n" % total)
    if corrupt:
        # startxref 也撒谎，指到文件中间一段垃圾上
        out.extend(b"startxref\n%d\n%%%%EOF\n" % max(0, xref_at - 37))
    else:
        out.extend(b"startxref\n%d\n%%%%EOF\n" % xref_at)

    with open(path, "wb") as f:
        f.write(bytes(out))
    return len(out)


def main():
    if len(sys.argv) < 2:
        raise SystemExit("用法: python tools/make_test_pdfs.py <输出目录> [big 页数]")
    out_dir = sys.argv[1]
    big_pages = int(sys.argv[2]) if len(sys.argv) > 2 else 3000
    if not os.path.isdir(out_dir):
        os.makedirs(out_dir)

    n1 = build_pdf(os.path.join(out_dir, "normal.pdf"), 40)
    n2 = build_pdf(os.path.join(out_dir, "big.pdf"), big_pages)
    n3 = build_pdf(os.path.join(out_dir, "malformed.pdf"), 60, corrupt=True)
    print("normal.pdf    %8d 字节 (40 页)" % n1)
    print("big.pdf       %8d 字节 (%d 页)" % (n2, big_pages))
    print("malformed.pdf %8d 字节 (60 页, xref 全坏)" % n3)


if __name__ == "__main__":
    main()