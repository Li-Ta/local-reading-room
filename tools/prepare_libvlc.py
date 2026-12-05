"""Prepare the pinned upstream LibVLC Android artifact for our arm64 APK."""
import hashlib
import shutil
import sys
import urllib.request
import zipfile
from pathlib import Path

VERSION = "3.7.7"
SHA256 = "b48dab96e0e90e34cce3861963500c144a5aadb1b249d501d6a4b104d849e61b"
URL = ("https://repo.maven.apache.org/maven2/org/videolan/android/libvlc-all/"
       f"{VERSION}/libvlc-all-{VERSION}.aar")
FILES = ("classes.jar", "jni/arm64-v8a/libc++_shared.so", "jni/arm64-v8a/libvlc.so",
         "jni/arm64-v8a/libvlcjni.so")


def main(output):
    output = Path(output)
    cache = Path(__file__).resolve().parent.parent / "build" / "dependencies"
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / f"libvlc-all-{VERSION}.aar"
    if not archive.is_file():
        tmp = archive.with_suffix(".download")
        with urllib.request.urlopen(URL, timeout=45) as response, tmp.open("wb") as dest:
            shutil.copyfileobj(response, dest)
        if digest(tmp) != SHA256:
            tmp.unlink()
            raise SystemExit("LibVLC download checksum mismatch")
        tmp.replace(archive)
    if digest(archive) != SHA256:
        raise SystemExit(f"LibVLC cache checksum mismatch: {archive}")
    with zipfile.ZipFile(archive) as z:
        for name in FILES:
            z.extract(name, output)
    print(f"    LibVLC {VERSION} verified (arm64-v8a)")


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


if __name__ == "__main__":
    main(sys.argv[1])
