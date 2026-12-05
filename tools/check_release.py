"""发版前的一致性检查：版本号在 6 处必须对得上。

为什么要有这个脚本
==================
版本串**没有单一真相源之外的自动传播**：`build.sh` 只会把 manifest 的两行
写进 `BuildConfig.java`（那是编译器要用的），而给**人看的**四处文档全靠手改：

    app/AndroidManifest.xml      ← 唯一真相源
    app/src/.../BuildConfig.java   由 build.sh 生成，这里只核对
    CHANGELOG.md                   最新一节必须是本版本
    README.md                      「版本 **x.y.z**」
    dist/使用说明.txt              首行版本 + 下载的 apk 文件名
    dist/<应用名>-v<版本>.apk      实际产物，应用名取自 strings.xml

2026-11-21 那次发版就是手改 5 个文件，其中 `使用说明.txt` 里还留着一句
**过期正文**（「最近是平铺」，而 1.24.17 已改成卡片），是我人眼读出来才发现的
—— 版本号改对了、内容没跟上，脚本查不出人读才发现的错，但至少能把
「版本号自己先对不上」这一类挡住。

用法
====
    python tools/check_release.py        # 检查，有问题 exit 1
    python tools/check_release.py -v     # 同时打印每个检查项的细节
    python tools/check_release.py --no-apk
                                         # 预检：跳过 dist 里的 apk 文件名
                                         # （打包前跑，那时 apk 还没生成）

注意：它**不检查文档正文是否过期**（那需要人读）。它只回答一个问题：
「这次要发的版本号，在所有该出现的地方是不是同一个」。
"""

import io
import os
import re
import sys
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.dirname(HERE)

MANIFEST = os.path.join(PROJ, "app", "AndroidManifest.xml")
STRINGS = os.path.join(PROJ, "app", "res", "values", "strings.xml")
BUILD_CONFIG = os.path.join(PROJ, "app", "src", "com", "rita", "pdftool", "BuildConfig.java")
CHANGELOG = os.path.join(PROJ, "CHANGELOG.md")
README = os.path.join(PROJ, "README.md")
USAGE = os.path.join(PROJ, "dist", "使用说明.txt")
DIST = os.path.join(PROJ, "dist")

VERBOSE = "-v" in sys.argv or "--verbose" in sys.argv
# 打包前跑的时候 dist 里还没有本次的包，skipping 不该算失败
SKIP_APK = "--no-apk" in sys.argv


def read(path):
    if not os.path.isfile(path):
        return None
    with io.open(path, encoding="utf-8", errors="replace") as f:
        return f.read()


def parse_manifest():
    """返回 (versionName, versionCode)；缺失时返回 (None, None)。"""
    s = read(MANIFEST)
    if s is None:
        return None, None
    name = re.search(r'android:versionName="([^"]+)"', s)
    code = re.search(r'android:versionCode="([^"]+)"', s)
    return (name.group(1) if name else None,
            code.group(1) if code else None)


def check_changelog(name, code):
    """最新一节必须是本版本；返回 (ok, detail)。"""
    s = read(CHANGELOG)
    if s is None:
        return False, "找不到 CHANGELOG.md"
    # 形如：## 1.24.17（129，2026-11-20）· 标题
    m = re.search(r"^##\s+([0-9]+\.[0-9]+\.[0-9]+)\s*（(\d+)", s, re.M)
    if not m:
        return False, "CHANGELOG.md 里找不到形如「## 1.2.3（456，日期）」的版本节"
    got_name, got_code = m.group(1), m.group(2)
    if got_name != name:
        return False, "CHANGELOG 最新节是 %s，manifest 是 %s" % (got_name, name)
    if got_code != str(code):
        return False, "CHANGELOG 最新节的 versionCode 是 %s，manifest 是 %s" % (got_code, code)
    return True, "最新节 %s（%s）" % (got_name, got_code)


def check_build_config(name, code):
    s = read(BUILD_CONFIG)
    if s is None:
        return True, "BuildConfig.java 不存在（build.sh 会生成），跳过"
    got = re.search(r'VERSION_NAME\s*=\s*"([^"]*)"', s)
    gotc = re.search(r"VERSION_CODE\s*=\s*(\d+)", s)
    if got and got.group(1) != name:
        return False, "BuildConfig.VERSION_NAME=%s，manifest=%s（跑一次 build.sh 会同步）" % (
            got.group(1), name)
    if gotc and gotc.group(1) != str(code):
        return False, "BuildConfig.VERSION_CODE=%s，manifest=%s" % (gotc.group(1), code)
    return True, "BuildConfig 与 manifest 一致"


def check_readme(name, app_name):
    s = read(README)
    if s is None:
        return False, "找不到 README.md"
    if "版本 **%s**" % name not in s:
        return False, "README.md 里没有「版本 **%s**」" % name
    if not s.startswith("# %s\n" % app_name):
        return False, "README.md 标题应为「%s」" % app_name
    return True, "README 标题与版本行一致"


def check_usage(name, apk_filename):
    s = read(USAGE)
    if s is None:
        return False, "找不到 dist/使用说明.txt"
    problems = []
    if "版本 %s" % name not in s:
        problems.append("首行没有「版本 %s」" % name)
    if apk_filename not in s:
        problems.append("没有「%s」这个下载名" % apk_filename)
    if problems:
        return False, "；".join(problems)
    return True, "使用说明版本与安装包文件名一致"


def check_dist_apk(expect):
    if SKIP_APK:
        return True, "预检模式（--no-apk），跳过"
    if not os.path.isdir(DIST):
        return True, "dist/ 不存在，跳过"
    apks = sorted(f for f in os.listdir(DIST) if f.lower().endswith(".apk"))
    if not apks:
        return True, "dist/ 里还没有 apk（未打包），跳过"
    if expect in apks:
        extra = [a for a in apks if a != expect]
        if extra:
            return True, "%s 在；另有旧包 %s（可选清理）" % (expect, "、".join(extra))
        return True, "%s 在" % expect
    return False, "dist/ 里没有 %s（现有：%s）" % (expect, "、".join(apks))


def main():
    name, code = parse_manifest()
    if not name or not code:
        print("✗ 读不到 app/AndroidManifest.xml 的 versionName / versionCode")
        return 1
    try:
        app_name = ET.parse(STRINGS).findtext("string[@name='app_name']")
    except (OSError, ET.ParseError):
        app_name = None
    if not app_name or not app_name.strip():
        print("✗ 读不到 app/res/values/strings.xml 的 app_name")
        return 1
    app_name = app_name.strip()
    apk_filename = "%s-v%s.apk" % (app_name, name)

    print("检查版本 %s（%s）在 %d 处是否一致：" % (name, code, 6))
    print()

    checks = [
        ("manifest", lambda: (True, "versionName=%s versionCode=%s" % (name, code))),
        ("BuildConfig", lambda: check_build_config(name, code)),
        ("CHANGELOG", lambda: check_changelog(name, code)),
        ("README", lambda: check_readme(name, app_name)),
        ("使用说明", lambda: check_usage(name, apk_filename)),
        ("dist/apk", lambda: check_dist_apk(apk_filename)),
    ]

    failed = 0
    for label, fn in checks:
        ok, detail = fn()
        print("  %s %-12s %s" % ("✓" if ok else "✗", label, detail if (VERBOSE or not ok) else ""))
        if not ok:
            failed += 1

    print()
    if failed:
        print("❌ %d 处不一致 —— 发版前先对齐（真相源是 app/AndroidManifest.xml）" % failed)
        return 1
    print("✅ 6 处版本口径一致")
    return 0


if __name__ == "__main__":
    sys.exit(main())
