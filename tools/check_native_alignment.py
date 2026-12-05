"""Check every ELF PT_LOAD in a native library or APK for 16 KiB page compatibility.

Source: https://developer.android.com/guide/practices/page-sizes
Only reads headers, never executes inspected files. No NDK tools required.
"""
import argparse
from pathlib import Path
import struct
import zipfile

PAGE = 16384


def validate_elf(data, label="ELF"):
    def fail(message):
        raise ValueError(f"{label}: {message}")
    if len(data) < 16 or data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] not in (1, 2):
        fail("not a supported ELF")
    endian = "<" if data[5] == 1 else ">"
    wide = data[4] == 2
    fmt = endian + ("HHIQQQIHHHHHH" if wide else "HHIIIIIHHHHHH")
    try:
        header = struct.unpack_from(fmt, data, 16)
        offset, entry_size, count = header[4], header[8], header[9]
        segment_fmt = endian + ("IIQQQQQQ" if wide else "IIIIIIII")
        size = struct.calcsize(segment_fmt)
        if entry_size < size or not count or offset + entry_size * count > len(data):
            fail("invalid program-header table")
        loads = 0
        for i in range(count):
            segment = struct.unpack_from(segment_fmt, data, offset + i * entry_size)
            if segment[0] != 1:
                continue
            loads += 1
            file_offset, address, align = (segment[2], segment[3], segment[7]) if wide else (segment[1], segment[2], segment[7])
            if align < PAGE or align & (align - 1) or (address - file_offset) % PAGE:
                fail(f"PT_LOAD {i} is not 16 KiB aligned (align={align:#x})")
        if not loads:
            fail("missing PT_LOAD")
    except struct.error as error:
        fail(f"truncated ELF: {error}")


def check(path):
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as archive:
            libraries = [name for name in archive.namelist() if name.startswith("lib/") and name.endswith(".so")]
            if not libraries:
                raise ValueError(f"{path}: no native libraries")
            for name in libraries:
                validate_elf(archive.read(name), name)
                print(f"PASS 16 KiB ELF: {name}")
    else:
        validate_elf(Path(path).read_bytes(), str(path))
        print(f"PASS 16 KiB ELF: {path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", nargs="+")
    args = parser.parse_args()
    try:
        for path in args.paths:
            check(path)
    except (ValueError, OSError, zipfile.BadZipFile) as error:
        parser.exit(1, str(error) + "\n")
