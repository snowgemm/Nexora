#!/usr/bin/env python3
"""Fail release APK validation if JVM-only kotlinx.coroutines.debug classes remain in DEX."""

from __future__ import annotations

import argparse
import re
import struct
import sys
import zipfile
from pathlib import Path

DEBUG_DESCRIPTOR_PREFIX = "Lkotlinx/coroutines/debug/"
DEX_HEADER_SIZE = 112


def read_u32(data: bytes, offset: int, label: str) -> int:
    if offset < 0 or offset + 4 > len(data):
        raise ValueError(f"{label} offset is outside the DEX file")
    return struct.unpack_from("<I", data, offset)[0]


def read_uleb128(data: bytes, offset: int) -> tuple[int, int]:
    result = 0
    shift = 0
    for _ in range(5):
        if offset >= len(data):
            raise ValueError("Unexpected end of DEX while reading ULEB128")
        byte = data[offset]
        offset += 1
        result |= (byte & 0x7F) << shift
        if (byte & 0x80) == 0:
            return result, offset
        shift += 7
    raise ValueError("Invalid ULEB128 value in DEX")


def dex_class_descriptors(data: bytes) -> list[str]:
    if len(data) < DEX_HEADER_SIZE or not data.startswith(b"dex\n"):
        raise ValueError("Invalid or truncated DEX file")

    string_count = read_u32(data, 56, "string_ids_size")
    string_offset = read_u32(data, 60, "string_ids_off")
    type_count = read_u32(data, 64, "type_ids_size")
    type_offset = read_u32(data, 68, "type_ids_off")
    class_count = read_u32(data, 96, "class_defs_size")
    class_offset = read_u32(data, 100, "class_defs_off")

    if string_offset + string_count * 4 > len(data):
        raise ValueError("DEX string identifier table exceeds the file")
    if type_offset + type_count * 4 > len(data):
        raise ValueError("DEX type identifier table exceeds the file")
    if class_offset + class_count * 32 > len(data):
        raise ValueError("DEX class definition table exceeds the file")

    strings: list[str] = []
    for index in range(string_count):
        item_offset = read_u32(data, string_offset + index * 4, "string_data_off")
        _, cursor = read_uleb128(data, item_offset)
        terminator = data.find(b"\0", cursor)
        if terminator < 0:
            raise ValueError("Unterminated DEX string item")
        strings.append(data[cursor:terminator].decode("utf-8", errors="replace"))

    types: list[str] = []
    for index in range(type_count):
        descriptor_index = read_u32(data, type_offset + index * 4, "descriptor_idx")
        if descriptor_index >= len(strings):
            raise ValueError("DEX type descriptor references a missing string")
        types.append(strings[descriptor_index])

    descriptors: list[str] = []
    for index in range(class_count):
        class_index = read_u32(data, class_offset + index * 32, "class_idx")
        if class_index >= len(types):
            raise ValueError("DEX class definition references a missing type")
        descriptors.append(types[class_index])
    return descriptors


def dex_sort_key(name: str) -> int:
    if name == "classes.dex":
        return 1
    match = re.fullmatch(r"classes(\d+)\.dex", name)
    return int(match.group(1)) if match else 1_000_000


def audit_apk(apk_path: Path) -> bool:
    if not apk_path.is_file():
        raise FileNotFoundError(apk_path)

    with zipfile.ZipFile(apk_path) as apk:
        corrupt_entry = apk.testzip()
        if corrupt_entry:
            raise ValueError(f"Corrupt APK entry: {corrupt_entry}")

        dex_names = sorted(
            (name for name in apk.namelist() if re.fullmatch(r"classes\d*\.dex", name)),
            key=dex_sort_key,
        )
        if not dex_names:
            raise ValueError("APK contains no DEX files")

        matches: list[tuple[str, str]] = []
        for dex_name in dex_names:
            descriptors = dex_class_descriptors(apk.read(dex_name))
            matches.extend(
                (dex_name, descriptor)
                for descriptor in descriptors
                if descriptor.startswith(DEBUG_DESCRIPTOR_PREFIX)
            )

    if matches:
        print(f"FAIL: {apk_path}: JVM-only coroutine debug classes found:", file=sys.stderr)
        for dex_name, descriptor in matches:
            print(f"  {dex_name}: {descriptor}", file=sys.stderr)
        return False

    print(
        f"PASS: {apk_path}: no kotlinx.coroutines.debug class definitions "
        f"in {len(dex_names)} DEX file(s)"
    )
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apks", nargs="+", type=Path, help="Release APK files to inspect")
    args = parser.parse_args()

    passed = True
    for apk_path in args.apks:
        try:
            passed = audit_apk(apk_path) and passed
        except (OSError, ValueError, zipfile.BadZipFile) as error:
            print(f"ERROR: {apk_path}: {error}", file=sys.stderr)
            passed = False
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
