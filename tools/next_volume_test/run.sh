#!/usr/bin/env bash
# ==========================================================================
#  「读完自动接下一卷」核心逻辑的 PC 侧验证
#
#  直接编译并运行生产代码 Util.siblingPdf（不是复制一份逻辑来测）。
#  siblingPdf 只用 java.io.File + naturalCompare，不碰 Android API，
#  所以普通 JVM 上能跑，不需要模拟器。
#
#  ⚠️ 只编 Util.java + Prefs.java 两个生产文件，不整包编 ——
#  整包会因为 aapt2 生成的 R.java 不在 classpath 上而报上百个「找不到符号」。
#  测试用的 R 桩放在本目录（tools/next_volume_test/R.java），
#  生产构建不会用到它。
#
#  用法: bash tools/next_volume_test/run.sh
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

echo "=== 编译（生产代码 Util + Prefs，加 R 桩和测试）==="
javac -encoding UTF-8 -nowarn -cp "$PLATFORM" -d "$OUT" \
      "$SCRIPT_DIR/R.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelPaper.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelTypography.java" \
      "$PROJ/app/src/com/rita/pdftool/Prefs.java" \
      "$PROJ/app/src/com/rita/pdftool/UiPreset.java" \
      "$SCRIPT_DIR/UiPresetTest.java" \
      "$PROJ/app/src/com/rita/pdftool/ReaderChapters.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoCompletion.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoSeek.java" \
      "$PROJ/app/src/com/rita/pdftool/ScanCache.java" \
      "$SCRIPT_DIR/ReaderChromeTest.java" \
      "$PROJ/app/src/com/rita/pdftool/RenderQueue.java" \
      "$PROJ/app/src/com/rita/pdftool/ThumbQueue.java" \
      "$PROJ/app/src/com/rita/pdftool/ImageHeaderProbe.java" \
      "$PROJ/app/src/com/rita/pdftool/ComicAnimScheduler.java" \
      "$PROJ/app/src/com/rita/pdftool/FileStatCache.java" \
      "$SCRIPT_DIR/ThumbQueueTest.java" \
      "$SCRIPT_DIR/ComicAnimSchedulerTest.java" \
      "$PROJ/app/src/com/rita/pdftool/AutoScroller.java" \
      "$PROJ/app/src/com/rita/pdftool/BackupFormat.java" \
      "$PROJ/app/src/com/rita/pdftool/BookRelink.java" \
      "$PROJ/app/src/com/rita/pdftool/ImageFolder.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelCharacters.java" \
      "$PROJ/app/src/com/rita/pdftool/EpubEntities.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelSource.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelTextCleaner.java" \
      "$PROJ/app/src/com/rita/pdftool/TxtNovelSource.java" \
      "$PROJ/app/src/com/rita/pdftool/EpubNovelSource.java" \
      "$PROJ/app/src/com/rita/pdftool/Util.java" \
      "$SCRIPT_DIR/NextVolumeTest.java" \
      "$SCRIPT_DIR/PrefsKeyTest.java" \
      "$SCRIPT_DIR/DocSwitchStateTest.java" \
      "$SCRIPT_DIR/RenderQueueTest.java" \
      "$SCRIPT_DIR/ResetDefaultsTest.java" \
      "$SCRIPT_DIR/ProgressTest.java" \
      "$SCRIPT_DIR/CacheCopyTest.java" \
      "$SCRIPT_DIR/CanonicalPathTest.java" \
      "$SCRIPT_DIR/ExcludeGuardTest.java" \
      "$SCRIPT_DIR/BackupJsonTest.java" \
      "$SCRIPT_DIR/BackupRoundTripTest.java" \
      "$SCRIPT_DIR/AutoScrollTest.java" \
      "$SCRIPT_DIR/RemovedFeaturesTest.java" \
      "$PROJ/app/src/com/rita/pdftool/LibrarySearch.java" \
      "$PROJ/app/src/com/rita/pdftool/NovelSort.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoFormats.java" \
      "$PROJ/app/src/com/rita/pdftool/ReadOrderStore.java" \
      "$PROJ/app/src/com/rita/pdftool/ReaderProgress.java" \
      "$SCRIPT_DIR/ReaderRecoveryTest.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoBackup.java" \
      "$SCRIPT_DIR/VideoBackupTest.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoPrefs.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoDirectory.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoHistory.java" \
      "$PROJ/app/src/com/rita/pdftool/HomeResumePins.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoHistorySnapshot.java" \
      "$PROJ/app/src/com/rita/pdftool/LocalDocuments.java" \
      "$PROJ/app/src/com/rita/pdftool/VideoFolderBlocks.java" \
      "$PROJ/app/src/com/rita/pdftool/PdfGrouping.java" \
      "$PROJ/app/src/com/rita/pdftool/ShelfSwipeOrder.java" \
      "$SCRIPT_DIR/ShelfSwipeOrderTest.java" \
      "$SCRIPT_DIR/EpubCoverTest.java" \
      "$SCRIPT_DIR/LibraryReliabilityTest.java" \
      "$PROJ/app/src/com/rita/pdftool/LibraryCheck.java" \
      "$PROJ/app/src/com/rita/pdftool/DuplicateRemoval.java" \
      "$PROJ/app/src/com/rita/pdftool/DuplicateBatch.java" \
      "$PROJ/app/src/com/rita/pdftool/OriginalRemoval.java" \
      "$PROJ/app/src/com/rita/pdftool/ResourceSearch.java" \
      "$SCRIPT_DIR/LibraryCheckTest.java" \
      "$SCRIPT_DIR/ImageFolderTest.java"

