#!/usr/bin/env python3
"""Adds classes*.dex to an APK produced by `aapt package`.

aapt writes the manifest, resources and assets but knows nothing about D8.
This script copies every entry of the base APK and appends the dex files
uncompressed and 4-byte aligned, which is what ART mmaps on Android 10.
"""
import os
import struct
import sys
import zipfile

ALIGN = 4


def write_aligned(zf: zipfile.ZipFile, name: str, data: bytes) -> None:
    offset = zf.fp.tell()
    pad = (-(offset + 30 + len(name.encode("utf-8")) + 4)) % ALIGN
    extra = struct.pack("<HH", 0xD935, pad) + b"\x00" * pad
    info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
    info.compress_type = zipfile.ZIP_STORED
    info.external_attr = 0o644 << 16
    info.extra = extra
    zf.writestr(info, data)


def main() -> int:
    if len(sys.argv) < 4:
        print(__doc__)
        return 2
    base, dex_dir, out = sys.argv[1], sys.argv[2], sys.argv[3]
    dex_files = sorted(
        f for f in os.listdir(dex_dir)
        if f.startswith("classes") and f.endswith(".dex")
    )
    if not dex_files:
        print("no dex files in", dex_dir)
        return 1

    with zipfile.ZipFile(base) as src, zipfile.ZipFile(out, "w") as dst:
        for info in src.infolist():
            if info.filename.startswith("classes") and info.filename.endswith(".dex"):
                continue
            if info.filename.startswith("META-INF/"):
                continue
            data = src.read(info.filename)
            # resources.arsc must be uncompressed on modern Android; aapt
            # already stores it that way, every other entry keeps its method.
            if info.filename == "resources.arsc":
                write_aligned(dst, info.filename, data)
            else:
                dst.writestr(info, data)
        for dex in dex_files:
            with open(os.path.join(dex_dir, dex), "rb") as fp:
                write_aligned(dst, dex, fp.read())

    print("wrote %s (%d bytes) with %s" % (out, os.path.getsize(out), ", ".join(dex_files)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
