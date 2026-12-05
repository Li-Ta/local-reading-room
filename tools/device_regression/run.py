"""Isolated Android regression runner; no installation, permissions or app data changes.

Run after bash build.sh app:
    python -B tools/device_regression/run.py --serial DEVICE_SERIAL

Compiles only test entrypoints, then executes the built APK classes/libraries via
app_process64 under the shell UID. Every fixture is owned by a unique /data/local/tmp
subdirectory; it is removed in finally, while host logs remain in build/fix-validation.
"""
import argparse
import base64
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from make_test_pdfs import build_pdf
from check_native_alignment import check as check_alignment

RAR_FIXTURE = "UmFyIRoHAM+QcwAADQAAAAAAAAD3VnQAgCcASQAAAEkAAAADmwvbaQAAAAAUMAcApIEAADAwMS5wbmeJUE5HDQoaCgAAAA1JSERSAAAAAgAAAAIIAgAAAP3UmnMAAAAQSURBVHicY/jPwABEDBAKAB/uA/2LXxTUAAAAAElFTkSuQmCCPr90AIAnAEgAAABIAAAAA19yBT8AAAAAFDAHAKSBAAAwMDIucG5niVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAD0lEQVR4nGNg+M8AQhAKABvyA/1tVLjHAAAAAElFTkSuQmCCHet0AIAnAEgAAABIAAAAA59Zv3wAAAAAFDAHAKSBAAAwMDMucG5niVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAD0lEQVR4nGNgYPgPRmAKABf2A/1+6zfzAAAAAElFTkSuQmCCBLB7AAAHAA=="


def outline(path, dest, extra):
    objects = [f"<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R {extra} >>",
               "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
               "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << >> >>",
               "<< /Type /Outlines /First 5 0 R /Last 5 0 R /Count 1 >>",
               f"<< /Title (Chapter) /Parent 4 0 R /Dest {dest} >>"]
    data = bytearray(b"%PDF-1.7\n"); offsets = [0]
    for i, obj in enumerate(objects, 1):
        offsets.append(len(data)); data.extend(f"{i} 0 obj\n{obj}\nendobj\n".encode())
    start = len(data); data.extend(f"xref\n0 {len(offsets)}\n0000000000 65535 f \n".encode())
    for offset in offsets[1:]: data.extend(f"{offset:010} 00000 n \n".encode())
    data.extend(f"trailer\n<< /Size {len(offsets)} /Root 1 0 R >>\nstartxref\n{start}\n%%EOF\n".encode())
    path.write_bytes(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--sdk", default=os.environ.get("ANDROID_HOME", r"C:\Android\Sdk"))
    parser.add_argument("--workspace-perf", action="store_true", help="measure a large synthetic workspace on the device")
    args = parser.parse_args()
    sdk = Path(args.sdk); apk = ROOT / "app/build/final.apk"
    check_alignment(apk)
    suffix = uuid.uuid4().hex
    output = ROOT / "build/fix-validation" / ("device-" + suffix)
    output.mkdir(parents=True)
    remote = "/data/local/tmp/rustpdf-regression-" + suffix
    adb = ["adb", "-s", args.serial]
    def run(command, **kw):
        return subprocess.run([str(x) for x in command], check=True, **kw)
    run(adb + ["get-state"])
    classes = output / "classes"; classes.mkdir()
    dex = output / "dex"; dex.mkdir()
    platform = sdk / "platforms/android-36/android.jar"
    classpath = os.pathsep.join([str(platform), str(ROOT / "app/build/classes")])
    sources = [ROOT / "tools/device_regression/RegressionTest.java",
               ROOT / "tools/device_regression/WorkspaceRegression.java",
               ROOT / "tools/novel_test/EpubRegressionTest.java",
               ROOT / "tools/next_volume_test/BackupRoundTripTest.java"]
    run(["javac", "--release", "8", "-encoding", "UTF-8", "-cp", classpath, "-d", classes, *sources])
    test_jar = output / "tests.jar"
    run(["jar", "--create", "--file", test_jar, "-C", classes, "."])
    run(["java", "-cp", sdk / "build-tools/36.0.0/lib/d8.jar", "com.android.tools.r8.D8", "--release", "--min-api", "24",
         "--lib", platform, "--classpath", ROOT / "app/build/classes-input.jar", "--output", dex, test_jar])
    fixtures = output / "fixtures"; fixtures.mkdir()
    build_pdf(str(fixtures / "normal.pdf"), 40)
    outline(fixtures / "outline-direct.pdf", "[3 0 R /Fit]", "")
    outline(fixtures / "outline-named.pdf", "(chapter)", "/Names << /Dests << /Names [(chapter) [3 0 R /Fit]] >> >>")
    outline(fixtures / "outline-legacy.pdf", "/chapter", "/Dests << /chapter << /D [3 0 R /Fit] >> >>")
    (fixtures / "three-pages.cbr").write_bytes(base64.b64decode(RAR_FIXTURE))
    with zipfile.ZipFile(apk) as archive:
        for name in ["libpdftool_core.so", "libunrar_jni.so"]:
            (fixtures / name).write_bytes(archive.read("lib/arm64-v8a/" + name))
    try:
        run(adb + ["shell", "mkdir", "-p", remote])
        for file in fixtures.iterdir(): run(adb + ["push", file, remote + "/" + file.name], stdout=subprocess.DEVNULL)
        run(adb + ["push", apk, remote + "/app.apk"], stdout=subprocess.DEVNULL)
        run(adb + ["push", dex / "classes.dex", remote + "/tests.dex"], stdout=subprocess.DEVNULL)
        command = f"CLASSPATH={remote}/tests.dex:{remote}/app.apk app_process64 -Djava.library.path={remote} /system/bin com.rita.pdftool.RegressionTest {remote}"
        # Device-side timeout also prevents leaving a runaway process if the host is interrupted.
        result = subprocess.run(adb + ["shell", "timeout 60 sh -c '" + command + "'"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=75)
        log = result.stdout.decode("utf-8", "replace")
        (output / "device.log").write_text(log, encoding="utf-8")
        print(log)
        if result.returncode or "DEVICE REGRESSION COMPLETE" not in log:
            raise RuntimeError(f"Device regressions failed, exit={result.returncode}; log: {output / 'device.log'}")
        workspace = f"CLASSPATH={remote}/tests.dex:{remote}/app.apk app_process64 /system/bin com.rita.pdftool.WorkspaceRegression {remote}"
        if args.workspace_perf:
            workspace += " perf"
        result = subprocess.run(adb + ["shell", "timeout 30 sh -c '" + workspace + "'"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=45)
        log = result.stdout.decode("utf-8", "replace")
        (output / "workspace.log").write_text(log, encoding="utf-8")
        print(log)
        if result.returncode or "WORKSPACE REGRESSION COMPLETE" not in log:
            raise RuntimeError(f"Workspace regressions failed, exit={result.returncode}; log: {output / 'workspace.log'}")
    finally:
        if not re.fullmatch(r"/data/local/tmp/rustpdf-regression-[0-9a-f]{32}", remote):
            raise RuntimeError("Unexpected cleanup directory")
        resolved = subprocess.run(adb + ["shell", "readlink", "-f", remote], capture_output=True, text=True)
        if resolved.returncode == 0 and resolved.stdout.strip() == remote:
            run(adb + ["shell", "rm", "-rf", remote])
    print("Saved device results:", output / "device.log")


if __name__ == "__main__":
    main()
