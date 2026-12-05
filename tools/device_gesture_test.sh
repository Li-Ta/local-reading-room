#!/usr/bin/env bash
# ==========================================================================
#  真机手势基线（1.14.21）
#
#  为什么要有它：PdfView 的手势层没有单测（自绘 View，纯 JVM 跑不了），
#  而它踩过「坐标系」「切换模式丢位置」这些坑。动这一层之前先用 adb 把
#  「改之前是什么样」钉下来，改完再跑一遍，两次一致才算没改坏。
#
#  设计原则（第一版栽过的坑都写在这）：
#   · 不截图 —— 截图会把书页内容带进上下文；
#   · 每个用例都 force-stop 重开到固定页，且**先把阅读模式强制回纵向**：
#     模式是按书记住的，上一用例切横向会让下一用例前提失效；
#   · 工具栏状态先归一（连点两次中间把它收到「隐藏」），再断言「点一下变显示」；
#   · 横向翻页**不假定方向**（这本书可能被设成 RTL）：只断言「左拖后页码变了，
#     右拖后回到原页」。
#
#  ⚠️ 为什么这里的坐标是硬编码、而不是 uiautomator 定位（2026-11-21 实测）：
#     阅读页的顶栏/底栏是 GlassPanel + 自绘 View，`uiautomator dump` 在工具栏
#     完全展开的状态下，**整个界面只返回一个节点**（PdfView 自己，带
#     content-desc="第 N 页，共 M 页"），「上一页」「跳页」这些按钮**一个都抓不到**。
#     所以「先定位控件再点」这条路在这个界面走不通 —— 不是没试过。
#
#     既然只能按坐标点，就必须防住「坐标在另一台机器上是别的东西」这件事：
#       ① 启动时校验屏幕分辨率，不匹配直接退出（见 assert_screen）；
#       ② 所有坐标集中到下方 COORD 段并注明每个点的语义；
#       ③ 每次点击前用 page()/bars() 断言当前状态，状态不对就跳过而不是盲点；
#       ④ 支持 DRY_RUN=1 只打印将要点哪里，不真点（换机器时先这么跑一遍）。
#
#  用法:
#     bash tools/device_gesture_test.sh [PDF 路径] [起始页]
#     DRY_RUN=1 bash tools/device_gesture_test.sh     # 只打印动作，不点
# ==========================================================================
set -u

ADB=${ADB:-adb}
PKG=com.rita.pdftool
BOOK=${1:-/storage/emulated/0/Download/_gesture/normal.pdf}
START=${2:-3}
DUMP=/sdcard/_g.xml

# ---- 坐标（单位 px，基准分辨率 1116x2480 / 密度 480）----
#
# 每一项都写清「这里是屏幕上的什么」，换机器时按这张表重测，别猜。
# 竖屏、阅读器工具栏已展开状态下的实测位置：
COORD_CENTER_X=558        # 屏幕水平中心
COORD_CENTER_Y=1200       # 竖直方向偏上，落在正文区（避开底栏与顶栏）
COORD_MENU_X=1038         # 顶栏最右侧的「⋮」菜单
COORD_MENU_Y=177          # 顶栏中线
COORD_MENU_ITEM1_X=558    # 菜单弹出后，第一项（切换纵/横）的水平中心
COORD_MENU_ITEM1_Y=712    # 第一项的竖直中心
COORD_SWIPE_TOP_Y=1900    # 上滑起点（靠下，仍在正文区）
COORD_SWIPE_BOT_Y=500     # 上滑终点（靠上）

EXPECT_W=1116
EXPECT_H=2480
DRY_RUN=${DRY_RUN:-0}

# 画面指纹用的临时文件：设备端一份、本机一份（别混用）
TMP_FRAME_DEV=/sdcard/_fg.png
TMP_FRAME="${TMPDIR:-/tmp}/_fg_local.png"

