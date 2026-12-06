#!/usr/bin/env python3
"""Safely materialize a runtime tree while dereferencing only in-root symlinks.

Symlinks are resolved during packaging and emitted as ordinary files/directories,
so the Android installer can continue rejecting link entries. Hardlinks are
copied as independent files. This is a packaging-time transform, not a runtime
sandbox; the input tree must not be modified concurrently by another process.
"""
from __future__ import annotations

import argparse
import os
import shutil
import stat
import sys
from dataclasses import dataclass
from pathlib import Path


class MaterializeError(RuntimeError):
    """Raised when the input tree cannot be safely flattened."""


@dataclass
class Limits:
    max_entries: int
    max_bytes: int
    entries: int = 0
    copied_bytes: int = 0

    def add_entry(self) -> None:
        self.entries += 1
        if self.entries > self.max_entries:
            raise MaterializeError(f"entry count exceeds limit ({self.max_entries})")

    def add_bytes(self, amount: int) -> None:
        if amount < 0 or amount > self.max_bytes - self.copied_bytes:
            raise MaterializeError(f"expanded payload exceeds limit ({self.max_bytes} bytes)")
        self.copied_bytes += amount


def _inside_root(path: Path, root: Path) -> Path:
    try:
        resolved = path.resolve(strict=True)
        resolved.relative_to(root)
    except (OSError, RuntimeError, ValueError) as exc:
        raise MaterializeError(f"symlink target is broken, cyclic, or outside root: {path}") from exc
    return resolved


def _copy_regular(source: Path, destination: Path, mode: int, limits: Limits) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    total = 0
    try:
        with source.open("rb") as reader, destination.open("xb") as writer:
            while True:
                chunk = reader.read(1024 * 1024)
                if not chunk:
                    break
                limits.add_bytes(len(chunk))
                total += len(chunk)
                writer.write(chunk)
            writer.flush()
            os.fsync(writer.fileno())
        os.chmod(destination, mode & 0o777)
    except Exception:
        destination.unlink(missing_ok=True)
        raise


def _copy_directory(
    source_dir: Path,
    destination_dir: Path,
    root: Path,
    limits: Limits,
    ancestors: frozenset[tuple[int, int]],
) -> None:
    info = source_dir.stat()
    identity = (info.st_dev, info.st_ino)
    if identity in ancestors:
        raise MaterializeError(f"directory symlink cycle detected at: {source_dir}")
    next_ancestors = ancestors | {identity}
    destination_dir.mkdir(parents=True, exist_ok=True)

    try:
        entries = sorted(os.scandir(source_dir), key=lambda item: item.name)
    except OSError as exc:
        raise MaterializeError(f"cannot list directory {source_dir}: {exc}") from exc

    with_entries = entries
    try:
        for entry in with_entries:
            if entry.name in {".", ".."} or os.sep in entry.name or (os.altsep and os.altsep in entry.name):
                raise MaterializeError(f"invalid filesystem entry name: {entry.name!r}")
            limits.add_entry()
            source = Path(entry.path)
            destination = destination_dir / entry.name
            try:
                link_info = entry.stat(follow_symlinks=False)
                if stat.S_ISLNK(link_info.st_mode):
                    resolved = _inside_root(source, root)
                    target_info = resolved.stat()
                    if stat.S_ISDIR(target_info.st_mode):
                        _copy_directory(resolved, destination, root, limits, next_ancestors)
                    elif stat.S_ISREG(target_info.st_mode):
                        _copy_regular(resolved, destination, target_info.st_mode, limits)
                    else:
                        raise MaterializeError(f"symlink points to unsupported file type: {source}")
                elif stat.S_ISDIR(link_info.st_mode):
                    _copy_directory(source, destination, root, limits, next_ancestors)
                elif stat.S_ISREG(link_info.st_mode):
                    _copy_regular(source, destination, link_info.st_mode, limits)
                else:
                    raise MaterializeError(f"unsupported special filesystem entry: {source}")
            except OSError as exc:
                raise MaterializeError(f"cannot materialize {source}: {exc}") from exc
    finally:
        for entry in with_entries:
            entry.close()


def materialize(source: Path, destination: Path, max_entries: int, max_bytes: int) -> Limits:
    root = source.resolve(strict=True)
    if not root.is_dir():
        raise MaterializeError(f"source is not a directory: {root}")
    if destination.exists() or destination.is_symlink():
        raise MaterializeError(f"destination already exists: {destination}")
    destination_parent = destination.parent.resolve(strict=True)
    target = destination_parent / destination.name
    try:
        target.relative_to(root)
    except ValueError:
        pass
    else:
        raise MaterializeError("destination must be outside the source runtime tree")

    limits = Limits(max_entries=max_entries, max_bytes=max_bytes)
    try:
        _copy_directory(root, destination, root, limits, frozenset())
    except Exception:
        shutil.rmtree(destination, ignore_errors=True)
        raise
    return limits


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--destination", required=True, type=Path)
    parser.add_argument("--max-entries", type=int, default=200_000)
    parser.add_argument("--max-bytes", type=int, default=12 * 1024**3)
    args = parser.parse_args()
    if args.max_entries <= 0 or args.max_bytes <= 0:
        parser.error("limits must be positive")
    try:
        result = materialize(args.source, args.destination, args.max_entries, args.max_bytes)
    except (MaterializeError, OSError) as exc:
        print(f"[runtime-materialize][ERROR] {exc}", file=sys.stderr)
        return 1
    print(f"[runtime-materialize] entries={result.entries} bytes={result.copied_bytes}")
    print("[runtime-materialize] symlinks dereferenced in-root; hardlinks copied")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
