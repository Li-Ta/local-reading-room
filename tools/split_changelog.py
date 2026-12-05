"""把 CHANGELOG.md 的历史版本节按「次版本系列」拆成分卷。

为什么拆
========
2026-11-21 实测：单文件 431,096 字节 / 7,391 行。`git diff` 每次改版都要
重算整个大文件，编辑器全文检索也变慢；更要紧的是**没人会从头读它**，
而「上一个系列发生了什么」又确实要能查。

为什么按系列而不是按年份
========================
原本的计划是「按年份拆」。实查之后不成立：全部 119 个版本节的日期都在
2026-08-03 ~ 2026-11-20 之间（`grep -o '2026-[0-9][0-9]-[0-9][0-9]'` 的输出
最小/最大值），按年份拆只会得到一个文件。所以改成按**次版本系列**（1.23 / 1.22 …）
拆——好处是查的时候不用想年份：`1.21.3` 一定在 `changelog/1.21.md`。

拆分规则（本脚本就是这条规则的唯一实现）
========================================
1. `CHANGELOG.md` 保留：文件头说明 + 索引表 + **当前系列**（最新那个次版本）的全部节
   + 文末的「附录：非版本记录」（架构 / 功能 / 构建 / Rust 引擎这类非版本内容）。
2. 其余系列各写一份 `changelog/<系列>.md`，文件头带一句「返回索引」。
3. 非版本节的归属：**统一进附录**，不跟着相邻版本走——否则它们会散落在各个分卷里，
   查「架构：双引擎设计」时根本不知道该去哪个文件。

什么时候该重跑
==============
新开一个次版本系列时（例如从 1.24 进到 1.25）：把 `CURRENT_SERIES` 改成新的，
跑一次，旧的 1.24 系列就会自动落到 `changelog/1.24.md`。

用法
====
    python tools/split_changelog.py            # 拆分（覆盖 changelog/）
    python tools/split_changelog.py --check    # 只报告会拆成什么，不写文件
"""

import io
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.dirname(HERE)
SRC = os.path.join(PROJ, "CHANGELOG.md")
OUT_DIR = os.path.join(PROJ, "changelog")

# 留在 CHANGELOG.md 里的系列（其余全部拆出去）
CURRENT_SERIES = "1.24"

# ⚠️ 版本节标题有**两种历史格式**，分类时只认版本号前缀，别去匹配括号里的内容：
#   新格式：## 1.24.17（129，2026-11-20）· 书架与底栏统一成圆角卡片
#   旧格式：## 1.23.0 书签（versionCode 111）
# 第一版正则要求「全角括号后紧跟数字」，于是旧格式 108 节全被判成「非版本节」，
# 差点把整部历史塞进附录 —— 这就是为什么这里只锚版本号。
VERSION_RE = re.compile(r"^##\s+(\d+)\.(\d+)\.(\d+)(?![\d.])")
HEADING_RE = re.compile(r"(?m)^## ")

INDEX_TITLE = "## 版本索引（按系列分卷）"


def read_raw(path):
    # newline="" 保持原样，避免把 CRLF 悄悄转成 LF（这个仓库的 .gitattributes
    # 允许行尾差异，但没必要自己再造一批）
    with io.open(path, "r", encoding="utf-8", newline="") as f:
        return f.read()


