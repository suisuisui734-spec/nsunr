"""Tests for deterministic runtime payload manifests."""
from __future__ import annotations

import hashlib
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import create_runtime_manifest as manifest  # noqa: E402


class RuntimeManifestTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.root = self.base / "rootfs"
        self.root.mkdir()
        self.output = self.base / "runtime-manifest.json"

    def tearDown(self) -> None:
        self.temp.cleanup()

    def test_manifest_is_sorted_and_deterministic(self) -> None:
        (self.root / "z.bin").write_bytes(b"z")
        (self.root / "lib").mkdir()
        (self.root / "lib" / "a.so").write_bytes(b"alpha")

        first = manifest.build_manifest(self.root)
        second = manifest.build_manifest(self.root)

        self.assertEqual(first, second)
        self.assertEqual([item["path"] for item in first["files"]], ["lib/a.so", "z.bin"])
        self.assertEqual(first["file_count"], 2)
        self.assertEqual(first["entry_count"], 3)
        self.assertEqual(first["total_bytes"], 6)
        self.assertEqual(first["files"][0]["sha256"], hashlib.sha256(b"alpha").hexdigest())

    def test_content_change_changes_digest(self) -> None:
        target = self.root / "payload"
        target.write_bytes(b"before")
        first = manifest.build_manifest(self.root)
        target.write_bytes(b"after!")
        second = manifest.build_manifest(self.root)
        self.assertNotEqual(first["files"][0]["sha256"], second["files"][0]["sha256"])

    def test_rejects_symlinks(self) -> None:
        outside = self.base / "outside"
        outside.write_text("external")
        (self.root / "link").symlink_to(outside)
        with self.assertRaisesRegex(manifest.ManifestError, "symlink"):
            manifest.build_manifest(self.root)

    def test_rejects_special_files(self) -> None:
        if not hasattr(os, "mkfifo"):
            self.skipTest("FIFO is not supported on this platform")
        os.mkfifo(self.root / "pipe")
        with self.assertRaisesRegex(manifest.ManifestError, "special file"):
            manifest.build_manifest(self.root)

    def test_enforces_entry_limit_including_directories(self) -> None:
        (self.root / "folder").mkdir()
        (self.root / "folder" / "file").write_text("x")
        with self.assertRaisesRegex(manifest.ManifestError, "entry count"):
            manifest.build_manifest(self.root, max_entries=1)

    def test_enforces_total_byte_limit(self) -> None:
        (self.root / "large").write_bytes(b"12345")
        with self.assertRaisesRegex(manifest.ManifestError, "byte limit"):
            manifest.build_manifest(self.root, max_bytes=4)

    def test_manifest_output_must_be_outside_root(self) -> None:
        with self.assertRaisesRegex(manifest.ManifestError, "outside"):
            manifest.create_manifest(self.root, self.root / "manifest.json")

    def test_writes_valid_json_atomically(self) -> None:
        (self.root / "file").write_text("data")
        result = manifest.create_manifest(self.root, self.output)
        parsed = json.loads(self.output.read_text())
        self.assertEqual(parsed, result)
        self.assertEqual(parsed["algorithm"], "sha256")
        self.assertFalse(list(self.base.glob(".runtime-manifest.json.*.tmp")))

    def test_failed_replace_preserves_previous_manifest(self) -> None:
        self.output.write_text('{"previous":true}\n')
        payload = {"schema_version": 1}
        with patch.object(manifest.os, "replace", side_effect=OSError("simulated failure")):
            with self.assertRaisesRegex(manifest.ManifestError, "atomically write"):
                manifest.write_manifest(payload, self.output)
        self.assertEqual(json.loads(self.output.read_text()), {"previous": True})
        self.assertFalse(list(self.base.glob(".runtime-manifest.json.*.tmp")))


if __name__ == "__main__":
    unittest.main()
