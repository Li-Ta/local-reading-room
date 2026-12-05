"""把 d8 产物 dex + Rust 原生库塞进 aapt2 的 base.apk，zipalign 后签名。

Rust 库说明：
  rust/target/<target>/release/libpdftool_core.so 会被放进 APK 的
  lib/<abi>/ 目录。若 Rust 产物不存在（比如只改 Java 时），构建照常完成，
  只是没有原生引擎（App 会自动回退到系统 PdfRenderer）。
"""
import zipfile, os, sys, shutil, subprocess
from tools.check_native_alignment import validate_elf

PROJ = sys.argv[1]
BUILD = os.path.join(PROJ, "build")
SDK = os.environ.get("ANDROID_SDK", r"C:\Android\Sdk")
BT = os.path.join(SDK, "build-tools", "36.0.0")

base = os.path.join(BUILD, "base.apk")
unsig = os.path.join(BUILD, "unsigned.apk")
aligned = os.path.join(BUILD, "aligned.apk")
final = os.path.join(BUILD, "final.apk")

# Rust 目标三元组 -> APK 里的 ABI 目录名
# 自 1.11.0 起只发 64 位 ARM（arm64-v8a），32 位 armv7 与 x86 全家均已移除。
# 不要往回加条目：加回来就等于把 32 位 so 重新塞进包，体积翻倍。
ABI_MAP = {
    "aarch64-linux-android": "arm64-v8a",
}

# APK 里允许出现的唯一 ABI（防御用：任何别的 ABI 一律让构建失败）
ALLOWED_ABI = "arm64-v8a"


