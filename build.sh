#!/usr/bin/env bash
# ==========================================================================
#  纯命令行 Android 构建脚本（不依赖 gradle / Android Studio）
#
#  用法: bash build.sh app          # 在项目根执行；参数是 app/ 子目录
#
#  产物: app/build/final.apk
#        ⚠️ 不是项目根下的 build/ —— 脚本会把 cwd 切进参数目录，
#        里面的 build/ 就是 app/build/。项目根的 build/ 是更早版本的
#        历史遗留目录，.gitignore 里那条 `build/` 是给它留的。
#
#  可选环境变量:
#        ANDROID_SDK   SDK 根目录（默认 /c/Android/Sdk）
#        SKIP_TESTS=1  跳过六套 PC 侧测试（应急用，等于没有护栏）
# ==========================================================================
set -eo pipefail

# 先固定脚本自身所在目录（后面会 cd 进项目目录）
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

SDK=${ANDROID_SDK:-/c/Android/Sdk}
BT="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-36/android.jar"
MIN_SDK=24

# ⚠️ TARGET_SDK 刻意停在 34，不是漏改 —— 改之前先读完这段。
#
# 编译用的 jar 是 android-36（$PLATFORM），build-tools 也是 36.0.0，
# 所以「编译口径 vs 运行口径」看着不一致，这是有意的：
#
#   · targetSdk 决定的是**系统对这台 App 施加哪一档兼容行为**。升到 35 会打开
#     Android 15 的强制 edge-to-edge：窗口不再自动为状态栏/导航栏让位，
#     本工程的界面是自绘 + 手工 inset（见 MainActivity.padContentForStatusBar /
#     applyTranslucentStatusBar），升级要重排全界面并逐页真机复核。
#   · 升到 36 还会连带一批行为变化（大屏方向策略等），本项目没有平板适配。
#   · 这个包**不上架应用商店**，没有商店的 targetSdk 下限要求，
#     所以「停在一个能跑、且已验证过的档」比「追新」划算。
#
# 什么时候该改：真要上架、或者主人明确要适配 Android 15/16 的新行为。
# 改的时候不要只改这一行 —— 先把 edge-to-edge 全界面过一遍，再跑
# tools/device_selftest.sh（必须 8/8）与 tools/device_gesture_test.sh。
TARGET_SDK=34

PROJ="$1"
# ⚠️ 量词写成 if，别写成 `[ -z "$PROJ" ] && { ...; exit 1; }`（1.24.18 踩到）。
# 在 `set -e` 下，`A && B` 里 A 失败时整条列表返回 1，某些 bash（实测 dsh-ops 自带
# 的 bash 5.3.15 / MSYS）会把它当失败命令直接退出脚本——别名就是「明明给了参数，
# `bash build.sh app` 一行输出都没有、退出码 1」，追踪也只能追到这一行前面。
if [ -z "$PROJ" ]; then
  echo "用法: bash build.sh <项目目录>"
  exit 1
fi
PROJ_ABS="$(cd "$PROJ" && pwd)"
cd "$PROJ_ABS"

if [ ! -f "$PLATFORM" ]; then echo "找不到 android.jar: $PLATFORM"; exit 1; fi

echo "=== [1/8] 清理 ==="
BUILD_DIR="$(realpath -m "$PROJ_ABS/build")"
case "$PROJ_ABS/" in "$SCRIPT_DIR/"*) ;; *) echo "拒绝清理项目外的构建目录"; exit 1 ;; esac
if [ "$BUILD_DIR" != "$PROJ_ABS/build" ]; then echo "拒绝清理重定向的构建目录"; exit 1; fi
rm -rf -- "$BUILD_DIR"
mkdir -p build/compiled build/gen build/classes build/dex
# Explicit per-build eligibility: skipped builds must never reuse an old native artifact.
export PDFTOOL_RUST_READY=0 PDFTOOL_UNRAR_READY=0

