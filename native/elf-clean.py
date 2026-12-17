#!/usr/bin/env python3
"""Removes dynamic-section entries the Android 5 and 6 linkers don't know, in place.

Their linker prints "WARNING: linker: ... unused DT entry" and "Unsupported flags DT_FLAGS_1" to
stderr on every run for GNU_HASH, symbol versions and the PIE flag. Root scripts read that stderr
together with the output, so the warnings would end up in what they parse. The binary must also
carry a SysV DT_HASH (link with --hash-style=both). Same idea as termux-elf-cleaner.

usage: elf-clean.py FILE...
"""
import struct
import sys

DROP = {
    0x6FFFFEF5,  # DT_GNU_HASH
    0x6FFFFFF0,  # DT_VERSYM
    0x6FFFFFFC,  # DT_VERDEF
    0x6FFFFFFD,  # DT_VERDEFNUM
    0x6FFFFFFE,  # DT_VERNEED
    0x6FFFFFFF,  # DT_VERNEEDNUM
}
DT_NULL, DT_HASH, DT_FLAGS_1 = 0, 4, 0x6FFFFFFB
DF_1_NOW = 0x1
PT_DYNAMIC = 2


def clean(path):
    with open(path, "rb") as f:
        data = bytearray(f.read())
    if data[:4] != b"\x7fELF":
        sys.exit(f"{path}: not an ELF file")
    is64 = data[4] == 2
    if data[5] != 1:
        sys.exit(f"{path}: not little-endian")
    if is64:
        phoff, = struct.unpack_from("<Q", data, 0x20)
        phentsize, phnum = struct.unpack_from("<HH", data, 0x36)
        ent, fmt = 16, "<qQ"
    else:
        phoff, = struct.unpack_from("<I", data, 0x1C)
        phentsize, phnum = struct.unpack_from("<HH", data, 0x2A)
        ent, fmt = 8, "<iI"
    dyn = None
    for i in range(phnum):
        p = phoff + i * phentsize
        if struct.unpack_from("<I", data, p)[0] != PT_DYNAMIC:
            continue
        if is64:
            off, = struct.unpack_from("<Q", data, p + 8)
            size, = struct.unpack_from("<Q", data, p + 32)
        else:
            off, = struct.unpack_from("<I", data, p + 4)
            size, = struct.unpack_from("<I", data, p + 16)
        dyn = (off, size)
    if dyn is None:
        sys.exit(f"{path}: no dynamic section")
    off, size = dyn
    entries = []
    for i in range(size // ent):
        tag, val = struct.unpack_from(fmt, data, off + i * ent)
        if tag == DT_NULL:
            break
        entries.append((tag, val))
    if not any(t == DT_HASH for t, _ in entries):
        sys.exit(f"{path}: no DT_HASH; link with -Wl,--hash-style=both")
    kept = []
    for tag, val in entries:
        if tag in DROP:
            continue
        if tag == DT_FLAGS_1:
            val &= DF_1_NOW
            if not val:
                continue
        kept.append((tag, val))
    for i in range(size // ent):
        tag, val = kept[i] if i < len(kept) else (DT_NULL, 0)
        struct.pack_into(fmt, data, off + i * ent, tag, val)
    with open(path, "wb") as f:
        f.write(data)
    print(f"{path}: removed {len(entries) - len(kept)} dynamic entries")


for p in sys.argv[1:]:
    clean(p)
