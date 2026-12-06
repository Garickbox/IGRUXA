#!/usr/bin/env python3
"""Pads a compiled Sega Mega Drive ROM binary and patches ROM End + Checksum (0x18E)."""
import struct
import sys

def main():
    if len(sys.argv) < 2:
        print("Usage: fix_rom.py <rom.bin>")
        sys.exit(1)

    path = sys.argv[1]
    with open(path, "rb") as f:
        data = bytearray(f.read())

    if len(data) < 0x200 or data[0x100:0x110] != b"SEGA MEGA DRIVE ":
        raise RuntimeError("Invalid Mega Drive ROM header at 0x100")

    # Pad to at least 128 KB and a multiple of 64 KB
    target = max(128 * 1024, ((len(data) + 65535) // 65536) * 65536)
    if len(data) < target:
        data.extend(b"\xFF" * (target - len(data)))

    # Patch ROM End at 0x1A4
    struct.pack_into(">I", data, 0x1A4, len(data) - 1)

    # Compute 16-bit big-endian sum of 0x200..EOF and patch 0x18E
    checksum = 0
    for off in range(0x200, len(data), 2):
        checksum = (checksum + struct.unpack_from(">H", data, off)[0]) & 0xFFFF
    struct.pack_into(">H", data, 0x18E, checksum)

    with open(path, "wb") as f:
        f.write(data)

    print(f"Patched Mega Drive ROM {path}: size={len(data)} bytes, checksum=0x{checksum:04X}")

if __name__ == "__main__":
    main()
