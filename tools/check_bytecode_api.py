#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""字节码级 API 守卫：直接解析 javac 产出的 .class 常量池，核对所有类/实例方法/字段引用。

弥补源码正则扫描（check_api_level.py）不覆盖实例方法、方法重载与第三方库调用（如
SevenZFile(File) 内部走 File.toPath() API 26）的盲区。
"""
import os
import re
import struct
import sys
import xml.etree.ElementTree as ET

MIN_SDK = 24
CHECK_PREFIXES = ("java/", "javax/", "android/", "org/w3c/", "org/xml/", "org/json/")
# d8 --min-api 24 会将 javac --release 8 生成的 lambda invokedynamic 脱糖，不残留运行期依赖
DESUGARED_PREFIXES = ("java/lang/invoke/",)

SOURCE_GUARD_RE = re.compile(r"api-guard:\s*(\d+)")
SDK_INT_RE = re.compile(r"SDK_INT\s*(?:>=|<)\s*(?:Build\.VERSION_CODES\.([A-Z0-9_]+)|(\d+))")
VERSION_CODES = {
    "N": 24, "N_MR1": 25, "O": 26, "O_MR1": 27, "P": 28, "Q": 29, "R": 30,
    "S": 31, "S_V2": 32, "TIRAMISU": 33, "UPSIDE_DOWN_CAKE": 34,
    "VANILLA_ICE_CREAM": 35, "BAKLAVA": 36,
}


def load_api_db(sdk):
    path = os.path.join(sdk, "platforms", "android-36", "data", "api-versions.xml")
    if not os.path.exists(path):
        raise SystemExit("!! 找不到 API 数据库: %s" % path)
    root = ET.parse(path).getroot()
    cls_since = {}
    mem_since = {}
    supers = {}
    for cls in root.iter("class"):
        name = cls.get("name")
        if not name:
            continue
        cs = int(cls.get("since") or 0)
        cls_since[name] = cs
        parents = []
        for ext in cls.findall("extends"):
            if ext.get("name"):
                parents.append(ext.get("name"))
        for imp in cls.findall("implements"):
            if imp.get("name"):
                parents.append(imp.get("name"))
        supers[name] = parents
        for tag in ("method", "field"):
            for m in cls.findall(tag):
                mname = m.get("name") or ""
                if not mname:
                    continue
                ms = int(m.get("since") or cs)
                mem_since[(name, mname)] = ms
    return cls_since, mem_since, supers


def lookup_member(cls, name_desc, cls_since, mem_since, supers, seen=None):
    if (cls, name_desc) in mem_since:
        return mem_since[(cls, name_desc)]
    if seen is None:
        seen = set()
    if cls in seen:
        return None
    seen.add(cls)
    for p in supers.get(cls, ()):
        v = lookup_member(p, name_desc, cls_since, mem_since, supers, seen)
        if v is not None:
            return v
    return None


def parse_class_refs(data):
    """解析 Java .class 常量池中的 Class / Methodref / InterfaceMethodref / Fieldref。"""
    if len(data) < 10 or struct.unpack_from(">I", data, 0)[0] != 0xCAFEBABE:
        return [], []
    cp_count = struct.unpack_from(">H", data, 8)[0]
    pos = 10
    cp = [None] * cp_count
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == 1:  # Utf8
            ln = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            cp[i] = (tag, data[pos:pos + ln].decode("utf-8", errors="replace"))
            pos += ln
        elif tag in (3, 4):  # Integer, Float
            pos += 4
        elif tag in (5, 6):  # Long, Double (2 slots)
            pos += 8
            i += 1
        elif tag in (7, 8, 16, 19, 20):  # Class, String, MethodType, Module, Package
            idx = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            cp[i] = (tag, idx)
        elif tag in (9, 10, 11, 12, 17, 18):  # Fieldref, Methodref, InterfaceMethodref, NameAndType, Dynamic, InvokeDynamic
            a, b = struct.unpack_from(">HH", data, pos)
            pos += 4
            cp[i] = (tag, a, b)
        elif tag == 15:  # MethodHandle
            pos += 3
        else:
            break
        i += 1

    def utf8(idx):
        entry = cp[idx] if 0 < idx < cp_count else None
        return entry[1] if entry and entry[0] == 1 else ""

    def cls_name(idx):
        entry = cp[idx] if 0 < idx < cp_count else None
        return utf8(entry[1]) if entry and entry[0] == 7 else ""

    classes = set()
    members = set()
    for entry in cp:
        if not entry:
            continue
        tag = entry[0]
        if tag == 7:
            c = utf8(entry[1])
            if c.startswith(CHECK_PREFIXES) and not c.startswith(DESUGARED_PREFIXES):
                classes.add(c)
        elif tag in (9, 10, 11):
            c = cls_name(entry[1])
            nat = cp[entry[2]] if 0 < entry[2] < cp_count else None
            if nat and nat[0] == 12:
                mname = utf8(nat[1])
                mdesc = utf8(nat[2])
                members.add((tag, c, mname, mdesc))
    return classes, members


def source_max_sdk_guard(src_dir, class_rel):
    """读取对应 .java 源文件里最高的 SDK_INT 判断 / api-guard 级别。"""
    top = class_rel.split("$")[0] + ".java"
    path = os.path.join(src_dir, top)
    if not os.path.isfile(path):
        return 0
    text = open(path, encoding="utf-8", errors="replace").read()
    max_api = 0
    for m in SOURCE_GUARD_RE.finditer(text):
        max_api = max(max_api, int(m.group(1)))
    for m in SDK_INT_RE.finditer(text):
        v = VERSION_CODES.get(m.group(1), 0) if m.group(1) else int(m.group(2))
        max_api = max(max_api, v)
    return max_api


def main():
    if len(sys.argv) < 4:
        raise SystemExit("用法: python tools/check_bytecode_api.py <SDK根> <classes目录> <src目录>")
    sdk, classes_dir, src_dir = sys.argv[1], sys.argv[2], sys.argv[3]
    cls_since, mem_since, supers = load_api_db(sdk)

    problems = []
    scanned = 0
    for base, _dirs, files in os.walk(classes_dir):
        for fn in sorted(files):
            if not fn.endswith(".class"):
                continue
            full = os.path.join(base, fn)
            rel = os.path.relpath(full, classes_dir).replace("\\", "/")
            if not rel.startswith("com/rita/pdftool/"):
                continue
            scanned += 1
            data = open(full, "rb").read()
            classes, members = parse_class_refs(data)
            guarded_api = source_max_sdk_guard(src_dir, rel[:-6])

            # 1) 专门拦截 commons-compress SevenZFile(File)（其内部调用 API 26 File.toPath）
            for tag, c, mname, mdesc in members:
                if c == "org/apache/commons/compress/archivers/sevenz/SevenZFile" \
                        and mname == "<init>" and mdesc.startswith("(Ljava/io/File;"):
                    problems.append((rel, "SevenZFile(File) 内部调用 API 26 File.toPath()，请改用 SeekableByteChannel"))

            # 2) 检查直接引用的 Android/JDK 类
            for c in sorted(classes):
                s = cls_since.get(c, 0)
                if s > MIN_SDK and guarded_api < s:
                    problems.append((rel, "类 %s 需要 API %d (minSdk=%d)" % (c.replace("/", "."), s, MIN_SDK)))

            # 3) 检查方法与字段引用（含实例方法与重载）
            for tag, c, mname, mdesc in sorted(members):
                if not c.startswith(CHECK_PREFIXES) or c.startswith(DESUGARED_PREFIXES):
                    continue
                key = mname if tag == 9 else (mname + mdesc)
                s = lookup_member(c, key, cls_since, mem_since, supers)
                if s is not None and s > MIN_SDK and guarded_api < s:
                    problems.append((rel, "%s.%s 需要 API %d (minSdk=%d)" % (c.replace("/", "."), key, s, MIN_SDK)))

    if scanned < 50:
        raise SystemExit("!! 字节码 API 守卫只扫到 %d 个 class，路径可能不对: %s" % (scanned, classes_dir))
    if problems:
        print("!! 字节码 API 守卫发现 %d 处超过 minSdk %d 的调用：" % (len(problems), MIN_SDK))
        for rel, msg in problems:
            print("   %s: %s" % (rel, msg))
        sys.exit(1)
    print("    字节码 API 守卫通过（minSdk=%d，扫描 %d 个 class）" % (MIN_SDK, scanned))


if __name__ == "__main__":
    main()
