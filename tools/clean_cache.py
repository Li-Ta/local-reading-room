#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一键安全清理本地阅览室编译中间缓存与临时产物。

安全守卫：
  1. 严格限制所有待删路径位于项目根目录内，拒绝符号链接/重解析点；
  2. 明确保留 app/build/final.apk、final.apk.idsig、signature-check.log、
     dist/ 正式安装包、app/debug.keystore 与 build/dependencies/ 已校验依赖；
  3. 清理前后对所有存在的关键保留产物计算 SHA-256，确保零误删、零改动。

用法：
  python -B tools/clean_cache.py            # 执行清理并核对保留产物哈希
  python -B tools/clean_cache.py --dry-run  # 仅统计将释放空间，不实际删除
"""

import hashlib
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
KEEP_APP_BUILD = {"final.apk", "final.apk.idsig", "signature-check.log"}


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def protected_files():
    paths = [
        os.path.join(ROOT, "app", "build", "final.apk"),
        os.path.join(ROOT, "app", "build", "final.apk.idsig"),
        os.path.join(ROOT, "app", "build", "signature-check.log"),
        os.path.join(ROOT, "app", "debug.keystore"),
        os.path.join(ROOT, "dist", "SHA256.txt"),
    ]
    dist_dir = os.path.join(ROOT, "dist")
    if os.path.isdir(dist_dir):
        for name in sorted(os.listdir(dist_dir)):
            if name.lower().endswith(".apk"):
                paths.append(os.path.join(dist_dir, name))
    return [p for p in paths if os.path.isfile(p)]


def collect_targets():
    targets = [
        os.path.join(ROOT, "rust", "target"),
        os.path.join(ROOT, "rust", ".cargo"),
        os.path.join(ROOT, "third_party", "unrar", "out"),
        os.path.join(ROOT, "tools", "__pycache__"),
    ]
    app_build = os.path.join(ROOT, "app", "build")
    if os.path.isdir(app_build):
        for name in sorted(os.listdir(app_build)):
            if name not in KEEP_APP_BUILD:
                targets.append(os.path.join(app_build, name))
    return [t for t in targets if os.path.exists(t)]


def measure(path):
    if os.path.islink(path):
        return 0, 0
    if os.path.isfile(path):
        return 1, os.path.getsize(path)
    files, total = 0, 0
    for dp, _dn, fns in os.walk(path):
        for fn in fns:
            fp = os.path.join(dp, fn)
            if not os.path.islink(fp):
                total += os.path.getsize(fp)
            files += 1
    return files, total


def main():
    dry_run = "--dry-run" in sys.argv
    keep = protected_files()
    before = {p: sha256_file(p) for p in keep}
    targets = collect_targets()

    if not targets:
        print("项目已很干净，无可清理的编译缓存。")
        return 0

    total_files = 0
    total_bytes = 0
    root_prefix = os.path.abspath(ROOT) + os.sep

    for t in targets:
        abs_t = os.path.abspath(t)
        if not abs_t.startswith(root_prefix):
            raise SystemExit("拒绝清理项目外路径: " + abs_t)
        if os.path.islink(abs_t):
            raise SystemExit("拒绝清理符号链接: " + abs_t)
        files, size = measure(abs_t)
        total_files += files
        total_bytes += size
        rel = os.path.relpath(abs_t, ROOT)
        if dry_run:
            print("  [预览] %s (%d 个文件, %.2f MiB)" % (rel, files, size / (1024.0 * 1024.0)))
        else:
            if os.path.isdir(abs_t):
                shutil.rmtree(abs_t)
            else:
                os.remove(abs_t)
            print("  [已清] %s (%d 个文件, %.2f MiB)" % (rel, files, size / (1024.0 * 1024.0)))

    if not dry_run:
        after = {p: sha256_file(p) for p in keep}
        if before != after:
            raise SystemExit("!! 保留产物哈希校验不一致，请立即检查！")

    print()
    action = "预计释放" if dry_run else "已释放"
    print("%s：%d 个文件，%d 字节（%.2f MiB / %.2f GiB）" % (
        action, total_files, total_bytes,
        total_bytes / (1024.0 * 1024.0), total_bytes / (1024.0 * 1024.0 * 1024.0)))
    if not dry_run:
        print("✓ 保留产物 SHA-256 核验一致（共 %d 项）" % len(keep))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
