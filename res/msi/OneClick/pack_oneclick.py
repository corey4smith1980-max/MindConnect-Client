#!/usr/bin/env python3
"""Append an MSI to the one-click stub.

Layout, also read by res/msi/OneClick/oneclick.cpp:
    stub bytes || MSI bytes || little-endian uint64 MSI length
"""

from __future__ import annotations

import argparse
import struct
import sys
from pathlib import Path

MSI_MAGIC = bytes.fromhex("D0CF11E0A1B11AE1")


def pack(stub: bytes, msi: bytes) -> bytes:
    if not msi.startswith(MSI_MAGIC):
        raise ValueError("payload is not an MSI (missing OLE header)")
    if len(msi) == 0:
        raise ValueError("MSI is empty")
    return stub + msi + struct.pack("<Q", len(msi))


def payload_length(blob: bytes) -> int:
    if len(blob) < 8 + len(MSI_MAGIC):
        raise ValueError("installer is too small")
    (length,) = struct.unpack_from("<Q", blob, len(blob) - 8)
    start = len(blob) - 8 - length
    if length < len(MSI_MAGIC) or start < 0:
        raise ValueError("installer trailer is invalid")
    if blob[start : start + len(MSI_MAGIC)] != MSI_MAGIC:
        raise ValueError("installer payload is not an MSI")
    return length


def self_test() -> None:
    stub = b"stub-bytes"
    msi = MSI_MAGIC + b"rest-of-package"
    packed = pack(stub, msi)
    assert packed.startswith(stub)
    assert payload_length(packed) == len(msi)
    assert packed[len(stub) : len(stub) + len(msi)] == msi
    try:
        pack(stub, b"not-an-msi")
    except ValueError:
        pass
    else:
        raise AssertionError("non-MSI payload was accepted")
    print("pack_oneclick self-test ok")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--stub", type=Path)
    parser.add_argument("--msi", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    if not args.stub or not args.msi or not args.output:
        parser.error("--stub, --msi, and --output are required")
    packed = pack(args.stub.read_bytes(), args.msi.read_bytes())
    payload_length(packed)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(packed)
    print(f"wrote {args.output} ({len(packed)} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
