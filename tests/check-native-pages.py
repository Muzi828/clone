"""Validate packaged 64-bit ELF load alignment, including compressed .so entries."""
import struct
import sys
import zipfile
from pathlib import Path


def check(apk):
    arches = set()
    with zipfile.ZipFile(apk) as archive:
        for path in archive.namelist():
            if not (path.startswith(("lib/arm64-v8a/", "lib/x86_64/")) and path.endswith(".so")):
                continue
            data = archive.read(path)
            if data[:6] != b"\x7fELF\x02\x01":
                raise ValueError(f"{path}: expected a 64-bit little endian ELF")
            phoff, = struct.unpack_from("<Q", data, 32)
            entsize, count = struct.unpack_from("<HH", data, 54)
            loads = []
            for i in range(count):
                kind, _, offset, va, _, _, _, alignment = struct.unpack_from(
                    "<IIQQQQQQ", data, phoff + i * entsize)
                if kind == 1:
                    if alignment < 16384 or alignment & (alignment - 1) or (offset - va) % alignment:
                        raise ValueError(f"{path}: PT_LOAD {i} incompatible with 16 KiB, align={alignment}")
                    loads.append(alignment)
            if not loads:
                raise ValueError(f"{path}: missing loadable segments")
            print(path, "PT_LOAD alignments", loads)
            arches.add(path.split("/")[1])
    if arches != {"arm64-v8a", "x86_64"}:
        raise ValueError("Expected both arm64-v8a and x86_64 libraries")


if __name__ == "__main__":
    check(Path(sys.argv[1]))