# ---- Rust 原生引擎（可选；没有 rust/ 或 cargo 时跳过）----
# 注意：rust/ 位于项目根（SCRIPT_DIR），不是 app/ 子目录（当前 cwd）
RUST_DIR="$SCRIPT_DIR/rust"
if [ -d "$RUST_DIR" ] && command -v cargo >/dev/null 2>&1; then
  echo "=== [2/8] 编译 Rust 引擎 ==="
  NDK_DIR=""
  for d in "$SDK/ndk"/*; do
    [ -d "$d" ] && NDK_DIR="$d"
  done
  if [ -z "$NDK_DIR" ]; then
    echo "    跳过：$SDK/ndk 下没有 NDK"
  else
    NDK_WIN=$(cygpath -m "$NDK_DIR" 2>/dev/null || echo "$NDK_DIR")
    SYSROOT="$NDK_WIN/toolchains/llvm/prebuilt/windows-x86_64/sysroot"
    CLANG="$NDK_WIN/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe"
    mkdir -p "$RUST_DIR/.cargo"
    cat > "$RUST_DIR/.cargo/config.toml" <<EOF
# 由 build.sh 自动生成：把 NDK 的 clang 直连给 cargo
# （不用 aarch64-linux-android24-clang.cmd —— 那层 cmd 包装会被 rustc 的引号规则搞坏）
# 只配置 aarch64（64 位）；armeabi-v7a 等 32 位目标自 1.11.0 起不再构建
[target.aarch64-linux-android]
linker = "$CLANG"
rustflags = ["-C", "link-arg=--target=aarch64-linux-android24", "-C", "link-arg=--sysroot=$SYSROOT", "-C", "link-arg=-fuse-ld=lld", "-C", "link-arg=-Wl,-z,max-page-size=16384"]
EOF
    if ! ( cd "$RUST_DIR" && cargo build --locked --release --target aarch64-linux-android ) > build/rust-build.log 2>&1; then
      cat build/rust-build.log
      echo "Rust 编译失败，停止打包（不使用旧 .so）"; exit 1
    fi
    tail -4 build/rust-build.log
    SO="$RUST_DIR/target/aarch64-linux-android/release/libpdftool_core.so"
    if [ -f "$SO" ]; then
      export PDFTOOL_RUST_READY=1
      echo "    产物: $(du -h "$SO" | cut -f1)"
    else
      echo "Rust 编译未产出 .so，停止打包"; exit 1
    fi
  fi
else
  echo "=== [2/8] 跳过 Rust（无 rust/ 目录或无 cargo）==="
fi

# ---- UnRAR 原生库（RAR4 / RAR5，1.15.2）----
# 构建失败必须停止，不能将上次残留的原生库混入本次安装包。
if [ -f "$SCRIPT_DIR/tools/build_unrar.sh" ]; then
  echo "=== [2b/8] 编译 UnRAR 原生库 ==="
  if ! bash "$SCRIPT_DIR/tools/build_unrar.sh"; then
    echo "    UnRAR 编译失败，停止打包（不使用旧 .so）"; exit 1
  fi
  export PDFTOOL_UNRAR_READY=1
fi

# ---------------------------------------------------------------
#  把 AndroidManifest 里的版本号同步进 BuildConfig.java
#
#  为什么要有这一段：BuildConfig.java 是**手写**在 src/ 里的类（不走
#  gradle，没有自动生成的 BuildConfig），它的注释一直写着「由构建脚本注入」，
#  但脚本里从来没有这一步。后果是 1.13.0 之后连着两个版本，
#  「更多 → 关于 → 版本」一直显示 v1.13.0，而 APK 实际已经是 1.13.1 / 1.13.2 ——
#  用户看到的版本号是假的。所以这里每次构建都从 manifest 重新生成，
#  单一数据源就是 app/AndroidManifest.xml 的那两行。
# ---------------------------------------------------------------
MANIFEST="AndroidManifest.xml"
MF_VER_NAME=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$MANIFEST" | sed -n '1p')
MF_VER_CODE=$(sed -n 's/.*android:versionCode="\([^"]*\)".*/\1/p' "$MANIFEST" | sed -n '1p')
if [ -z "$MF_VER_NAME" ] || [ -z "$MF_VER_CODE" ]; then
  echo "找不到 AndroidManifest.xml 里的 versionName / versionCode"; exit 1
fi
BC="src/com/rita/pdftool/BuildConfig.java"
cat > "$BC" <<EOF
package com.rita.pdftool;

/**
 * 构建信息。
 *
 * <p>⚠️ <b>这个文件由 build.sh 在每次构建时重新生成，手改会被覆盖。</b>
 * 版本号的唯一数据源是 app/AndroidManifest.xml 的 versionName / versionCode。
 *
 * <p>（原来这里是手写常量，注释说「由构建脚本注入」但脚本里根本没有这一步，
 * 结果 1.13.0 之后连着两个版本「关于 → 版本」都显示旧号。）
 */
public class BuildConfig {
    public static final String VERSION_NAME = "$MF_VER_NAME";
    public static final int VERSION_CODE = $MF_VER_CODE;
}
EOF
echo "    版本: $MF_VER_NAME ($MF_VER_CODE) -> BuildConfig.java"

