#!/usr/bin/env python3
"""Extract the ext4 Android system partition from Google's pinned GPT emulator image."""
import struct
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as archive, archive.open("arm64-v8a/system.img") as image:
    image.seek(512)
    header = image.read(512)
    if header[:8] != b"EFI PART":
        raise SystemExit("Expected a GPT header in the Google system image")
    table_lba, entries, entry_size = struct.unpack_from("<QII", header, 72)
    if entries > 256 or entry_size != 128:
        raise SystemExit("Unsupported GPT table dimensions")
    image.seek(table_lba * 512)
    candidates = []
    for _ in range(entries):
        entry = image.read(entry_size)
        if entry[:16] == bytes(16):
            continue
        start, end = struct.unpack_from("<QQ", entry, 32)
        name = entry[56:128].decode("utf-16-le").rstrip("\x00")
        candidates.append((name, start, end))
    matches = [part for part in candidates if part[0].lower() == "system"]
    if len(matches) != 1 and len(candidates) == 1:
        matches = candidates
    if len(matches) != 1:
        raise SystemExit(f"Ambiguous system partition: {candidates}")
    name, start, end = matches[0]
    print(f"Extracting {name!r} at sectors {start} through {end}")
    image.seek(start * 512)
    size = (end - start + 1) * 512
    remaining = size
    zero = bytes(1 << 20)
    with open(sys.argv[2], "wb") as output:
        while remaining:
            block = image.read(min(remaining, len(zero)))
            if not block:
                raise SystemExit("Truncated Google system image")
            if block == zero:
                output.seek(len(block), 1)
            else:
                output.write(block)
            remaining -= len(block)
        output.truncate(size)