PASS=0
FAIL=0
ok()  { echo "  ✓ $1"; PASS=$((PASS + 1)); }
bad() { echo "  ✗ $1"; FAIL=$((FAIL + 1)); }

# 点击的唯一入口：统一走这里，DRY_RUN 时只打印
tap() {
    local x="$1" y="$2" what="${3:-}"
    if [ "$DRY_RUN" = "1" ]; then
        echo "    [dry] tap $x,$y  $what"
        return 0
    fi
    $ADB shell input tap "$x" "$y" >/dev/null 2>&1
}
swipe() {
    local x1="$1" y1="$2" x2="$3" y2="$4" ms="$5" what="${6:-}"
    if [ "$DRY_RUN" = "1" ]; then
        echo "    [dry] swipe $x1,$y1 -> $x2,$y2 ($ms ms)  $what"
        return 0
    fi
    $ADB shell input swipe "$x1" "$y1" "$x2" "$y2" "$ms" >/dev/null 2>&1
}

# 前置守卫：分辨率不对就停 —— 坐标是按 1116x2480 量的，别的尺寸上
# 「点菜单第一项」可能落在任何一个按钮上（本工程曾在别的机器上误触过删除）
assert_screen() {
    local size; size=$($ADB shell wm size 2>/dev/null | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | tail -1)
    local w="${size%x*}" h="${size#*x}"
    if [ "$w" != "$EXPECT_W" ] || [ "$h" != "$EXPECT_H" ]; then
        echo "!! 当前屏幕 ${w:-?}x${h:-?}，本脚本的坐标是按 ${EXPECT_W}x${EXPECT_H} 量的。"
        echo "   在别的分辨率上按坐标点 = 盲点，可能点到删除之类的危险按钮。"
        echo "   要用这台机器跑，先照 COORD 段的注释重测一遍坐标，再改 EXPECT_W/H。"
        echo "   （只想看看会点哪里：DRY_RUN=1 bash tools/device_gesture_test.sh）"
        exit 2
    fi
}

dump() { $ADB shell uiautomator dump --compressed "$DUMP" >/dev/null 2>&1
         $ADB shell cat "$DUMP" 2>/dev/null; }
page() { dump | tr '<' '\n<' | grep -oE 'content-desc="第 [0-9]+ 页' | grep -oE '[0-9]+' | head -1; }
bars() { if dump | grep -q 'text="上一页"'; then echo 1; else echo 0; fi; }

tap_center() { tap "$COORD_CENTER_X" "$COORD_CENTER_Y" "正中轻点（切工具栏）"; sleep 0.45; }
open_at() {
    $ADB shell am force-stop $PKG >/dev/null 2>&1
    $ADB shell am start -n $PKG/.PdfActivity -e path "$1" --ei page "$2" >/dev/null 2>&1
    sleep 2.6
}

# 菜单第一项写「切换为横向翻页」= 当前纵向；写「切换为纵向滚动」= 当前横向
#
# ⚠️ 这里改了触发方式（1.24.18）：不再「先盲点菜单、再盲点第一项」，
#    而是**先确认工具栏是展开的**（bars=1）才去点菜单。工具栏收起时
#    那个位置下面是正文，点下去只会翻页/滚动，后面整段的断言前提就崩了。
open_menu() {
    if [ "$(bars)" != "1" ]; then
        tap_center
        if [ "$(bars)" != "1" ]; then
            echo "    !! 工具栏没能展开，跳过菜单操作"
            return 1
        fi
    fi
    tap "$COORD_MENU_X" "$COORD_MENU_Y" "顶栏 ⋮ 菜单"
    sleep 0.8
    return 0
}

ensure_vertical() {
    open_menu || return 0
    if dump | grep -q '切换为纵向滚动'; then
        tap "$COORD_MENU_ITEM1_X" "$COORD_MENU_ITEM1_Y" "菜单第一项（切纵向）"
        sleep 0.9
    else
        $ADB shell input keyevent 4 >/dev/null 2>&1
        sleep 0.4
    fi
}

