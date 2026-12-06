#!/usr/bin/env python3
"""Create a deterministic SHA-256 manifest for a prepared runtime payload.

The manifest covers every regular file by relative POSIX path, byte length and
SHA-256. Symlinks and special files are rejected. The source tree must remain
immutable while this command runs; pre/post stat checks detect common concurrent
modifications but cannot provide a filesystem snapshot.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import stat
import sys
import tempfile
from pathlib import Path
from typing import Any

DEFAULT_MAX_ENTRIES = 200_000
DEFAULT_MAX_BYTES = 12 * 1024**3
CHUNK_SIZE = 1024 * 1024


class ManifestError(RuntimeError):
    """Raised when a runtime tree cannot be represented safely."""


def _is_within(path: Path, parent: Path) -> bool:
    try:
        path.relative_to(parent)
        return True
    except ValueError:
        return False


def _hash_file(path: Path, expected: os.stat_result, remaining: int) -> tuple[int, str]:
    digest = hashlib.sha256()
    total = 0
    try:
        with path.open("rb") as stream:
            before = os.fstat(stream.fileno())
            if (before.st_dev, before.st_ino, before.st_size) != (
                expected.st_dev, expected.st_ino, expected.st_size
            ):
                raise ManifestError(f"file changed before hashing: {path}")
            while True:
                chunk = stream.read(CHUNK_SIZE)
                if not chunk:
                    break
                total += len(chunk)
                if total > remaining:
                    raise ManifestError("runtime payload exceeds configured byte limit")
                digest.update(chunk)
            after = os.fstat(stream.fileno())
            if (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns) != (
                before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns
            ):
                raise ManifestError(f"file changed while hashing: {path}")
    except OSError as exc:
        raise ManifestError(f"cannot hash {path}: {exc}") from exc
    if total != expected.st_size:
        raise ManifestError(f"file size changed while hashing: {path}")
    return total, digest.hexdigest()


def build_manifest(
    root: Path,
    max_entries: int = DEFAULT_MAX_ENTRIES,
    max_bytes: int = DEFAULT_MAX_BYTES,
) -> dict[str, Any]:
    root = root.resolve(strict=True)
    if not root.is_dir():
        raise ManifestError(f"runtime root is not a directory: {root}")
    if max_entries <= 0 or max_bytes <= 0:
        raise ManifestError("entry and byte limits must be positive")

    records: list[dict[str, Any]] = []
    entry_count = 0
    total_bytes = 0

    def visit(directory: Path) -> None:
        nonlocal entry_count, total_bytes
        try:
            children = sorted(directory.iterdir(), key=lambda item: item.name)
        except OSError as exc:
            raise ManifestError(f"cannot list directory {directory}: {exc}") from exc

        for path in children:
            entry_count += 1
            if entry_count > max_entries:
                raise ManifestError(f"entry count exceeds configured limit ({max_entries})")
            try:
                info = path.lstat()
            except OSError as exc:
                raise ManifestError(f"cannot stat {path}: {exc}") from exc

            if stat.S_ISLNK(info.st_mode):
                raise ManifestError(f"symlink is not allowed in runtime payload: {path}")
            if stat.S_ISDIR(info.st_mode):
                visit(path)
                continue
            if not stat.S_ISREG(info.st_mode):
                raise ManifestError(f"special file is not allowed in runtime payload: {path}")

            relative = path.relative_to(root).as_posix()
            if not relative or relative.startswith("/") or "\\x00" in relative:
                raise ManifestError(f"invalid relative path: {relative!r}")
            size, sha256 = _hash_file(path, info, max_bytes - total_bytes)
            total_bytes += size
            records.append({"path": relative, "size": size, "sha256": sha256})

    visit(root)
    records.sort(key=lambda item: item["path"])
    return {
        "schema_version": 1,
        "algorithm": "sha256",
        "file_count": len(records),
        "entry_count": entry_count,
        "total_bytes": total_bytes,
        "files": records,
    }


def write_manifest(manifest: dict[str, Any], output: Path) -> None:
    output_parent = output.parent.resolve(strict=True)
    output_path = output_parent / output.name
    payload = (json.dumps(manifest, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")
    temporary_name: str | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="wb", prefix=f".{output.name}.", suffix=".tmp",
            dir=output_parent, delete=False
        ) as stream:
            temporary_name = stream.name
            stream.write(payload)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary_name, output_path)
        temporary_name = None
        directory_fd = os.open(output_parent, os.O_RDONLY)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    except OSError as exc:
        raise ManifestError(f"cannot atomically write manifest {output_path}: {exc}") from exc
    finally:
        if temporary_name is not None:
            try:
                os.unlink(temporary_name)
            except FileNotFoundError:
                pass


def create_manifest(
    root: Path,
    output: Path,
    max_entries: int = DEFAULT_MAX_ENTRIES,
    max_bytes: int = DEFAULT_MAX_BYTES,
) -> dict[str, Any]:
    resolved_root = root.resolve(strict=True)
    resolved_output_parent = output.parent.resolve(strict=True)
    resolved_output = resolved_output_parent / output.name
    if _is_within(resolved_output, resolved_root):
        raise ManifestError("manifest output must be outside the runtime root")
    manifest = build_manifest(resolved_root, max_entries, max_bytes)
    write_manifest(manifest, resolved_output)
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rootfs", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--max-entries", type=int, default=DEFAULT_MAX_ENTRIES)
    parser.add_argument("--max-bytes", type=int, default=DEFAULT_MAX_BYTES)
    args = parser.parse_args()
    try:
        manifest = create_manifest(args.rootfs, args.output, args.max_entries, args.max_bytes)
    except (ManifestError, OSError) as exc:
        print(f"[runtime-manifest][ERROR] {exc}", file=sys.stderr)
        return 1
    print(f"[runtime-manifest] files={manifest['file_count']} entries={manifest['entry_count']} bytes={manifest['total_bytes']}")
    print(f"[runtime-manifest] sha256 manifest written: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
