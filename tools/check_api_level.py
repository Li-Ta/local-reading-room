#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""Java 侧 API 级别守卫（1.14.10 新增）。

## 为什么需要它

本项目不走 Gradle，`javac` 只按 JDK 的 `--release` 校验，**不检查 Android API 级别**。
于是「调了 API 26 的方法、清单里 minSdk 却是 24」这种错只能靠人眼发现——
1.14.9 的 `String.join` 就是这么漏出去的（Android 7.x 上折叠「阅读设置」直接
`NoSuchMethodError`）。

Android 官方的 `lint --check NewApi` 本来是对的，但它在本工程的独立描述符模式下
**只分析 res/ 与 AndroidManifest，不分析 Java**（实测全量 102 条告警全是 XML，
`.java:` 命中 0），所以它的「0 条」是假绿灯。lint 仍然留在构建里负责资源那半边，
Java 这半边由本脚本兜。

## 判定数据从哪来

`platforms/android-36/data/api-versions.xml` 是 SDK 自带的 API 数据库（记录每个
类/方法从哪个 API 级别开始存在）。本脚本直接读它，不维护手写清单——SDK 升级后
判定跟着升级，不会过期。

## 覆盖范围（明确写清楚，避免误以为它是完整 lint）

1. **类级别**：`import` 或全限定名引用了 since > 24 的类（如 `java.nio.file.*`、
   `java.time.*`）。
2. **静态方法**：`String.join`、`List.of`、`Set.of`、`Map.of`、
   `Objects.requireNonNullElse(Get)` —— 这几条的 API 级别也从数据库里查。

不覆盖：实例方法的接收者类型推断（没有编译器，做不准）、资源/清单（交给 lint）。

## 逃生口

确实被 `Build.VERSION.SDK_INT >= N` 包住的调用，在**调用行前 12 行内**写
`// api-guard: 26` 即可放行。不要拿它绕开真问题。

用法:
    python tools/check_api_level.py [SDK 根目录] [源码目录]
"""

import os
import re
import sys
import xml.etree.ElementTree as ET

MIN_SDK = 24

# 静态调用规则：(类全名, 方法名)。级别从 api-versions.xml 查。
STATIC_RULES = [
    ("java.lang.String", "join"),
    ("java.util.List", "of"),
    ("java.util.Set", "of"),
    ("java.util.Map", "of"),
    ("java.util.Objects", "requireNonNullElse"),
    ("java.util.Objects", "requireNonNullElseGet"),
]

# 只检查这几个包前缀，避免把第三方/自定义类误判
PKG_PREFIXES = ("java.", "javax.", "android.", "androidx.", "org.w3c.", "org.xml.", "org.json.")


def sdk_root():
    if len(sys.argv) > 1 and sys.argv[1].strip():
        return sys.argv[1].strip()
    return os.environ.get("ANDROID_SDK", r"C:\Android\Sdk")


def load_db(sdk):
    path = os.path.join(sdk, "platforms", "android-36", "data", "api-versions.xml")
    if not os.path.exists(path):
        raise SystemExit("!! 找不到 API 数据库: %s" % path)
    root = ET.parse(path).getroot()

    class_since = {}
    method_since = {}
    for cls in root.iter("class"):
        name = cls.get("name")
        if not name:
            continue
        fqn = name.replace("/", ".")
        since = int(cls.get("since") or 0)
        class_since[fqn] = since
        for m in cls.iter("method"):
            mname = (m.get("name") or "").split("(")[0]
            if not mname:
                continue
            s = int(m.get("since") or 0)
            key = (fqn, mname)
            if key not in method_since or s < method_since[key]:
                method_since[key] = s
    return class_since, method_since


def java_files(src_dir):
    out = []
    for base, _dirs, files in os.walk(src_dir):
        for f in files:
            if f.endswith(".java"):
                out.append(os.path.join(base, f))
    return sorted(out)


def strip_comment(line):
    """去掉行尾 // 注释；整行注释直接返回空串。"""
    t = line.strip()
    if t.startswith("*") or t.startswith("/*") or t.startswith("//"):
        return ""
    i = line.find("//")
    return line if i < 0 else line[:i]


