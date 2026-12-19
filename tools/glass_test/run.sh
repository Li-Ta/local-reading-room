#!/usr/bin/env bash
# ==========================================================================
#  Glass.boxBlur 模糊内核的 PC 侧验证
#
#  直接编译并运行生产代码 Glass.java（不是复制一份算法），
#  只是借 android.jar 提供 android.content.Context / Bitmap / Interpolator
#  这些类型的定义。boxBlur 只吃 int[]，一个 android 类都没碰，
#  所以整套东西在普通 JVM 上能跑。
#
#  Glass.tint() 要调 Palette.dark()，而 Palette 取色要用 R.color.*，
#  所以连带编上 Palette.java / Prefs.java / R.java（都是纯类型依赖，
#  运行期一次都不会被调用）。R.java 是构建产物，需先跑过一次 build.sh。
#
#  ⚠️ 还必须带 Util.java：Prefs.isTransientPath() 里调了
#  Util.isCacheCopyName()（1.10.1 加的），少了它就是
#  「找不到符号: 方法 isCacheCopyName(String)」——
#  这套测试从那时起就编不过了，只是一直没人跑，也就没人发现。
#  Util 又引用了 MainActivity.REQ_STORAGE_PERM，用 tools/teststubs 的桩补。
#
#  用法: bash tools/glass_test/run.sh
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
  echo "先跑一次构建生成 R.java:  cd app && bash ../build.sh ."
  exit 1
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
      "$PROJ/app/src/com/rita/pdftool/Palette.java" \
      "$PROJ/app/src/com/rita/pdftool/UiPreset.java" \
      "$PROJ/app/src/com/rita/pdftool/Glass.java" \
      "$SCRIPT_DIR/GlassMathTest.java"

echo "=== 运行 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.GlassMathTest
