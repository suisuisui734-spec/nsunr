#!/usr/bin/env python3
"""Verify the structural contents of the NSUNR debug APK.

This is a packaging check only. It does not execute Box64, Wine, Vulkan, audio,
input, or the game on an Android device.
"""
from __future__ import annotations

import argparse
import struct
import sys
import zipfile
from pathlib import PurePosixPath

EXPECTED_NATIVE = "lib/arm64-v8a/libnsunr_native.so"
RUNTIME_ARCHIVE = "assets/rootfs_minimal.tar.xz"
RUNTIME_CHECKSUM = "assets/rootfs_minimal.tar.xz.sha256"
REQUIRED_ENTRIES = ("AndroidManifest.xml", "classes.dex", EXPECTED_NATIVE)


def fail(message: str) -> None:
    raise SystemExit(f"[apk-audit][ERROR] {message}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", help="Path to the APK produced by assembleDebug")
    args = parser.parse_args()

    try:
        with zipfile.ZipFile(args.apk) as apk:
            bad_entry = apk.testzip()
            if bad_entry is not None:
                fail(f"ZIP CRC check failed for {bad_entry}")

            names = set(apk.namelist())
            for entry in REQUIRED_ENTRIES:
                if entry not in names:
                    fail(f"Required APK entry missing: {entry}")

            native_abis = {
                PurePosixPath(name).parts[1]
                for name in names
                if name.startswith("lib/") and len(PurePosixPath(name).parts) >= 3
            }
            if native_abis != {"arm64-v8a"}:
                fail(f"Unexpected native ABI set: {sorted(native_abis)}")

            elf = apk.read(EXPECTED_NATIVE)
            if len(elf) < 20 or elf[:4] != b"\\x7fELF":
                fail("Native bridge is not a valid ELF header")
            if elf[4] != 2 or elf[5] != 1:
                fail("Native bridge must be ELF64 little-endian")
            machine = struct.unpack_from("<H", elf, 18)[0]
            if machine != 183:
                fail(f"Native bridge e_machine={machine}; expected AArch64 (183)")

            has_archive = RUNTIME_ARCHIVE in names
            has_checksum = RUNTIME_CHECKSUM in names
            if has_archive != has_checksum:
                fail("Runtime archive and SHA-256 sidecar must be included together")

            if has_archive:
                checksum_text = apk.read(RUNTIME_CHECKSUM).decode("ascii").strip()
                digest = checksum_text.split()[0] if checksum_text else ""
                if len(digest) != 64 or any(c not in "0123456789abcdefABCDEF" for c in digest):
                    fail("Runtime checksum sidecar does not begin with a SHA-256 digest")
                import hashlib
                actual = hashlib.sha256(apk.read(RUNTIME_ARCHIVE)).hexdigest()
                if actual.lower() != digest.lower():
                    fail("Embedded runtime archive SHA-256 does not match its sidecar")

            print("[apk-audit] ZIP integrity: PASS")
            print("[apk-audit] Required Android entries: PASS")
            print("[apk-audit] Native ABI: arm64-v8a / AArch64: PASS")
            print(f"[apk-audit] Runtime payload: {'present (checksum matched)' if has_archive else 'not bundled (shell build)'}")
            print("[apk-audit] NOTE: Structural APK validation is not an on-device runtime test.")
            return 0
    except (OSError, zipfile.BadZipFile, UnicodeDecodeError) as error:
        fail(f"Unable to inspect APK: {error}")
    return 1


if __name__ == "__main__":
    sys.exit(main())
