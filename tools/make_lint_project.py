#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成 Android lint 的独立工程描述符（1.14.10 新增）。

## 为什么需要

本项目不走 Gradle，lint 没有构建集成。要跑 lint 只能手工给一个 project
descriptor（lint 的“工程描述”机制）。

这个文件本来想直接写进仓库，但描述符里**必须**含 SDK 与本项目的绝对路径，
写死就换台机器不能用了。所以改成每次构建时现生成到 app/build/ 下
（构建产物目录，本来就不入库）。

## 与 check_api_level.py 的分工（重要，别混淆）

- **本项目**：lint 在本工程的独立描述符模式下只会分析 res/ 与
  AndroidManifest，**不分析 Java**（实测全量 102 条告警全是 XML，
  `.java:` 命中 0）。它的 NewApi 检查因此只覆盖资源与清单那一半
  （例如 `android:windowLightNavigationBar` 是 API 27 属性这类问题）。
- **Java 那一半**由 tools/check_api_level.py 负责，它读 SDK 自带的
  api-versions.xml 做判定。

两边都跑，才算把「minSdk 24 的承诺」看住。

用法:
    python tools/make_lint_project.py <项目app目录> <SDK根> <输出文件>
"""

import os
import sys

TEMPLATE = """<?xml version="1.0" encoding="UTF-8"?>
<!-- 由 tools/make_lint_project.py 自动生成，不要手改，也不要提交进仓库。 -->
<project>
    <sdk dir="{sdk}"/>
    <module name="app" android="true" library="false" compile-sdk-version="36">
        <manifest file="{proj}/AndroidManifest.xml"/>
        <src file="{proj}/src"/>
        <src file="{proj}/build/gen"/>
        <resource file="{proj}/res"/>
        <classpath file="{proj}/build/classes"/>
        <classpath file="{proj}/build/libvlc/classes.jar"/>
        <classpath file="{sdk}/platforms/android-36/android.jar"/>
    </module>
</project>
"""


def win_path(p):
    """统一成正斜杠的绝对 Windows 路径（lint 是 JVM 程序，只认这种形态）。

    传进来的可能是 MSYS 形态 /c/Android/Sdk，也可能是 C:/...，都归一化。
    """
    p = p.strip()
    if len(p) >= 2 and p[1] == ":":
        return p.replace("\\", "/")
    if p.startswith("/") and len(p) >= 3 and p[2] == "/":
        drive = p[1].upper()
        return "%s:%s" % (drive, p[2:].replace("\\", "/"))
    return os.path.abspath(p).replace("\\", "/")


def main():
    if len(sys.argv) < 4:
        raise SystemExit("用法: python tools/make_lint_project.py <app目录> <SDK根> <输出文件>")
    proj = win_path(sys.argv[1])
    sdk = win_path(sys.argv[2])
    out = sys.argv[3]

    manifest = os.path.join(proj, "AndroidManifest.xml")
    if not os.path.exists(manifest):
        raise SystemExit("!! 找不到清单: %s" % manifest)
    if not os.path.isdir(os.path.join(sdk, "platforms")):
        raise SystemExit("!! SDK 目录不像 SDK 根: %s" % sdk)

    text = TEMPLATE.format(proj=proj.rstrip("/"), sdk=sdk.rstrip("/"))
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("    lint 描述符: %s" % out)


if __name__ == "__main__":
    main()