echo "=== [3/8] aapt2 compile 资源 ==="
if [ -d res ]; then
  "$BT/aapt2.exe" compile --dir res -o build/res.zip
  echo "    $(find res -type f | wc -l) 个资源文件"
fi

echo "=== [4/8] aapt2 link + 生成 R.java ==="
LINK=(-o build/base.apk
      -I "$PLATFORM"
      --manifest AndroidManifest.xml
      --java build/gen
      --min-sdk-version $MIN_SDK
      --target-sdk-version $TARGET_SDK
      --auto-add-overlay)
[ -f build/res.zip ] && LINK+=(build/res.zip)
"$BT/aapt2.exe" link "${LINK[@]}"
echo "    R.java: $(find build/gen -name 'R.java' | sed -n '1p')"

echo "=== [5/8] PC 侧测试 ==="
# 为什么把测试放进构建：这些测试从写下来起就没被任何人跑过（build.sh
# 从来没提过 tools/），结果 1.13.4 实测时 glass_test 编不过、
# next_volume_test 有一条断言过期，两处都红着，而构建一直绿灯。
# 测试只有挂在「必经之路」上才有价值，放在 tools/ 里等人想起来跑＝没有。
#
# 位置讲究：必须在这里（[4/8] 之后）—— glass_test 要读 aapt2 刚生成的 R.java。
#
# 应急跳过：SKIP_TESTS=1 bash build.sh app
# ⚠️ 跳过等于没护栏，只在你明确知道自己在干什么时用。
if [ "${SKIP_TESTS:-0}" = "1" ]; then
  echo "    SKIP_TESTS=1，跳过测试（⚠️ 本次构建没有测试护栏）"
else
  bash "$SCRIPT_DIR/tools/run_tests.sh"
fi

# ---- Java API 级别守卫（1.14.10）----
SDK_W_GUARD=$(cygpath -m "$SDK" 2>/dev/null || echo "$SDK")
python "$SCRIPT_DIR/tools/check_api_level.py" "$SDK_W_GUARD" "$PROJ_ABS/src"

# ---- 发版版本口径守卫（1.24.18）----
# 为什么要有这一段：版本串在 6 处各写一份（manifest / BuildConfig / CHANGELOG /
# README / dist 使用说明 / dist 里的 apk 文件名），全靠手改。这个脚本只回答
# 一个问题：「这次要发的版本号，是不是所有地方都一样」。
#
# ⚠️ 它**不检查文档正文是否过期** —— 那需要人读。它能挡的是「版本改了、
#    README 忘了改」这类机械错误。
#
# 注意：**这一步是预检**，里面没有 dist 里的 apk（打包在 [8/8] 才发生），
#      所以脚本在这里以 `--no-apk` 运行，只核对查得到的五处。
#      发版是人工动作：把 final.apk 拷进 dist/、跑 make_sha256.py 之后，
#      再用不带参数的 `python tools/check_release.py` 核一次完整六处。
echo "=== [5/8] 发版版本口径（预检） ==="
python "$SCRIPT_DIR/tools/check_release.py" --no-apk || {
  echo "    ⚠️ 版本口径不一致（见上）。这不会阻止构建产物，但发版前必须对齐。"
  if [ "${SKIP_TESTS:-0}" != "1" ]; then
    echo "    （SKIP_TESTS=1 可跳过；当前未跳过，按不一致处理）"
    exit 1
  fi
}

# ---- Rust 侧单测（1.14.10 新增）----
# 为什么挂在这里：blit 的 memcpy 快路径是「看不出对错」的优化，
# 靠人眼看图验不了（红蓝对调在灰度页面上不明显）。PC 侧 cargo test 几秒就完。
if [ -d "$RUST_DIR" ] && command -v cargo >/dev/null 2>&1; then
  echo "=== [5/8] Rust 单测 ==="
  # ⚠️ 只跑集成测试（--test blit_test），不能裸跑 `cargo test`：
  # 那会连带编译 lib test，而 lib 里 extern "C" 链接 jnigraphics（Android NDK 专有），
  # PC 上 linker 找不到 -ljnigraphics，整个测试阶段会红。
  #
  # 1.14.11 起补两条（L4 / M6）：
  #   · pdf_shell_test —— 外壳识别与 startxref 溢出的边界（18 条）
  #   · outline_test   —— 大纲遍历、防环、深度/条目上限（7 条）
  # destination_test 使用真实 PDF 和生产目的地解析器。
  for T in blit_test pdf_shell_test outline_test destination_test gif_attachment_test; do
    echo "  --- $T ---"
    if ! ( cd "$RUST_DIR" && cargo test --locked --quiet --test "$T" ) > "build/rust-$T.log" 2>&1; then
      cat "build/rust-$T.log"
      echo "Rust 测试失败：$T，停止打包"; exit 1
    fi
    cat "build/rust-$T.log"
  done
