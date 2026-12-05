#!/usr/bin/env bash
# ==========================================================================
#  真机手势自检的「一键运行」包装（1.14.21）
#
#  测试逻辑在 App 内部（GestureSelfTest.java）：合成 MotionEvent 直接喂给
#  PdfView，不经过系统输入通道，所以没有 adb 打点那种时序抖动。
#  这个脚本只负责：准备素材 → 打开调试开关 → 触发 → 取回报告 → 清理。
#
#  用法:
#     bash tools/device_selftest.sh [PDF 路径]
#
#  不给路径时自己生成一份 40 页的测试 PDF 推到设备上（tools/make_test_pdfs.py）。
# ==========================================================================
set -eu
# Git Bash must not turn device paths such as /sdcard into Windows host paths.
export MSYS2_ARG_CONV_EXCL="*"

ADB=${ADB:-adb}
PKG=com.rita.pdftool
BASE=/storage/emulated/0/Download/_gesture
BOOK=${1:-$BASE/normal.pdf}
EXT_DIR=/sdcard/Android/data/$PKG/files

cd "$(dirname "$0")/.." || exit 1

if [ $# -lt 1 ]; then
    echo "=== 生成 40 页测试 PDF 并推到设备 ==="
    python tools/make_test_pdfs.py _shots/_pdfs >/dev/null 2>&1 || {
        echo "生成失败：python tools/make_test_pdfs.py"; exit 1; }
    $ADB shell mkdir -p "$BASE" >/dev/null 2>&1
    $ADB push _shots/_pdfs/normal.pdf "$BASE/normal.pdf" >/dev/null 2>&1
fi

echo "=== 开调试开关并触发自检 ==="
$ADB shell "test -r '$BOOK'" || { echo "设备上没有可读测试 PDF：$BOOK"; exit 1; }
$ADB shell mkdir -p "$EXT_DIR"
if $ADB shell "test -e '$EXT_DIR/dbg.on'"; then
    echo "已有调试开关；请先关闭再运行，避免覆盖现有排查会话。"
    exit 1
fi
$ADB shell touch "$EXT_DIR/dbg.on"
trap '$ADB shell rm -f "$EXT_DIR/dbg.on" >/dev/null 2>&1 || true' EXIT
$ADB shell rm -f "$EXT_DIR/selftest.txt"
$ADB shell am force-stop "$PKG"
$ADB shell am start -W -n "$PKG/.PdfActivity" -e path "$BOOK" --ez selftest true

for _ in $(seq 1 30); do
    sleep 1
    if $ADB shell "test -s '$EXT_DIR/selftest.txt'"; then break; fi
done

mkdir -p _shots
report=$(mktemp _shots/selftest-XXXXXX)
trap 'rm -f -- "$report"; $ADB shell rm -f "$EXT_DIR/dbg.on" >/dev/null 2>&1 || true' EXIT
if ! $ADB pull "$EXT_DIR/selftest.txt" "$report"; then
    echo "未收到本次自检报告（检查设备调试目录与读书页状态）"
    exit 1
fi
mv -f -- "$report" _shots/selftest.txt
cat _shots/selftest.txt
grep -q "通过 8 / 8" _shots/selftest.txt
