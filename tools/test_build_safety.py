"""Regression tests for build failure propagation and ELF alignment. No real compiler or APK signing."""
import ast
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest

from check_native_alignment import validate_elf

ROOT = Path(__file__).resolve().parent.parent


class BuildSafetyTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="rustpdf-build-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / "build").mkdir()
        self.so = self.root / "target/aarch64-linux-android/release/libpdftool_core.so"
        self.so.parent.mkdir(parents=True)
        self.so.write_bytes(b"old native library")
        self.script = (ROOT / "build.sh").read_text(encoding="utf-8")

    def shell(self, snippet, body):
        bash = os.environ.get("BASH_EXE") or shutil.which("bash")
        self.assertIsNotNone(bash, "run with Bash available")
        script = self.root / "scenario.sh"
        script.write_text('set -eo pipefail\nRUST_DIR="$(pwd)"\ncargo() { ' + body + '; }\n'
                          + snippet + '\nprintf "BUILD_NEXT_STAGE\\n"\n', encoding="utf-8")
        return subprocess.run([bash, "scenario.sh"], cwd=self.root, capture_output=True, text=True,
                              encoding="utf-8", errors="replace", timeout=15)

    def build_block(self):
        start = self.script.index('    if ! ( cd "$RUST_DIR" && cargo build')
        end = self.script.index('\n  fi\nelse', start)
        return self.script[start:end]

    def test_compile_failure_does_not_reuse_existing_so(self):
        result = self.shell(self.build_block(), 'echo "error: injected failure"; return 101')
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertNotIn("BUILD_NEXT_STAGE", result.stdout)
        self.assertEqual(self.so.read_bytes(), b"old native library")

    def test_success_with_missing_artifact_stops(self):
        self.so.unlink()
        result = self.shell(self.build_block(), 'return 0')
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_compile_success_can_continue(self):
        result = self.shell(self.build_block(), 'return 0')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("BUILD_NEXT_STAGE", result.stdout)

    def test_test_failure_stops_even_when_output_matches_filter(self):
        start = self.script.index('  for T in blit_test')
        end = self.script.index('\n  done', start) + len('\n  done')
        result = self.shell(self.script[start:end], 'echo "test result: FAILED"; return 101')
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertNotIn("BUILD_NEXT_STAGE", result.stdout)

    def test_skipped_native_build_excludes_old_so(self):
        tree = ast.parse((ROOT / "pack.py").read_text(encoding="utf-8"))
        functions = [node for node in tree.body if isinstance(node, ast.FunctionDef)
                     and node.name in ("collect_native", "reject_stale_abis")]
        app = self.root / "app"; app.mkdir()
        rust = self.root / "rust/target/aarch64-linux-android/release"; rust.mkdir(parents=True)
        (rust / self.so.name).write_bytes(b"old")
        unrar = self.root / "third_party/unrar/out/arm64-v8a"; unrar.mkdir(parents=True)
        (unrar / "libunrar_jni.so").write_bytes(b"old")
        env = dict(os.environ)
        namespace = dict(os=os, sys=__import__('sys'), PROJ=str(app), ABI_MAP={"aarch64-linux-android":"arm64-v8a"}, ALLOWED_ABI="arm64-v8a")
        exec(compile(ast.Module(body=functions, type_ignores=[]), "pack.py", "exec"), namespace)
        try:
            os.environ.update(PDFTOOL_RUST_READY="0", PDFTOOL_UNRAR_READY="0")
            self.assertEqual(namespace['collect_native'](), [])
            os.environ.update(PDFTOOL_RUST_READY="1", PDFTOOL_UNRAR_READY="1")
            self.assertEqual(len(namespace['collect_native']()), 2)
        finally:
            os.environ.clear(); os.environ.update(env)


class ElfAlignmentTest(unittest.TestCase):
    @staticmethod
    def elf(align, offset=0, address=0):
        ident = b"\x7fELF\x02\x01\x01" + b"\0" * 9
        header = struct.pack("<HHIQQQIHHHHHH", 3, 183, 1, 0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
        segment = struct.pack("<IIQQQQQQ", 1, 5, offset, address, address, 120, 120, align)
        return ident + header + segment

    def test_16k_load_segment(self):
        validate_elf(self.elf(0x4000))

    def test_old_4k_load_segment_rejected(self):
        with self.assertRaises(ValueError): validate_elf(self.elf(0x1000))

    def test_16k_offset_mismatch_rejected(self):
        with self.assertRaises(ValueError): validate_elf(self.elf(0x4000, 0, 0x1000))

    def test_truncated_elf_rejected(self):
        with self.assertRaises(ValueError): validate_elf(self.elf(0x4000)[:80])


if __name__ == "__main__":
    unittest.main(verbosity=2)