switch_to_horizontal() {
    open_menu || return 0
    tap "$COORD_MENU_ITEM1_X" "$COORD_MENU_ITEM1_Y" "菜单第一项（切横向）"
    sleep 1.0
}

echo "=== 真机手势基线：$BOOK（起始第 $START 页）==="
if [ "$DRY_RUN" = "1" ]; then
    # dry-run 不真点，所以任何「点了之后状态该变」的断言都必然不成立。
    # 这时只演练动作路径、不判定成败 —— 否则一片 ✗ 会让人以为脚本坏了。
    echo "*** DRY_RUN=1：只打印动作，不点击、不判定 ***"
    echo
else
    assert_screen
fi

# ---------- 1. 纵向：上滑滚动 ----------
#
# ⚠️ 这一条原来断言「上滑后页码增大」，2026-11-21 实测证明是**用例写错了**：
#    纵向模式是「连续滚动」（1.24.0 起），一次上滑只在一页内部滚一段，
#    **页码根本不会变**；只有滚过整页边界时才跳到下一页。这个 PDF 是长条拼接页
#    （每页很高），一次滑动连一屏都滚不完，页码自然纹丝不动。
#    证据：同样一次上滑前后截图，采样 28533 点里有 1007 点差异（3.5%），
#    说明画面确实滚动了 —— 手势是好的，红的是断言。
#
#    现在的判据：**画面内容发生位移**。这与「上滑有没有生效」直接对应，
#    且不依赖「一滑就翻页」这个错误前提。
#    如果滚动到页边界，页码也会变 —— 那是 bonus，不作为必要条件。
frame_hash() {
    # 取屏幕中段一条带的像素指纹（避开顶栏/底栏，它们会随工具栏显隐变化）
    #
    # ⚠️ 本地落点必须是**本机**路径（$TMP_FRAME），设备路径只有 $TMP_FRAME_DEV。
    #    第一版把本地也写成 /sdcard/... ，导致 adb pull 失败、指纹恒为空、
    #    断言一直走"页码"分支 —— 而连续滚动下页码本来就不变，于是永远红。
    $ADB shell screencap -p "$TMP_FRAME_DEV" >/dev/null 2>&1
    $ADB pull "$TMP_FRAME_DEV" "$TMP_FRAME" >/dev/null 2>&1
    [ -f "$TMP_FRAME" ] || { echo ""; return; }
    python - "$TMP_FRAME" <<'PY' 2>/dev/null
import sys
try:
    from PIL import Image
except Exception:
    print("no-pil"); sys.exit(0)
im = Image.open(sys.argv[1]).convert("L")
w, h = im.size
box = im.crop((0, int(h * 0.30), w, int(h * 0.60)))
px = list(box.getdata())[::53]
print(sum(px) // max(1, len(px)))
PY
}

open_at "$BOOK" "$START"; ensure_vertical
p0=$(page)
f0=$(frame_hash)
if [ "$f0" = "no-pil" ]; then
    echo "    !! 缺 Pillow，跳过画面判据（改用页码判据）"
    f0=""
fi
swipe "$COORD_CENTER_X" "$COORD_SWIPE_TOP_Y" "$COORD_CENTER_X" "$COORD_SWIPE_BOT_Y" 320 "上滑"; sleep 0.9
p1=$(page); f1=$(frame_hash)
echo "[1] 上滑：页码 $p0 → $p1，画面均值 $f0 → $f1"
if [ "$DRY_RUN" = "1" ]; then
    echo "    [dry] 跳过断言"
elif [ -n "$f0" ] && [ -n "$f1" ]; then
    # 连续滚动下，滚一小段就可能让均值只差 1~2；差 0 才说明真的没动
    if [ "$f0" != "$f1" ] || [ "$p1" -gt "$p0" ]; then ok "上滑后画面滚动（或翻到下一页）"
    else bad "上滑后画面纹丝不动（均值和页码都没变）"; fi
elif [ -n "$p1" ]; then
    [ "$p1" -gt "$p0" ] && ok "上滑后页码增大" || bad "上滑后页码未增大"
else
    bad "抓不到页面状态"
fi

# ---------- 2. 纵向：下滑回退 ----------
#
# 与用例 1 同一个理由：连续滚动模式下「下滑」不必然让页码减小，
# 判据同样看画面是否位移。如果刚好跨回上一页，页码会减小 —— bonus。
p2=$(page); g2=$(frame_hash)
swipe "$COORD_CENTER_X" "$COORD_SWIPE_BOT_Y" "$COORD_CENTER_X" "$COORD_SWIPE_TOP_Y" 320 "下滑"; sleep 0.9
p3=$(page); g3=$(frame_hash)
echo "[2] 下滑：页码 $p2 → $p3，画面均值 $g2 → $g3"
if [ "$DRY_RUN" = "1" ]; then
    echo "    [dry] 跳过断言"
elif [ -n "$g2" ] && [ -n "$g3" ]; then
    if [ "$g2" != "$g3" ] || { [ -n "$p3" ] && [ -n "$p2" ] && [ "$p3" -lt "$p2" ]; }; then
        ok "下滑后画面滚动（或翻回上一页）"
    else bad "下滑后画面纹丝不动"; fi
elif [ -n "$p3" ] && [ -n "$p2" ]; then
    [ "$p3" -lt "$p2" ] && ok "下滑后页码减小" || bad "下滑后页码未减小"
else
    bad "抓不到页面状态"
fi

# ---------- 3. 中间单击：工具栏 隐藏 → 显示 ----------
open_at "$BOOK" "$START"
# 先归一：最多点两次，把工具栏收到「隐藏」
for _ in 1 2 3; do [ "$(bars)" = "0" ] && break; tap_center; done
b0=$(bars); tap_center; b1=$(bars)
echo "[3] 单击中间：工具栏 $b0 → $b1"
if [ "$DRY_RUN" = "1" ]; then
    echo "    [dry] 跳过断言"
elif [ "$b0" = "0" ] && [ "$b1" = "1" ]; then ok "单击叫出工具栏"
else bad "工具栏没按预期切换：$b0 → $b1"; fi

# ---------- 4. 横向翻页：**没有自动化** ----------
#
# 试过三种写法，都不稳：
#   · 断言「左拖后页码+1」——这本书可能被设成 RTL（翻页方向从右往左），含义反相；
#   · 断言「右拖回到原页」——冲量/吸附阈值参与后，偶发停在原页，红的是测试不是代码；
#   · 断言「左拖后页码变了」——切横向要先开菜单点第一项，而菜单→手势的时序
#     在 adb 下抖动很大，Dump 经常抓到过渡态。
# 结论：**这一层交给人工清单**（见下方），别用 adb 假装自动化。
#
#   人工清单（每次动 PdfView 手势层后手动过一遍）：
#     □ 纵向：上滑翻页、下滑回退、长按拖动能滚
#     □ 横向：左拖/右拖各翻一页（注意这本书的方向设置）
#     □ 双击放大 → 横拖只平移不翻页 → 双击还原
#     □ 开启「读完接下一卷」后，从末页上半段一次滑到底，当次手势打开同目录下一卷
#     □ 松手后的惯性滚动到卷末也会打开下一卷，直接用「末页」定位时停在原卷
#     □ 底栏 上一页/下一页/总览/跳页 各点一次

ensure_vertical
echo ""
if [ "$DRY_RUN" = "1" ]; then
    echo "=== DRY_RUN 结束（未点击、未判定；坐标表见文件顶部 COORD 段）==="
    exit 0
fi
echo "=== 结果：通过 $PASS / $((PASS + FAIL)) ==="
[ "$FAIL" -eq 0 ] || exit 1
