#!/usr/bin/env python3
"""Check the Shizuku reflection entry point in the final, minified APK."""

import re
import struct
import sys
import zipfile

SERVICE = b"Lcom/vrec/app/shizuku/ShizukuShellService;"
ACC_PUBLIC = 0x1


def has_public_constructor(dex):
    def u32(offset):
        return struct.unpack_from("<I", dex, offset)[0]

    def u16(offset):
        return struct.unpack_from("<H", dex, offset)[0]

    def uleb128(offset):
        value = 0
        for shift in range(0, 35, 7):
            byte = dex[offset]
            offset += 1
            value |= (byte & 0x7F) << shift
            if not byte & 0x80:
                return value, offset
        raise ValueError("Invalid DEX ULEB128")

    def string(index):
        _, start = uleb128(u32(u32(60) + 4 * index))
        return dex[start:dex.index(0, start)]

    def descriptor(type_index):
        return string(u32(u32(68) + 4 * type_index))

    # DEX header offsets identify the string, type, prototype, method and class tables.
    for index in range(u32(96)):
        cls = u32(100) + 32 * index
        if descriptor(u32(cls)) != SERVICE:
            continue
        offset = u32(cls + 24)
        if not offset or not u32(cls + 4) & ACC_PUBLIC:
            return False
        static_fields, offset = uleb128(offset)
        instance_fields, offset = uleb128(offset)
        direct_methods, offset = uleb128(offset)
        _, offset = uleb128(offset)  # Virtual methods cannot be constructors.
        for _ in range(2 * (static_fields + instance_fields)):
            _, offset = uleb128(offset)
        method_index = 0
        for _ in range(direct_methods):
            delta, offset = uleb128(offset)
            flags, offset = uleb128(offset)
            code_offset, offset = uleb128(offset)
            method_index += delta
            method = u32(92) + 8 * method_index
            proto = u32(76) + 12 * u16(method + 2)
            if (string(u32(method + 4)) == b"<init>" and flags & ACC_PUBLIC
                    and u32(proto + 8) == 0 and code_offset):
                return True
        return False
    return False


with zipfile.ZipFile(sys.argv[1]) as apk:
    for name in apk.namelist():
        if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name) and has_public_constructor(apk.read(name)):
            print(f"{name}: ShizukuShellService public no-argument constructor verified")
            break
    else:
        sys.exit("Missing public ShizukuShellService() in release APK; check R8 keep rules")
