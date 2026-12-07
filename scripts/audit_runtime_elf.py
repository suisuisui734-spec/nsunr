#!/usr/bin/env python3
"""Conservative recursive ELF preflight for an Android/Bionic runtime payload.

This checks ELF class, endianness, machine, interpreter, DT_NEEDED closure,
and unsafe RPATH/RUNPATH entries. It is an admission check, not proof that
Android linker namespaces or runtime behavior will work on a device.
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

ANDROID_AARCH64_SYSTEM_LIBS = frozenset({
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libz.so", "libEGL.so", "libGLESv2.so", "libvulkan.so",
    "libOpenSLES.so", "libaaudio.so", "libmediandk.so",
    "libnativewindow.so", "libjnigraphics.so", "libsync.so",
})
# Box64 can bridge these core guest ABI libraries to Android/Bionic.
# Graphics/media libraries are deliberately excluded: their guest-side
# availability must be packaged and audited rather than assumed from Android.
BOX64_X86_64_BRIDGED_LIBS = frozenset({"libc.so", "libm.so", "libdl.so"})
ELF_MAGIC = b"\x7fELF"
ANDROID_SYSTEM_SEARCH_PATHS = frozenset({"/system/lib64"})
MACHINE_AARCH64 = "AArch64"
MACHINE_X86_64 = "Advanced Micro Devices X86-64"
NEEDED_RE = re.compile(r"Shared library: \[(.*?)\]")
PATH_RE = re.compile(r"(?:Library rpath|Library runpath): \[(.*?)\]")
INTERPRETER_RE = re.compile(r"Requesting program interpreter:\s*([^\]\s]+)")


class AuditError(RuntimeError):
    """Raised when a runtime payload violates the admission contract."""


@dataclass(frozen=True)
class ElfInfo:
    path: Path
    needed: tuple[str, ...]
    search_paths: tuple[str, ...]
    interpreter: str | None
    machine: str


def run_readelf(readelf: str, *args: str) -> str:
    try:
        result = subprocess.run(
            [readelf, *args], check=True, capture_output=True, text=True
        )
    except FileNotFoundError as exc:
        raise AuditError(f"Required tool not found: {readelf}") from exc
    except subprocess.CalledProcessError as exc:
        detail = (exc.stderr or exc.stdout or "").strip()
        raise AuditError(f"readelf {' '.join(args)} failed: {detail}") from exc
    return result.stdout


def parse_elf_header(output: str, path: Path) -> str:
    if not re.search(r"Class:\s+ELF64\b", output):
        raise AuditError(f"{path}: expected ELF64")
    if not re.search(r"Data:\s+2's complement, little endian", output):
        raise AuditError(f"{path}: expected little-endian ELF")
    match = re.search(r"Machine:\s+(.+?)\s*$", output, re.MULTILINE)
    machine = match.group(1).strip() if match else ""
    if machine not in {MACHINE_AARCH64, MACHINE_X86_64}:
        raise AuditError(f"{path}: unsupported ELF machine {machine!r}")
    return machine


def parse_dynamic(output: str) -> tuple[tuple[str, ...], tuple[str, ...]]:
    needed = tuple(NEEDED_RE.findall(output))
    paths: list[str] = []
    for match in PATH_RE.findall(output):
        entries = match.split(":")
        if any(not part for part in entries):
            raise AuditError("Empty RPATH/RUNPATH component is unsafe")
        paths.extend(entries)
    for name in needed:
        if not name or "/" in name or name in {".", ".."}:
            raise AuditError(f"Invalid DT_NEEDED entry: {name!r}")
    return needed, tuple(paths)


def expand_search_path(entry: str, origin: Path, root: Path) -> Path:
    expanded = entry.replace("${ORIGIN}", str(origin)).replace("$ORIGIN", str(origin))
    if "$" in expanded:
        raise AuditError(f"Unsupported dynamic path token: {entry}")
    candidate = Path(expanded)
    if candidate.is_absolute() and str(candidate) in ANDROID_SYSTEM_SEARCH_PATHS:
        return candidate
    if not candidate.is_absolute():
        candidate = origin / candidate
    normalized = Path(os.path.normpath(str(candidate)))
    try:
        normalized.relative_to(root)
    except ValueError as exc:
        raise AuditError(f"RPATH/RUNPATH escapes runtime root: {entry}") from exc
    return normalized


def candidate_library_dirs(
    root: Path, elf_dir: Path, entries: Iterable[str], machine: str
) -> list[Path]:
    dirs = [elf_dir]
    dirs.extend(expand_search_path(item, elf_dir, root) for item in entries)
    common = ["lib", "lib64", "usr/lib", "usr/lib64"]
    if machine == MACHINE_AARCH64:
        common.extend(["lib/aarch64-linux-gnu", "usr/lib/aarch64-linux-gnu"])
    else:
        common.extend([
            "lib/x86_64-linux-android", "usr/lib/x86_64-linux-android",
            "lib/x86_64", "usr/lib/x86_64",
        ])
    dirs.extend(root / suffix for suffix in common)
    unique: list[Path] = []
    seen: set[str] = set()
    for directory in dirs:
        key = str(directory)
        if key not in seen:
            seen.add(key)
            unique.append(directory)
    return unique


def inspect_elf(path: Path, root: Path, readelf: str) -> ElfInfo:
    header = run_readelf(readelf, "-h", str(path))
    machine = parse_elf_header(header, path)

    program_headers = run_readelf(readelf, "-l", str(path))
    interpreter_match = INTERPRETER_RE.search(program_headers)
    interpreter = interpreter_match.group(1) if interpreter_match else None
    if interpreter is not None and interpreter != "/system/bin/linker64":
        raise AuditError(
            f"{path}: interpreter {interpreter!r} is not Android /system/bin/linker64"
        )

    dynamic = run_readelf(readelf, "-dW", str(path))
    needed, search_paths = parse_dynamic(dynamic)
    for item in search_paths:
        expand_search_path(item, path.parent, root)
    return ElfInfo(path=path, needed=needed, search_paths=search_paths,
                   interpreter=interpreter, machine=machine)


def allowed_system_libraries(machine: str, additional: set[str]) -> frozenset[str]:
    if machine == MACHINE_AARCH64:
        return ANDROID_AARCH64_SYSTEM_LIBS | additional
    if machine == MACHINE_X86_64:
        return BOX64_X86_64_BRIDGED_LIBS | additional
    raise AuditError(f"Unsupported ELF machine for system-library policy: {machine}")


def audit_root(root: Path, readelf: str, system_libs: set[str]) -> tuple[int, int]:
    root = root.resolve(strict=True)
    if not root.is_dir():
        raise AuditError(f"Runtime root is not a directory: {root}")

    elf_paths: list[Path] = []
    for path in root.rglob("*"):
        if path.is_symlink():
            raise AuditError(f"Symlink is not supported by the installer: {path}")
        if not path.is_file():
            continue
        try:
            with path.open("rb") as stream:
                if stream.read(4) == ELF_MAGIC:
                    elf_paths.append(path)
        except OSError as exc:
            raise AuditError(f"Cannot read {path}: {exc}") from exc

    if not elf_paths:
        raise AuditError(f"No ELF files found under runtime root: {root}")

    infos = [inspect_elf(path, root, readelf) for path in sorted(elf_paths)]
    machine_by_path = {info.path.resolve(): info.machine for info in infos}
    unresolved: list[str] = []
    for info in infos:
        search_dirs = candidate_library_dirs(
            root, info.path.parent, info.search_paths, info.machine
        )
        for needed in info.needed:
            compatible = False
            for directory in search_dirs:
                candidate = directory / needed
                if not candidate.is_file():
                    continue
                resolved = candidate.resolve()
                dependency_machine = machine_by_path.get(resolved)
                if dependency_machine is None:
                    try:
                        dependency_header = run_readelf(readelf, "-h", str(candidate))
                        dependency_machine = parse_elf_header(dependency_header, candidate)
                    except AuditError:
                        continue
                if dependency_machine == info.machine:
                    compatible = True
                    break
            # Apply an ABI-specific allowlist: Android's ARM64 graphics and
            # media libraries must never be assumed available to x86_64 guests.
            allowed_system = allowed_system_libraries(info.machine, system_libs)
            if not compatible and needed not in allowed_system:
                unresolved.append(
                    f"{info.path.relative_to(root)} ({info.machine}) -> {needed}"
                )


    if unresolved:
        formatted = "\n  ".join(unresolved)
        raise AuditError("Unresolved DT_NEEDED dependencies:\n  " + formatted)

    return len(infos), sum(len(info.needed) for info in infos)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rootfs", required=True, type=Path,
                        help="Root directory of the prepared runtime payload")
    parser.add_argument("--readelf", default="readelf",
                        help="readelf executable (default: readelf)")
    parser.add_argument("--system-lib", action="append", default=[],
                        help="Explicit additional system/bridge library name; applies to both ABIs; repeat as needed")
    args = parser.parse_args()

    try:
        count, dependency_count = audit_root(
            args.rootfs, args.readelf, set(args.system_lib)
        )
    except (AuditError, OSError) as exc:
        print(f"[elf-audit][ERROR] {exc}", file=sys.stderr)
        return 1

    print(f"[elf-audit] ELF files checked: {count}")
    print(f"[elf-audit] DT_NEEDED entries checked: {dependency_count}")
    print("[elf-audit] ABI/interpreter/dependency preflight: PASS")
    print("[elf-audit] NOTE: device linker namespaces and runtime behavior remain unverified.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
