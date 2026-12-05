#!/usr/bin/env bash
# ==========================================================================
#  AutoCrop 边界算法的 PC 侧验证
#
#  直接编译并运行生产代码 AutoCrop.java（不是复制一份算法），
#  只是借 android.jar 提供 android.graphics.Bitmap 的类型定义。
#  Bitmap 只被 detect(Bitmap) 那个重载用到，我们不调它，
#  所以整套东西在普通 JVM 上能跑。
#
#  用法: bash tools/autocrop_test/run.sh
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

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

# ---- 跨平台 classpath（1.14.10 修）----
# Windows 的 java.exe 用 ';' 作分隔符，也不认 MSYS 的 /c/... 形式。
# 之前把 PLATFORM 和 OUT 用冒号拼成 classpath，导致编译能过、运行时全部 ClassNotFoundException
# （javac 的 -cp 只有一个路径，MSYS 会自动转成 C:/...，所以编译看不出问题）。
# 断言一条没动，只修分隔符与路径形态。
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    SEP=';'
    PLATFORM="$(cygpath -m "$PLATFORM")"
    OUT="$(cygpath -m "$OUT")" ;;
  *)
    SEP=':' ;;
esac
CP="$PLATFORM$SEP$OUT"

echo "=== 编译（生产代码 + 测试）==="
javac -encoding UTF-8 -nowarn -cp "$PLATFORM" -d "$OUT" \
      "$PROJ/app/src/com/rita/pdftool/AutoCrop.java" \
      "$SCRIPT_DIR/AutoCropTest.java"

echo "=== 运行 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.AutoCropTest
