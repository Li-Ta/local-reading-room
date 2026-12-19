#!/usr/bin/env bash
# ==========================================================================
#  列表行无障碍描述的 PC 侧测试（1.24.18）
#
#  为什么单独一套：TalkBack 念错的时候界面看起来完全正常 —— 只有真正
#  依赖它的人会碰到，写代码的人永远看不见。拼句规则、「✓」与「·」的替换、
#  多选态是否念出「已选中」，全是纯字符串逻辑，在 PC 上几毫秒跑完，
#  没有任何理由不守。
#
#  ⚠️ 这里只验拼句。有一条 PC 上验不了、只能靠 code review 守的：
#     子控件必须标 IMPORTANT_FOR_ACCESSIBILITY_NO，否则 TalkBack 会把
#     封面、书名、副标题逐个念一遍，整行描述形同虚设。
#
#  用法: bash tools/a11y_test/run.sh
# ==========================================================================
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJ="$(cd "$SCRIPT_DIR/../.." && pwd)"

SDK=${ANDROID_SDK:-/c/Android/Sdk}
PLATFORM="$SDK/platforms/android-36/android.jar"
[ -f "$PLATFORM" ] || PLATFORM="$SDK/platforms/android-35/android.jar"
if [ ! -f "$PLATFORM" ]; then
  echo "找不到 android.jar，先设置 ANDROID_SDK"; exit 1
fi

R_JAVA="$PROJ/app/build/gen/com/rita/pdftool/R.java"
if [ ! -f "$R_JAVA" ]; then
  echo "找不到 $R_JAVA"
  echo "先跑一次构建生成 R.java:  bash build.sh app"
  exit 1
fi

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    SEP=';'
    PLATFORM="$(cygpath -m "$PLATFORM")"
    OUT="$(cygpath -m "$OUT")" ;;
  *)
    SEP=':' ;;
esac
CP="$PLATFORM$SEP$OUT"

# ⚠️ 只编 Util + 它的依赖链，**不编 HomeView**：HomeView 挂着整套 Android UI
# （LinearLayout / ListView / R.layout…），PC 上编不进去。所以 1.24.18 把
# 「书名 + 副标题 + 选中态」的拼句逻辑放进了 Util.rowDesc —— 那里是纯字符串，
# 才有资格被 PC 测试守。三个书架的 View 都调它，改坏一处这里就红。
echo "=== 编译（生产代码 Util + 拼句逻辑）==="
javac -encoding UTF-8 -nowarn -cp "$PLATFORM" -d "$OUT" \
      "$R_JAVA" \
      "$PROJ/tools/teststubs/MainActivity.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelPaper.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelTypography.java" \
      "$PROJ/app/src/com/rita/pdftool/Prefs.java" \
      "$PROJ/app/src/com/rita/pdftool/BackupFormat.java" \
      "$PROJ/app/src/com/rita/pdftool/BookRelink.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelCharacters.java" \
      "$PROJ/app/src/com/rita/pdftool/EpubEntities.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelSource.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelTextCleaner.java" \
      "$PROJ/app/src/com/rita/pdftool/TxtNovelSource.java" \
      "$PROJ/app/src/com/rita/pdftool/EpubNovelSource.java" \
      "$PROJ/app/src/com/rita/pdftool/Util.java" \
      "$PROJ/app/src/com/rita/pdftool/ImageFolder.java" \
      "$SCRIPT_DIR/A11yTextTest.java"

echo "=== 运行 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.A11yTextTest