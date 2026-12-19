#!/usr/bin/env bash
# ==========================================================================
#  漫画容器三件套（zip / 7z / 目录）的 PC 侧测试（1.24.18）
#
#  为什么要有这一套：1.24.18 之前的评审点名了「漫画容器当前没有 PC 侧测试」——
#  ComicSource 的类注释第一条就写着「不碰 Android 位图 API……这样 ComicIndex 与
#  容器实现能在 PC 上单独测（JVM 里有 java.util.zip）」，但那句话从写下来
#  那天起就没有兑现，等于只是承诺。护栏缺口正好在这里：
#    · 排序错一页 → 漫画阅读顺序全乱，肉眼验收要逐页看才可能发现
#    · 垃圾条目没滤 → 页数虚高，缩略图里冒出 Thumbs.db 的黑块
#    · GBK 包名回落坏掉 → Windows 打的包整本变问号，只能靠用户报障
#  这三条在真机上都是「看起来能用但内容不对」，正是最该机器守的一类。
#
#  测什么：见 ComicSourceTest.java 的类注释（15 组用例、70+ 条断言）。
#
#  ⚠️ 为什么这里要挂 android.jar：ComicSource 本身零 Android 依赖，
#     但它调 Util.isComicContainerName，而 Util 又牵着 Prefs / MainActivity / R。
#     和 glass_test 一样，这些只为「让编译器找到符号」，运行期基本不碰；
#     MainActivity 用 tools/teststubs 的桩，R 用 next_volume_test 的桩。
#
#  ⚠️ RAR 那份不在范围内：它要加载原生 libunrar_jni.so，PC 上必然
#     AVAILABLE=false。本测试只验「缺库时给出可读文案，而不是
#     UnsatisfiedLinkError」——那才是用户真正会看到的东西。
#
#  用法: bash tools/comic_source_test/run.sh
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

# ---- 跨平台 classpath ----
# Windows 的 java.exe 用 ';' 作分隔符，也不认 MSYS 的 /c/... 形式。
# 写成冒号拼出来的 classpath 会「编译能过、运行时全 ClassNotFoundException」，
# 这个坑 1.14.10 在 autocrop_test 里已经踩过一次，照抄修好的写法。
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    SEP=';'
    PLATFORM="$(cygpath -m "$PLATFORM")"
    OUT="$(cygpath -m "$OUT")"
    JARS_G="$(cygpath -m "$PROJ/libs/commons-compress-1.26.2.jar");$(cygpath -m "$PROJ/libs/xz-1.10.jar");$(cygpath -m "$PROJ/libs/commons-io-2.16.1.jar")"
    ;;
  *)
    SEP=':'
    JARS_G="$PROJ/libs/commons-compress-1.26.2.jar:$PROJ/libs/xz-1.10.jar:$PROJ/libs/commons-io-2.16.1.jar"
    ;;
esac
CP="$PLATFORM$SEP$OUT$SEP$JARS_G"

echo "=== 编译（生产代码 + 测试）==="
# 生产代码只列这一套真要碰的：ComicSource 四件套 + 它们的依赖链。
# ⚠️ 一旦哪天有人往这些类里塞 android.graphics.*，这里会当场编译失败 —— 那是护栏。
javac -encoding UTF-8 -nowarn -cp "$PLATFORM$SEP$JARS_G" -d "$OUT" \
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
      "$PROJ/app/src/com/rita/pdftool/Debug.java" \
      "$PROJ/app/src/com/rita/pdftool/UnrarBridge.java" \
      "$PROJ/app/src/com/rita/pdftool/ComicSource.java" \
      "$PROJ/app/src/com/rita/pdftool/ZipComicSource.java" \
      "$PROJ/app/src/com/rita/pdftool/SevenZComicSource.java" \
      "$PROJ/app/src/com/rita/pdftool/FolderComicSource.java" \
      "$PROJ/app/src/com/rita/pdftool/RarComicSource.java" \
      "$SCRIPT_DIR/ComicSourceTest.java"

echo "=== 运行 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.ComicSourceTest