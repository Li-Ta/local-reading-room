"""卡片化外观的像素级回归：把「圆角卡片长什么样」钉成可断言的数字。

为什么需要它
============
1.24.17 把三个书架的列表行与底部导航栏都改成圆角卡片。验收时我是临时写
`_px*.py` 逐像素量的（卡片条带、圆角曲线、底栏留白），量完就删了 ——
下次谁动了 `Ui.touch` 的半径、改了 padding、或者误把 `setBackgroundColor`
加回卡片行，**没有任何东西会红**，只能靠人再看一遍截图。

这个脚本就是把那次量法固化下来。它只读截图，不碰设备。

判据从哪来
==========
来自 2211133C（1116x2480，密度 480）的实测：

  列表行卡片条带   (780,1001,222) 与 (1005,1226,222)   ← y起,y止,高度
  圆角曲线         dy0→x62 dy1→57 dy2→54 dy3→52 dy5→49 dy8→45 dy12→42
  底栏（1.24.24）  高 156px，左右留 42px，底边距屏底 18px，仅一项有胶囊底色
  底栏检查支持该设备上的浅色/深色全屏截图；不用于有系统底栏或其他密度的截图。

用法
====
    python tools/visual_check.py <截图目录或单张png> [--profile home|comic|novel|navbar]

    # 例：把三张截图放进一个目录，一次全查
    python tools/visual_check.py _shots/

    # 只查底栏
    python tools/visual_check.py _n1.png --profile navbar

它**不会**自己截图（那要设备、要固定测试数据），只负责「给图 → 判对错」。
配套的取图步骤写在 docs/architecture.md §6 的验收清单里。
"""

import os
import sys

try:
    from PIL import Image
except ImportError:
    sys.exit("缺少 Pillow：pip install pillow")

# 两种卡片的实测尺寸独立维护；坐标是本机 3x 密度的像素值。
EXPECT = {
    "card_curve": {0: 62, 1: 57, 2: 54, 3: 52, 5: 49, 8: 45, 12: 42},
    "card_left_straight": 36,
    "nav_height_px": 156,
    "nav_side_px": 42,
    "nav_bottom_gap_px": 18,
    "tol": 3,
}

def load(path):
    return Image.open(path).convert("RGB")


def is_white(px, x, y):
    r, g, b = px[x, y]
    return r > 250 and g > 250 and b > 250


def first_white_from_left(px, w, y):
    for x in range(w):
        if is_white(px, x, y):
            return x
    return None


def find_card_top(px, w, h, y_start=None, y_stop=None):
    """找**列表行**卡片的上沿。

    ⚠️ 扫描区间必须避开屏幕底部的底栏卡片 —— 那是另一张卡片、另一套数字。
    默认从屏幕高度的 25% 扫到 80%：上面避开大标题，下面避开底栏。
    """
    y0 = int(h * 0.25) if y_start is None else y_start
    y1 = int(h * 0.80) if y_stop is None else y_stop
    for y in range(y0, min(y1, h)):
        # 列表行横向铺满，左侧 20~160 这段应该有白
        if any(is_white(px, x, y) for x in range(20, 160)):
            return y
    return None


def check_card_curve(path):
    """检查列表行的圆角曲线。返回 (ok, 说明)。"""
    im = load(path)
    w, h = im.size
    px = im.load()
    top = find_card_top(px, w, h)
    if top is None:
        return False, "找不到卡片上沿（这条截图里没有卡片？）"

    tol = EXPECT["tol"]
    bad = []
    got = {}
    for dy, expect_x in EXPECT["card_curve"].items():
        y = top + dy
        if y >= h:
            continue
        x = first_white_from_left(px, w, y)
        got[dy] = x
        if x is None or abs(x - expect_x) > tol:
            bad.append("dy%d: 期望 x=%d，实测 %s" % (dy, expect_x, x))

    detail = "卡片上沿 y=%d；曲线 " % top + " ".join(
        "dy%d→%s" % (d, got.get(d)) for d in sorted(got))
    if bad:
        return False, detail + "\n      偏差：" + "；".join(bad)
    return True, detail


def check_card_straight(path):
    """检查卡片直边（圆角之外的左边缘）。"""
    im = load(path)
    w, h = im.size
    px = im.load()
    top = find_card_top(px, w, h)
    if top is None:
        return False, "找不到卡片上沿"
    y = top + 40           # 40px 处圆角早该结束了
    if y >= h:
        return False, "卡片太矮，取不到直边采样点"
    x = first_white_from_left(px, w, y)
    tol = EXPECT["tol"]
    if x is None or abs(x - EXPECT["card_left_straight"]) > tol:
        return False, "直边左起点 期望 x=%d，实测 %s" % (EXPECT["card_left_straight"], x)
    return True, "直边左起点 x=%d" % x