def write_raw(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with io.open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


def split_blocks(text):
    """返回 (preamble, [block, ...])；block 以 '## ' 开头、不含前导空行。"""
    starts = [m.start() for m in HEADING_RE.finditer(text)]
    if not starts:
        return text, []
    preamble = text[:starts[0]]
    blocks = []
    for i, s in enumerate(starts):
        e = starts[i + 1] if i + 1 < len(starts) else len(text)
        blocks.append(text[s:e])
    return preamble, blocks


def classify(block):
    """('version', '1.24', '1.24.17') 或 ('other', None, None)。"""
    first = block.split("\n", 1)[0]
    m = VERSION_RE.match(first)
    if m:
        return "version", "%s.%s" % (m.group(1), m.group(2)), "%s.%s.%s" % (
            m.group(1), m.group(2), m.group(3))
    return "other", None, None


def series_sort_key(series):
    return tuple(int(x) for x in series.split("."))


def build_index(groups, current):
    """生成索引表：系列 / 文件 / 节数 / 版本范围。"""
    rows = ["| 系列 | 文件 | 节数 | 版本范围 |", "|---|---|---|---|"]
    for series in sorted(groups, key=series_sort_key, reverse=True):
        blocks = groups[series]
        versions = [classify(b)[2] for b in blocks if classify(b)[0] == "version"]
        if not versions:
            continue
        if series == current:
            link = "（本文件，见下）"
        else:
            link = "[`changelog/%s.md`](changelog/%s.md)" % (series, series)
        rows.append("| %s.x | %s | %d | %s ~ %s |" % (
            series, link, len(versions), min(versions, key=_ver_key), max(versions, key=_ver_key)))
    return rows


def _ver_key(v):
    return tuple(int(x) for x in v.split("."))


def main():
    check_only = "--check" in sys.argv
    text = read_raw(SRC)
    preamble, blocks = split_blocks(text)

    groups = {}
    others = []
    for b in blocks:
        kind, series, _ver = classify(b)
        if kind == "version":
            groups.setdefault(series, []).append(b)
        else:
            others.append(b)

    if CURRENT_SERIES not in groups:
        sys.exit("!! CHANGELOG.md 里没有 %s 系列，先确认版本号" % CURRENT_SERIES)

    total_old = sum(len(v) for s, v in groups.items() if s != CURRENT_SERIES)
    print("当前系列 %s.x：%d 节（留在 CHANGELOG.md）" % (CURRENT_SERIES, len(groups[CURRENT_SERIES])))
    print("历史系列：%d 个，共 %d 节（拆到 changelog/）" % (
        len([s for s in groups if s != CURRENT_SERIES]), total_old))
    print("非版本记录：%d 节（进附录）" % len(others))

    if check_only:
        for series in sorted(groups, key=series_sort_key, reverse=True):
            if series == CURRENT_SERIES:
                continue
            print("    changelog/%s.md  <- %d 节" % (series, len(groups[series])))
        return 0

    # ---- 1. 写分卷 ----
    written = []
    for series in sorted(groups, key=series_sort_key):
        if series == CURRENT_SERIES:
            continue
        blocks_out = groups[series]
        versions = [classify(b)[2] for b in blocks_out]
        head = (
            "# 变更记录 · %s.x\n\n"
            "> 本文件是 [`CHANGELOG.md`](../CHANGELOG.md) 的历史系列分卷：%s 系列共 %d 节，"
            "覆盖 %s ~ %s。\n"
            "> 新的版本记录只写进 `CHANGELOG.md`；本文件只读，不再追加。\n\n"
            % (series, series, len(blocks_out),
               min(versions, key=_ver_key), max(versions, key=_ver_key))
        )
        path = os.path.join(OUT_DIR, "%s.md" % series)
        write_raw(path, head + "".join(blocks_out).lstrip("\n"))
        written.append(path)

    # ---- 2. 重写 CHANGELOG.md ----
    body = "".join(groups[CURRENT_SERIES])
    appendix = ""
    if others:
        appendix = (
            "\n---\n\n"
            "## 附录：非版本记录\n\n"
            "> 这些节不是某个版本的变更，是跨版本仍然有效的说明。"
            "按系列拆分历史时统一收在这里，避免散落到各个分卷里查不到。\n\n"
            + "".join(others).lstrip("\n")
        )

    index_rows = build_index(groups, CURRENT_SERIES)
    preamble_out = (preamble.rstrip("\n") + "\n\n"
                    + INDEX_TITLE + "\n\n"
                    + "\n".join(index_rows) + "\n\n---\n\n")
    write_raw(SRC, preamble_out + body.lstrip("\n") + appendix)

    print()
    print("写出 %d 个分卷 + 重写 CHANGELOG.md" % len(written))

    # ---- 3. 自检：节数必须守恒 ----
    #
    # 拆分后 CHANGELOG.md 里会多出两个 "## " 标题：索引表标题 + 附录标题，
    # 所以期望值是「原节数 + 2」。同时单独核一遍**版本节**的数量，
    # 那个数字不该变（附录、索引都不是版本节）。
    def count_version_sections(path):
        return len(re.findall(r"(?m)^## \d+\.\d+\.\d+", read_raw(path)))

    total_ver_before = count_version_sections(SRC) if False else len(
        [b for b in blocks if classify(b)[0] == "version"])
    total_before = len(blocks)
    after_all = len(re.findall(r"(?m)^## ", read_raw(SRC)))
    ver_after = count_version_sections(SRC)
    for p in written:
        after_all += len(re.findall(r"(?m)^## ", read_raw(p)))
        ver_after += count_version_sections(p)

    print("版本节守恒：拆分前 %d 节，拆分后 %d 节" % (total_ver_before, ver_after))
    if ver_after != total_ver_before:
        print("✗ 版本节数量对不上，请人工核对")
        return 1
    # 分卷文件头那句引用不是 "## "，所以 after_all 应等于原节数 + 2
    if after_all != total_before + 2:
        print("✗ 总标题数对不上（%d，期望 %d），请人工核对" % (after_all, total_before + 2))
        return 1
    print("✅ 拆分完成且无损")
    return 0


if __name__ == "__main__":
    sys.exit(main())
