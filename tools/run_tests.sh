#!/usr/bin/env bash
# ==========================================================================
#  PC 侧测试的统一入口（目前 6 套，见下面 SUITES）
#
#  为什么要有这个文件：原来 tools/ 下每套测试各有各的 run.sh，
#  谁也没把它们串起来，build.sh 里更是从来没提过它们 —— 结果是
#  这些测试从写下来那天起就没人跑，坏了也没人知道
#  （实测 1.13.4 时 glass_test 编不过、next_volume_test 有一条断言过期，
#   两处都红着，而构建一直绿灯）。
#
#  用法:
#     bash tools/run_tests.sh          # 跑全部，任一失败则整体非 0
#     SKIP_TESTS=1 bash build.sh app   # 构建时跳过测试（应急用，别当常态）
#
#  时序要求：glass_test 要读 app/build/gen 里 aapt2 生成的 R.java，
#  所以本脚本必须在 build.sh 的 [4/8] 之后调用（现在是 [5/8]，javac 之前）。
# ==========================================================================
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJ="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$PROJ"

SUITES=(
  "autocrop_test:AutoCrop 边界算法"
  "glass_test:Glass 模糊内核"
  "next_volume_test:读完接续 / 状态残留 / 渲染队列 / 缓存副本"
  "novel_test:小说编码探测 / 分章 / epub 解析 / 分页"
  "comic_source_test:漫画容器（zip / 7z / 目录）枚举与解压"
  "a11y_test:书架行的无障碍描述文案"
)

FAILED=""
TOTAL=0
START=$(date +%s)

for entry in "${SUITES[@]}"; do
  dir="${entry%%:*}"
  desc="${entry#*:}"
  TOTAL=$((TOTAL + 1))
  echo
  echo "----- [$TOTAL/${#SUITES[@]}] $desc ($dir) -----"
  if bash "$SCRIPT_DIR/$dir/run.sh"; then
    echo "----- [$TOTAL/${#SUITES[@]}] OK -----"
  else
    echo "----- [$TOTAL/${#SUITES[@]}] FAILED -----"
    FAILED="$FAILED $dir"
  fi
done

END=$(date +%s)
echo
echo "=================================================="
if [ -n "$FAILED" ]; then
  echo "❌ 测试失败:$FAILED   ($((END - START))s)"
  exit 1
fi
echo "✅ ${#SUITES[@]} 套测试全部通过   ($((END - START))s)"

# Failure propagation and native alignment are part of the build contract too.
python -B "$SCRIPT_DIR/test_build_safety.py"

# UI preset / fullscreen transport integration contracts.
python "$SCRIPT_DIR/test_ui_presets.py"

# Adaptive / monochrome / legacy launcher assets share one tested geometry.
python -B "$SCRIPT_DIR/test_launcher_icon.py"