def check_navbar(path):
    """检查实色边界、卡片留白和唯一的高亮栏目（浅色/深色）。"""
    im = load(path)
    w, h = im.size
    if (w, h) != (1116, 2480):
        return False, "底栏基线需使用 1116×2480 的真机全屏截图"
    px = im.load()
    tol = EXPECT["tol"]
    side = EXPECT["nav_side_px"]
    for theme, border, tint in [("浅色", (233, 227, 219), (242, 231, 218)),
                                ("深色", (46, 40, 34), (56, 43, 34))]:
        # 识别描边而非白底，避免把滚动到浮层下面的白色列表行误识别为底栏。
        lines = [y for y in range(h - 240, h)
                 if sum(px[x, y] == border for x in range(0, w, 4)) > w * .75 / 4]
        if not lines:
            continue
        midpoint = lines[-1] - EXPECT["nav_height_px"] // 2
        top_lines = [y for y in lines if y < midpoint]
        if not top_lines:
            continue
        top, bottom = top_lines[-1], lines[-1]
        height = bottom - top + 1
        gap = h - bottom - 1
        edges = [x for x in range(w) if px[x, midpoint] == border]
        left, right = (min(edges), w - 1 - max(edges)) if edges else (-1, -1)
        active = []
        for i in range(4):
            center = side + (w - 2 * side) * (2 * i + 1) // 8
            count = sum(px[x, y] == tint
                        for x in range(center - 30, center + 30, 4)
                        for y in range(top + 15, bottom - 15, 4))
            if count > 150:
                active.append(("PDF", "漫画", "小说", "更多")[i])
        ok = (abs(height - EXPECT["nav_height_px"]) <= tol
              and abs(gap - EXPECT["nav_bottom_gap_px"]) <= tol
              and abs(left - side) <= tol and abs(right - side) <= tol
              and len(active) == 1)
        return ok, (f"{theme} · 高 {height}px，左右 {left}/{right}px，下方 {gap}px，"
                    f"选中 {'、'.join(active) if active else '无'}")
    return False, "找不到符合当前主题的底栏描边"


PROFILES = {
    "card": check_card_curve,
    "card-straight": check_card_straight,
    "navbar": check_navbar,
}

# 文件名关键字 -> 要跑的检查（约定俗成，不用每次敲 --profile）
NAME_HINTS = [
    ("nav", ["navbar"]),
    ("home", ["card", "card-straight"]),
    ("comic", ["card", "card-straight"]),
    ("novel", ["card", "card-straight"]),
]


def pick_profiles(path):
    base = os.path.basename(path).lower()
    for hint, profs in NAME_HINTS:
        if hint in base:
            return profs
    return []


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    forced = None
    for a in sys.argv[1:]:
        if a.startswith("--profile"):
            forced = a.split("=", 1)[1] if "=" in a else None
    if "--profile" in sys.argv:
        i = sys.argv.index("--profile")
        if i + 1 < len(sys.argv):
            forced = sys.argv[i + 1]
            if forced in args:
                args.remove(forced)

    if not args:
        print("用法: python tools/visual_check.py <png或目录> [--profile card|card-straight|navbar]")
        return 2

    target = args[0]
    if os.path.isdir(target):
        files = sorted(os.path.join(target, f) for f in os.listdir(target)
                       if f.lower().endswith(".png"))
    else:
        files = [target]

    if not files:
        print("没有找到 png")
        return 2

    failed = 0
    for path in files:
        profs = [forced] if forced else pick_profiles(path)
        if not profs:
            print("  ? %-28s 文件名里没有 home/comic/novel/nav 提示，跳过"
                  "（用 --profile 指定）" % os.path.basename(path))
            continue
        for p in profs:
            fn = PROFILES.get(p)
            if fn is None:
                print("  ? 未知 profile: %s" % p)
                failed += 1
                continue
            ok, detail = fn(path)
            print("  %s %-28s %-14s %s" % ("✓" if ok else "✗",
                                           os.path.basename(path), p, detail))
            if not ok:
                failed += 1

    print()
    if failed:
        print("❌ %d 项不符合实测基线" % failed)
        return 1
    print("✅ 全部符合实测基线")
    return 0


if __name__ == "__main__":
    sys.exit(main())