def run(cmd):
    r = subprocess.run(cmd, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    if r.returncode != 0:
        print("  !", " ".join(str(c) for c in cmd[:2]),
              (r.stdout or "")[-400:], (r.stderr or "")[-400:])
    return r.returncode == 0


def collect_native():
    """找出所有已编译的 Rust .so，返回 [(apk_path, disk_path), ...]

    rust/ 位于项目根。构建时若从 app/ 子目录调用（build.sh 的默认布局），
    PROJ 就是 app/，需要往上一级找；若 PROJ 已是项目根，则直接用。
    """
    out = []
    candidates = [
        os.path.join(PROJ, "rust", "target"),                    # PROJ 是项目根
        os.path.join(PROJ, "..", "rust", "target"),              # PROJ 是 app/
    ]
    rust_dir = None
    for c in candidates:
        c = os.path.normpath(c)
        if os.path.isdir(c):
            rust_dir = c
            break
    if rust_dir is not None and os.environ.get("PDFTOOL_RUST_READY") != "0":
        reject_stale_abis(rust_dir)
        for triple, abi in ABI_MAP.items():
            so = os.path.join(rust_dir, triple, "release", "libpdftool_core.so")
            if os.path.exists(so):
                out.append(("lib/%s/libpdftool_core.so" % abi, so))
    # UnRAR（RAR4/RAR5，1.15.2）：固定 arm64-v8a 产物
    root = os.path.dirname(os.path.normpath(PROJ)) if os.path.basename(os.path.normpath(PROJ)) == "app" else PROJ
    unrar = os.path.join(root, "third_party", "unrar", "out", ALLOWED_ABI, "libunrar_jni.so")
    if os.path.exists(unrar) and os.environ.get("PDFTOOL_UNRAR_READY") != "0":
        out.append(("lib/%s/libunrar_jni.so" % ALLOWED_ABI, unrar))
    return out


def find_llvm_strip():
    """在 $SDK/ndk/* 里找 llvm-strip；找不到返回 None（构建照常，不做 strip）。"""
    ndk_root = os.path.join(SDK, "ndk")
    if not os.path.isdir(ndk_root):
        return None
    for name in sorted(os.listdir(ndk_root), reverse=True):
        p = os.path.join(ndk_root, name, "toolchains", "llvm", "prebuilt",
                         "windows-x86_64", "bin", "llvm-strip.exe")
        if os.path.isfile(p):
            return p
    return None


def strip_natives(natives):
    """对 .so 做一次 strip（--strip-unneeded），返回新的 [(apk_path, disk)]。

    ⚠️ 为什么不直接在原产物上 strip：
      Rust 的 .so 每次 cargo 构建都会重出，strip 与否只影响这一次；
      但 **strip 掉源文件上的调试符号是不可逆的**，下次要查崩溃栈时就没得用了。
      所以一律 copy 到 build/stripped/ 再 strip，源产物保持原样。

    ⚠️ 为什么值得做（2026-11-21 实测）：
      · libpdftool_core.so  4,075,872 → 4,075,864（**只省 8 字节**，本来就是 strip 过的）
      · libunrar_jni.so       969,824 →   726,544（**省 243,280 字节，约 25%**）
      UnRAR 那份是自家 clang 编出来的，带完整符号表。APK 里 4% 的体积差就是它。
      所以这里对两个都跑一遍 —— 对已经 strip 过的那份是幂等的，不值得写特例。

    ⚠️ strip 只删符号表，不改代码段；但**第一次引入时要跑一次真机回归**
      （RAR 打开一本、Rust 渲染一本），确认没动到动态符号。
    """
    strip = find_llvm_strip()
    if strip is None:
        print("    strip: 未找到 llvm-strip（$ANDROID_SDK/ndk/*），跳过")
        return natives

    out = []
    for apk_path, disk in natives:
        name = os.path.basename(disk)
        dst_dir = os.path.join(BUILD, "stripped", apk_path.split("/")[1])
        os.makedirs(dst_dir, exist_ok=True)
        dst = os.path.join(dst_dir, name)
        try:
            shutil.copy(disk, dst)
        except OSError as e:
            print("    strip: 复制 %s 失败（%s），用原文件" % (name, e))
            out.append((apk_path, disk))
            continue
        before = os.path.getsize(dst)
        if not run([strip, "--strip-unneeded", dst]):
            print("    strip: %s 失败，用原文件" % name)
            out.append((apk_path, disk))
            continue
        after = os.path.getsize(dst)
        if after >= before:
            # strip 之后没变小 = 本来就没符号，用原文件（省一次无谓的拷贝差异）
            print("    strip: %-22s %7.1f KB（无符号可去）" % (name, before / 1024))
            out.append((apk_path, disk))
        else:
            print("    strip: %-22s %7.1f KB -> %7.1f KB（省 %.1f KB）"
                  % (name, before / 1024, after / 1024, (before - after) / 1024))
            out.append((apk_path, dst))
    return out


def reject_stale_abis(rust_dir):
    """防御：rust/target 下若还躺着非 arm64 的旧 .so，直接让构建失败。

    自 1.11.0 起只发 64 位，32 位 so 一旦被塞进包，体积翻倍且没人会注意到
    （aapt2 的 native-code 只反映最终包内容）。这里主动扫一遍，
    让「忘了删旧产物」变成一条显眼的构建错误，而不是一个悄悄变胖的 APK。
    """
    if rust_dir is None or not os.path.isdir(rust_dir):
        return
    for name in sorted(os.listdir(rust_dir)):
        so = os.path.join(rust_dir, name, "release", "libpdftool_core.so")
        if not os.path.isfile(so):
            continue
        if ABI_MAP.get(name) == ALLOWED_ABI:
            continue
        sys.exit("!! 发现非 %s 的旧原生库产物: %s\n"
                 "   （自 1.11.0 起只构建 64 位；请删除该目录后重试）"
                 % (ALLOWED_ABI, os.path.normpath(os.path.join(rust_dir, name))))


# 1) 合并 dex + 原生库
dexs = sorted(f for f in os.listdir(os.path.join(BUILD, "dex")) if f.endswith(".dex"))
natives = collect_native()

# 防御（第二道）：进入 APK 的每一条 native 都必须是 arm64-v8a
for apk_path, _disk in natives:
    if apk_path.split("/")[1] != ALLOWED_ABI:
        sys.exit("!! 拒绝打包非 %s 的原生库: %s（自 1.11.0 起只发 64 位 ARM）"
                 % (ALLOWED_ABI, apk_path))

# 1.1) strip（1.24.18）：只删符号表，不改代码段。见 strip_natives 的实测数字
# 同时对上游 AAR 中未 strip 的 libc++_shared.so（含 ~7.55 MB 调试符号）去符号，
# libvlc.so / libvlcjni.so 已是 strip 状态保持原样。
libvlc_dir = os.path.join(BUILD, "libvlc", "jni", ALLOWED_ABI)
libcpp = os.path.join(libvlc_dir, "libc++_shared.so")
if not os.path.isfile(libcpp):
    sys.exit("Missing prepared LibVLC library: " + libcpp)
natives.append(("lib/%s/libc++_shared.so" % ALLOWED_ABI, libcpp))
natives = strip_natives(natives)
for name in ("libvlc.so", "libvlcjni.so"):
    native = os.path.join(libvlc_dir, name)
    if not os.path.isfile(native):
        sys.exit("Missing prepared LibVLC library: " + native)
    natives.append(("lib/%s/%s" % (ALLOWED_ABI, name), native))

# ZIP alignment alone cannot repair ELF segment alignment. Check every bundled library.
for apk_path, disk in natives:
    with open(disk, "rb") as native_file:
        validate_elf(native_file.read(), apk_path)

shutil.copy(base, unsig)
z = zipfile.ZipFile(unsig, "a", zipfile.ZIP_DEFLATED)
for f in dexs:
    z.write(os.path.join(BUILD, "dex", f), f)
print("    加入 dex:", dexs)

for apk_path, disk in natives:
    # .so 必须用 STORED（不压缩）—— Android 直接从 APK 里 mmap 加载
    z.write(disk, apk_path, compress_type=zipfile.ZIP_STORED)
    print("    加入原生库: %s (%.2f MB)" % (apk_path, os.path.getsize(disk) / 1048576))
if not natives:
    print("    原生库: 无（运行时会回退到系统 PdfRenderer）")
z.close()

# 2) zipalign
#     -P 16: 把未压缩的 .so 对齐到 16KB 页边界（兼容 16KB 页设备，4KB 设备同样可用）
run([os.path.join(BT, "zipalign.exe"), "-f", "-P", "16", "4", unsig, aligned])

# 3) 签名（1.14.10 / M7：口令改从环境变量读，不在脚本里写死）
#
# 为什么改：原来 storepass/keypass 都以 "android" 明文写在源码里，而密钥文件
# 本身也入库 —— 两者凑齐就等于「任何人都能签一个可覆盖安装的升级包」。
# 现在：
#   · 密钥文件不再进仓库（.gitignore），但**仍放在 app/debug.keystore**，
#     已装设备的升级路径不受影响；
#   · 口令优先读 SIGN_PASS 环境变量；没设时退回旧的 "android"，
#     只为「新机器上还没配环境就构建」不至于卡死，并在输出里明确告警。
SIGN_PASS = os.environ.get("SIGN_PASS", "")
if not SIGN_PASS:
    SIGN_PASS = "android"
    print("    ⚠️ 未设置 SIGN_PASS，使用内置默认口令（仅用于本地自用构建）")

ks = os.path.join(PROJ, "debug.keystore")
if not os.path.exists(ks):
    print("    未找到 %s，自动生成一张（口令取 SIGN_PASS）" % ks)
    if not run(["keytool", "-genkeypair", "-keystore", ks, "-alias", "dbg",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
                "-storepass", SIGN_PASS, "-keypass", SIGN_PASS,
                "-dname", "CN=Rita, OU=dev, O=dev, L=Beijing, ST=Beijing, C=CN"]):
        sys.exit("!! 生成密钥失败")

if run([os.path.join(BT, "apksigner.bat"), "sign",
        "--ks", ks,
        "--ks-pass", "pass:" + SIGN_PASS,
        "--key-pass", "pass:" + SIGN_PASS,
        "--out", final, aligned]):
    print("    签名完成")
else:
    sys.exit(1)


# 4) 打印本包的 SHA256（**不写 dist/**，发布是人工动作）
#
# 为什么只打印不动 dist：dist/ 是发布目录，把构建产物自动拷进去等于
# 每次编译都悄悄替换线上包。构建脚本不该有这种副作用。
# 需要重建清单时跑 tools/make_sha256.py（它只读 dist/ 里已有的 apk）。
import hashlib

_h = hashlib.sha256()
with open(final, "rb") as f:
    for chunk in iter(lambda: f.read(1 << 20), b""):
        _h.update(chunk)
print("    SHA256: %s" % _h.hexdigest())
print("    （要更新 dist/SHA256.txt：python tools/make_sha256.py）")
