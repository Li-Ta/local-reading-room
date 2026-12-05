#!/usr/bin/env bash
# ==========================================================================
#  编译 UnRAR 7.1.6 + JNI 桥 -> third_party/unrar/out/arm64-v8a/libunrar_jni.so
#
#  为什么不用 CMake/ndk-build：本工程只有一条 build.sh 管线，
#  多一个构建系统就多一份要维护的版本漂移。这里就是一条 clang++ 命令。
#
#  ⚠️ 源码补丁：os.hpp 的 USE_LUTIMES 在 Android 上关闭（bionic 没有 lutimes），
#  补丁随源码一起放在 third_party/unrar/os.hpp，重新解包时会被覆盖，注意。
# ==========================================================================
set -eo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_SDK:-/c/Android/Sdk}"
if [ -n "$ANDROID_NDK" ]; then
  NDK="$ANDROID_NDK"
else
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | tail -1)"
fi
if [ -z "$NDK" ]; then
  echo "!! 找不到 NDK（设置 ANDROID_NDK 或 ANDROID_SDK）"; exit 1
fi
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
CXX="$BIN/aarch64-linux-android24-clang++.cmd"
[ -f "$CXX" ] || CXX="$BIN/aarch64-linux-android24-clang++"
if [ ! -f "$CXX" ]; then
  echo "!! 找不到 clang++: $CXX"; exit 1
fi

SRC="$ROOT/third_party/unrar"
JNI="$ROOT/third_party/unrar-jni/unrar_jni.cpp"
OUT="$ROOT/third_party/unrar/out/arm64-v8a"
# 传给 Windows 版 clang 的路径必须是盘符形态（D:/...），否则 -I 会被忽略
SRC_M="$(cygpath -m "$SRC" 2>/dev/null || echo "$SRC")"
JNI_M="$(cygpath -m "$JNI" 2>/dev/null || echo "$JNI")"
OUT_M="$(cygpath -m "$OUT" 2>/dev/null || echo "$OUT")"
SO="$OUT/libunrar_jni.so"

# 增量：所有源码都比 .so 旧就跳过（首次约 35s）
if [ -f "$SO" ]; then
  NEWER="$(find "$SRC" "$JNI" "$ROOT/tools/build_unrar.sh" \( -name '*.cpp' -o -name '*.hpp' -o -name '*.h' -o -name '*.sh' \) -newer "$SO" -print -quit)"
  if [ -z "$NEWER" ]; then
    if python "$ROOT/tools/check_native_alignment.py" "$SO"; then
      echo "    UnRAR 原生库已是最新，跳过"
      exit 0
    fi
    echo "    旧库不是 16 KB ELF，重新构建"
  fi
fi

mkdir -p "$OUT"
# 与 unrar/makefile 的 lib 目标同一份对象清单（OBJECTS + LIB_OBJ）
OBJS="rar strlist strfn pathfn smallfn global file filefn filcreat archive arcread unicode \
system crypt crc rawread encname resource match timefn rdwrfn consio options errhnd rarvm \
secpassword rijndael getbits sha1 sha256 blake2s hash extinfo extract volume list find unpack \
headers threadpool rs16 cmddata ui largepage filestr scantree dll qopen"
SRCS=""
for o in $OBJS; do SRCS="$SRCS $SRC_M/$o.cpp"; done

echo "    编译 UnRAR + JNI（arm64-v8a）..."
"$CXX" -O2 -std=c++11 -fPIC -fexceptions -frtti -fvisibility=hidden -ffunction-sections -fdata-sections -shared -static-libstdc++ \
  -DRARDLL -D_UNIX -D_FILE_OFFSET_BITS=64 -D_LARGEFILE_SOURCE -DRAR_SMP \
  -I"$SRC_M" $SRCS "$JNI_M" -o "$OUT_M/libunrar_jni.so" -llog \
  -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
# https://developer.android.com/guide/practices/page-sizes
python "$ROOT/tools/check_native_alignment.py" "$SO"
echo "    -> $(ls -l "$SO" | awk '{print $5}') bytes"
