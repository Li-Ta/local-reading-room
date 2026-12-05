"""重建 dist/SHA256.txt 校验清单。

为什么需要这个脚本
==================
dist/SHA256.txt 原来是**手工**维护的，于是格式自己就分裂了：

  1.13.5 ~ 1.14.7 那 8 行是 `sha256sum` 生成的  →  `hash *文件名`
  1.14.8 那一行被写成了两个空格、没有 `*`      →  `hash  文件名`

`sha256sum -c` 两种写法都认，所以一直没人发现。但格式不一致本身
就说明「最后一行不是同一套流程产出的」，迟早会漏掉一次更新
（新版本忘了加、或者旧版本删了行还留着）。

这个脚本把流程固定下来：扫 dist/ 里所有 apk，全部重算一遍，
**不做增量追加**——这样删掉的版本会自动从清单里消失。

用法
====
    python tools/make_sha256.py            # 重建清单
    python tools/make_sha256.py --check    # 只校验，不写（CI/发版前用）

校验（手工）：
    cd dist && sha256sum -c SHA256.txt
"""

import hashlib
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.dirname(HERE)
DIST = os.path.join(PROJ, "dist")
MANIFEST = os.path.join(DIST, "SHA256.txt")


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def collect():
    """返回 [(文件名, 哈希)]，按文件名排序。

    用 `*文件名` 后缀（sha256sum 的 binary 模式）：APK 是二进制，
    text 模式在某些平台上会做 CRLF 转换从而算出不同的哈希。
    """
    names = sorted(n for n in os.listdir(DIST) if n.lower().endswith(".apk"))
    out = []
    for n in names:
        path = os.path.join(DIST, n)
        if not os.path.isfile(path):
            continue
        out.append((n, sha256_of(path)))
    return out


def read_existing():
    """读现有清单，返回 {文件名: 哈希}。容忍两种格式。"""
    if not os.path.isfile(MANIFEST):
        return {}
    found = {}
    with open(MANIFEST, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            # 兼容 `hash *name`（binary）与 `hash  name`（text）
            parts = line.split(None, 1)
            if len(parts) != 2:
                continue
            digest, name = parts
            found[name.lstrip("*").strip()] = digest.lower()
    return found


def main():
    check_only = "--check" in sys.argv[1:]

    if not os.path.isdir(DIST):
        print("找不到 %s" % DIST)
        return 2

    entries = collect()
    if not entries:
        print("dist/ 里没有 apk")
        return 2

    existing = read_existing()

    if check_only:
        bad = 0
        for name, digest in entries:
            old = existing.get(name)
            if old is None:
                print("  ✗ %s  不在清单里" % name)
                bad += 1
            elif old != digest:
                print("  ✗ %s  哈希不符" % name)
                print("      清单: %s" % old)
                print("      实际: %s" % digest)
                bad += 1
            else:
                print("  ✓ %s" % name)
        for name in existing:
            if name not in dict(entries):
                print("  ✗ %s  清单里有、dist/ 里没有" % name)
                bad += 1
        print()
        if bad:
            print("校验失败：%d 项不一致（跑不带 --check 的同名命令可重建）" % bad)
            return 1
        print("清单与 dist/ 完全一致（%d 个 apk）" % len(entries))
        return 0

    lines = ["%s *%s" % (digest, name) for name, digest in entries]
    with open(MANIFEST, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")

    print("已写入 %s（%d 个 apk）" % (MANIFEST, len(entries)))
    for name, digest in entries:
        mark = " " if existing.get(name) == digest else "*"
        print("  %s %s  %s" % (mark, digest[:16] + "…", name))
    if any(existing.get(n) != d for n, d in entries):
        print("  （* = 本次新算出的行）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