echo "=== 运行：读完自动接下一卷 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.NextVolumeTest

echo
echo "=== 运行：按文档设置的键隔离 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" PrefsKeyTest

echo
echo "=== 运行：换文档状态残留（1.9.8 修的三处）==="
java -Dfile.encoding=UTF-8 -cp "$CP" DocSwitchStateTest

echo
echo "=== 运行：渲染队列优先级（1.10.0 修「滑快了加载不过来」）==="
java -Dfile.encoding=UTF-8 -cp "$CP" RenderQueueTest

echo
echo "=== 运行：缓存副本不当作「下一卷」（1.10.1）==="
java -Dfile.encoding=UTF-8 -cp "$CP" CacheCopyTest

echo
echo "=== 运行：恢复默认设置的白名单完整性（1.13.5）==="
java -Dfile.encoding=UTF-8 -cp "$CP" ResetDefaultsTest

echo
echo "=== 运行：路径规范化（1.14.17）==="
java -Dfile.encoding=UTF-8 -cp "$CP" CanonicalPathTest

echo
echo "=== 运行：排除目录的保护判据（1.14.18）==="
java -Dfile.encoding=UTF-8 -cp "$CP" ExcludeGuardTest

echo
echo "=== 运行：备份 JSON 格式（1.14.19）==="
java -Dfile.encoding=UTF-8 -cp "$CP" BackupJsonTest

echo
echo "=== 运行：自动滚动时间轴（1.14.23）==="
java -Dfile.encoding=UTF-8 -cp "$CP" AutoScrollTest

echo
echo "=== 运行：读完判定与百分比一致性（1.14.13）==="
java -Dfile.encoding=UTF-8 -cp "$CP" ProgressTest

echo
echo "=== 运行：已删功能的回归守卫（1.20.0）==="
java -Dfile.encoding=UTF-8 -cp "$CP" RemovedFeaturesTest

echo
echo "=== 运行：图片文件夹的枚举与判定（1.21.0）==="
java -Dfile.encoding=UTF-8 -cp "$CP" ImageFolderTest

echo
echo "=== 运行：书库可靠性与 2 万条搜索 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.LibraryReliabilityTest

echo
echo "=== 运行：四个书架的逐级横滑 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.ShelfSwipeOrderTest

echo
echo "=== 运行：EPUB 封面提取（1.24.19）==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.EpubCoverTest

java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.BackupRoundTripTest

java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.UiPresetTest

java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.ReaderChromeTest

echo
echo "=== 运行：缩略图 LIFO 队列与首图快路径 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.ThumbQueueTest

echo
echo "=== 运行：漫画内联动图调度状态机 ==="
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.ComicAnimSchedulerTest

java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.VideoBackupTest

java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.ReaderRecoveryTest
java -Dfile.encoding=UTF-8 -cp "$CP" com.rita.pdftool.LibraryCheckTest