fi

echo "=== [6/8] javac 编译 ==="
# 第三方 jar（1.15.0）：漫画 7z 容器解码
#   commons-compress（7z，Apache-2.0）+ xz（LZMA，Public Domain）+ commons-io（Apache-2.0）
# 只影响 Java 编译期与 d8 输入，不改动 Rust 侧。
python "$SCRIPT_DIR/tools/prepare_libvlc.py" build/libvlc
VLC_JAR=$(cygpath -m "$PROJ_ABS/build/libvlc/classes.jar" 2>/dev/null || echo "$PROJ_ABS/build/libvlc/classes.jar")
JARCP=";$VLC_JAR"
if [ -d "$SCRIPT_DIR/libs" ]; then
  for j in "$SCRIPT_DIR"/libs/*.jar; do
    [ -f "$j" ] || continue
    JP=$(cygpath -m "$j" 2>/dev/null || echo "$j")
    JARCP="$JARCP;$JP"
  done
fi
SRCS=$(find src build/gen -name "*.java" 2>/dev/null | tr '\n' ' ')
COUNT=$(echo "$SRCS" | wc -w)
# ⚠️ --release 8（1.14.10 / M8）：不写的话，用 JDK 17 会编出 class 版本 61，
# d8 的 --min-api 24 只做语法脱糖，不负责降 class 版本；换台机器用别的 JDK
# 还可能产出不同字节码。锁到 8 才有确定性。
#
# 注意：--release 8 会让 JDK 的 -Xlint 不再提示「用了高版本 Android API」——
# 那件事本来就不归 javac 管，由 tools/check_api_level.py 负责（见 [5/8]）。
# 混合 classpath 内嵌分号时 MSYS 可能不转换 /c/...，先显式转成 Windows 路径。
PLATFORM_CP=$(cygpath -m "$PLATFORM" 2>/dev/null || echo "$PLATFORM")
javac --release 8 -encoding UTF-8 -Xlint:cast,fallthrough,try,finally -Xlint:-deprecation -cp "$PLATFORM_CP$JARCP" -d build/classes $SRCS
echo "    $COUNT 个 java -> $(find build/classes -name '*.class' | wc -l) 个 class"
python -B "$SCRIPT_DIR/tools/check_bytecode_api.py" "$SDK_W_GUARD" "$PROJ_ABS/build/classes" "$PROJ_ABS/src"

echo "=== [7/8] Android lint（资源层 NewApi）==="
# 分工说明见 tools/make_lint_project.py 的注释：lint 在本工程只覆盖 res/ 与清单，
# Java 那半边由上一段的 check_api_level.py 负责。
LINT="$SDK/cmdline-tools/latest/bin/lint.bat"
if [ -f "$LINT" ]; then
  python "$SCRIPT_DIR/tools/make_lint_project.py" "$PROJ_ABS" "$SDK" build/lint-project.xml
  if ! "$LINT" --project build/lint-project.xml --check NewApi --exitcode --text stdout; then
    echo "    ❌ 资源层有 minSdk 不兼容的属性（见上）"
    exit 1
  fi
else
  echo "    ⚠️ 未找到 lint.bat，跳过资源层检查"
fi

echo "=== [8/8] d8 + 打包 + 签名 ==="
# 先把 javac 的输出合成一个输入包，避免逐个传 class 路径超过 cmd.exe 命令长度上限。
jar --create --file build/classes-input.jar -C build/classes .
# 把 libs/*.jar 一并喂给 d8：jar 里的 class 会被 dex 进去，运行时不需要额外加载器。
JARS=""
if [ -d "$SCRIPT_DIR/libs" ]; then
  for j in "$SCRIPT_DIR"/libs/*.jar; do
    [ -f "$j" ] || continue
    JARS="$JARS $(cygpath -m "$j" 2>/dev/null || echo "$j")"
  done
fi
"$BT/d8.bat" --release --min-api $MIN_SDK --lib "$PLATFORM" --output build/dex build/classes-input.jar "$VLC_JAR" $JARS

SCRIPT_DIR_LOCAL="$SCRIPT_DIR"
python "$SCRIPT_DIR_LOCAL/pack.py" "$PROJ_ABS"

echo
echo "================== 构建完成 =================="
ls -la build/final.apk
"$BT/apksigner.bat" verify --print-certs build/final.apk > build/signature-check.log 2>&1
sed -n '1,3p' build/signature-check.log
