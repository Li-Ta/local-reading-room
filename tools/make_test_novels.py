#!/usr/bin/env python3
"""生成小说链路的验收素材（txt / epub），推到设备上给真机验证用。

为什么要自己造：编码探测、分章、epub 解析、分页这四件在 PC 单测里已经
用合成字符串验证过，但「真机 + 真文件 + 真排版」这一层没人验过。
用网上下载的 txt 验不出 GBK 边界，也不可控。

产出（默认落在 build/novel_fixtures/）：
    utf8_normal.txt    UTF-8 无 BOM，三章
    gbk_normal.txt     GBK，三章（验证编码探测）
    utf8_bom.txt       UTF-8 带 BOM（验证 BOM 不吃进正文）
    long_chapters.txt  单章超长（验证分页与滑动连续性）
    sample.epub        mimetype + META-INF + OEBPS，三章 + 导航

用法:
    python tools/make_test_novels.py                 # 只生成
    python tools/make_test_novels.py --push          # 生成并推到设备 /sdcard/Download/小说测试
"""

import os
import sys
import zipfile

OUT_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "build", "novel_fixtures")

CHAPTERS = [
    ("第一章 起步", "清晨的光从窗帘缝里挤进来，落在桌角那本摊开的书页上。"),
    ("第二章 迷雾", "雨下了整整三天，屋檐下的水迹一条一条连成帘子。"),
    ("第三章 回声", "他把最后一句话说完，屋子里安静得能听见钟摆。"),
]

BODY_FILLER = (
    "她伸手把窗户推开一条缝，凉气顺着缝隙钻进来，把桌上的纸吹得翻了一角。"
    "楼下有人在收摊，铁架碰撞的声音一下下传上来，钝钝的。"
    "「你还没走啊。」他站在门口，半只脚在门里，半只脚在门外。\n"
)


def build_txt(chapter_titles=True, body_lines=6):
    parts = []
    for i, (title, first) in enumerate(CHAPTERS):
        if chapter_titles:
            parts.append(title + "\n\n")
        parts.append(first + "\n\n")
        for _ in range(body_lines):
            parts.append(BODY_FILLER)
        parts.append("\n")
    return "".join(parts)


def build_long_txt(pages=60):
    """单章超长文本：用来验分页、滑动翻页、进度保存。"""
    parts = ["第一章 长卷\n\n"]
    for i in range(pages):
        parts.append("第%d段 " % (i + 1) + BODY_FILLER)
        if i % 5 == 0:
            parts.append("\n")
    return "".join(parts)


EPUB_CONTAINER = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""

EPUB_OPF = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">urn:uuid:11111111-2222-3333-4444-555555555555</dc:identifier>
    <dc:title>测试小说：三条街</dc:title>
    <dc:creator>丽塔</dc:creator>
    <dc:language>zh-CN</dc:language>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>
    <item id="c3" href="c3.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="c1"/>
    <itemref idref="c2"/>
    <itemref idref="c3"/>
  </spine>
</package>
"""

EPUB_NAV = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>目录</title></head>
<body>
  <nav epub:type="toc" id="toc">
    <ol>
      <li><a href="c1.xhtml">%s</a></li>
      <li><a href="c2.xhtml">%s</a></li>
      <li><a href="c3.xhtml">%s</a></li>
    </ol>
  </nav>
</body>
</html>
""" % tuple(t for t, _ in CHAPTERS)


def epub_chapter(title, first, idx):
    body = first + "\n" + BODY_FILLER * 4
    paras = "".join("<p>%s</p>\n" % line for line in body.split("\n") if line.strip())
    return """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>%s</title><meta charset="utf-8"/></head>
<body>
<h2>%s</h2>
%s
</body>
</html>
""" % (title, title, paras)


def write_all():
    os.makedirs(OUT_DIR, exist_ok=True)
    made = []

    p = os.path.join(OUT_DIR, "utf8_normal.txt")
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(build_txt())
    made.append(p)

    p = os.path.join(OUT_DIR, "gbk_normal.txt")
    with open(p, "w", encoding="gbk", newline="\n") as f:
        f.write(build_txt())
    made.append(p)

    p = os.path.join(OUT_DIR, "utf8_bom.txt")
    with open(p, "w", encoding="utf-8-sig", newline="\n") as f:
        f.write(build_txt())
    made.append(p)

    p = os.path.join(OUT_DIR, "long_chapters.txt")
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(build_long_txt())
    made.append(p)

    p = os.path.join(OUT_DIR, "sample.epub")
    with zipfile.ZipFile(p, "w") as z:
        # ⚠️ mimetype 必须是第一个条目且不压缩（epub 规范硬要求）
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip",
                   compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml", EPUB_CONTAINER)
        z.writestr("OEBPS/content.opf", EPUB_OPF)
        z.writestr("OEBPS/nav.xhtml", EPUB_NAV)
        for i, (title, first) in enumerate(CHAPTERS, 1):
            z.writestr("OEBPS/c%d.xhtml" % i, epub_chapter(title, first, i))
    made.append(p)

    for p in made:
        print("%-24s %8d B" % (os.path.basename(p), os.path.getsize(p)))
    return made


def push(files):
    """推到设备。用 adb push 到 /sdcard/Download/小说测试/。"""
    import subprocess
    dest = "/sdcard/Download/小说测试"
    subprocess.run(["adb", "shell", "mkdir", "-p", dest], check=False)
    for p in files:
        r = subprocess.run(["adb", "push", p, dest + "/"], capture_output=True, text=True)
        ok = "1 file pushed" in (r.stdout + r.stderr)
        print("%-24s %s" % (os.path.basename(p), "✓" if ok else "✗ " + r.stderr.strip()[:80]))


if __name__ == "__main__":
    files = write_all()
    if "--push" in sys.argv:
        print()
        push(files)