def main():
    sdk = sdk_root()
    src = sys.argv[2] if len(sys.argv) > 2 else os.path.join("app", "src")
    class_since, method_since = load_db(sdk)

    files = java_files(src)
    # 自检：扫描面突然变小（路径写错）时必须报错，不能静默全绿
    if len(files) < 20:
        raise SystemExit("!! 只扫到 %d 个 .java，源码路径可能不对: %s" % (len(files), src))

    rules = []
    for cls, m in STATIC_RULES:
        since = method_since.get((cls, m))
        if since is None:
            raise SystemExit("!! API 数据库里查不到 %s.%s，规则失效" % (cls, m))
        if since > MIN_SDK:
            rules.append((cls, m, since))
    if len(rules) < 3:
        raise SystemExit("!! 生效规则只有 %d 条，数据库解析可能出错" % len(rules))

    class_re = re.compile(r"\b((?:%s)[\w.]+)" % "|".join(p.replace(".", r"\.") for p in PKG_PREFIXES))
    import_re = re.compile(r"^\s*import\s+([\w.]+)\s*;")
    guard_re = re.compile(r"api-guard:\s*(\d+)")

    problems = []
    for path in files:
        lines = open(path, encoding="utf-8", errors="replace").read().split("\n")
        for idx, raw in enumerate(lines):
            line = strip_comment(raw)
            if not line:
                continue
            # 逃生口：调用行前 12 行内出现过 api-guard 标记就放行。
            # 标记值写的是「这个 API 需要多少级」，只用于说明，不参与判定。
            guarded = any(guard_re.search(lines[j]) for j in range(max(0, idx - 12), idx + 1))
            if guarded:
                continue

            m = import_re.match(line)
            if m:
                fqn = m.group(1)
                since = class_since.get(fqn)
                if since is not None and since > MIN_SDK:
                    problems.append((path, idx + 1, line.strip(),
                                     "%s 需要 API %d" % (fqn, since)))

            for cm in class_re.finditer(line):
                # 正则会把尾随成员一起吃掉（java.nio.file.Files.move），
                # 所以从长到短逐段回退，直到命中数据库里的类名。
                parts = cm.group(1).split(".")
                fqn = None
                for cut in range(len(parts), 1, -1):
                    cand = ".".join(parts[:cut])
                    if cand in class_since:
                        fqn = cand
                        break
                if fqn is None:
                    continue
                since = class_since[fqn]
                if since > MIN_SDK:
                    problems.append((path, idx + 1, line.strip(),
                                     "%s 需要 API %d" % (fqn, since)))

            for cls, meth, since in rules:
                if re.search(r"\b%s\.%s\s*\(" % (re.escape(cls.split(".")[-1]), re.escape(meth)), line):
                    problems.append((path, idx + 1, line.strip(),
                                     "%s.%s 需要 API %d" % (cls, meth, since)))

    # 去重（同一行可能被 import 与全限定名各命中一次）
    seen = set()
    uniq = []
    for p in problems:
        key = (p[0], p[1], p[3])
        if key in seen:
            continue
        seen.add(key)
        uniq.append(p)

    print("API 守卫: 扫描 %d 个 java 文件, %d 条规则 (minSdk=%d)"
          % (len(files), len(rules), MIN_SDK))
    if not uniq:
        print("  ✅ 未发现高于 minSdk 的 API 调用")
        return 0

    print("  ❌ 发现 %d 处高于 minSdk 的 API 调用:" % len(uniq))
    for path, ln, text, why in uniq:
        rel = os.path.relpath(path).replace("\\", "/")
        print("     %s:%d  %s" % (rel, ln, why))
        print("        %s" % text[:110])
    print("\n  若确实被 SDK_INT 判断包住，在调用行前 12 行内写 `// api-guard: <api>`。")
    return 1


if __name__ == "__main__":
    sys.exit(main())
