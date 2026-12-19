#!/usr/bin/env bash
# ==========================================================================
#  小说数据层 + 分页器的 PC 侧测试（1.23.0）
#
#  与 autocrop_test 同一套做法：**直接编译并运行生产代码**，不挂 Android SDK、
#  不需要设备。之所以能这样，是因为这两个类刻意零 Android 依赖
#  （NovelSource / TxtNovelSource / EpubNovelSource / NovelPagerLayout）。
#
#  测什么：
#    NovelSourceTest —— 编码探测（UTF-8 / GBK / BOM）、分章、epub 解析、XHTML 抽取
#    NovelPagerTest  —— 分页边界、拼接无损、避头尾禁则、英文整词不拆
#
#  为什么这两件必须测：编码猜错 = 整本乱码，分页算错 = 读者少读一段，
#  两者在真机上都要逐页读才可能发现，肉眼验收成本极高。
#
#  用法: bash tools/novel_test/run.sh
# ==========================================================================
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJ="$(cd "$SCRIPT_DIR/../.." && pwd)"

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

SRC="$PROJ/app/src/com/rita/pdftool"

echo "=== 编译（小说数据层 + 分页器 + 测试）==="
# ⚠️ 不挂 android.jar：这四个生产类**不许**引 android.*。
# 一旦哪天有人往里塞了个 android.util.Log，这里会当场编译失败 —— 这是护栏，不是巧合。
javac -encoding UTF-8 -nowarn -d "$OUT" \
      "$SRC/NovelCharacters.java" \
      "$SCRIPT_DIR/ReaderExtrasTest.java" \
      "$SRC/EpubEntities.java" \
      "$SRC/NovelSource.java" \
      "$SRC/NovelTextCleaner.java" \
      "$SRC/TxtNovelSource.java" \
      "$SCRIPT_DIR/NovelTextCleanerTest.java" \
      "$SRC/EpubNovelSource.java" \
      "$SRC/NovelPagerLayout.java" \
      "$SRC/NovelPaper.java" \
      "$SCRIPT_DIR/NovelPaperTest.java" \
      "$SRC/NovelChapterFlow.java" \
      "$SCRIPT_DIR/NovelChapterFlowTest.java" \
      "$SCRIPT_DIR/NovelSourceTest.java" \
      "$SCRIPT_DIR/EpubRegressionTest.java" \
      "$SCRIPT_DIR/NovelPagerTest.java"

echo
echo "=== 运行：数据层（编码 / 分章 / epub）==="
java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.NovelSourceTest

echo
echo "=== 运行：分页器（边界 / 拼接无损）==="
java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.NovelPagerTest
echo
echo "=== 运行：连续跨章和阅读方式切换 ==="
java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.NovelChapterFlowTest

echo
echo "=== 运行：小说纸面配色与保存键 ==="
java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.NovelPaperTest

echo
echo "=== 运行：TXT 手动编码 ==="
java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.ReaderExtrasTest

java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.EpubRegressionTest

echo
echo "=== 运行：TXT 正文净化规则 ==="
java -Dfile.encoding=UTF-8 -cp "$OUT" com.rita.pdftool.NovelTextCleanerTest
