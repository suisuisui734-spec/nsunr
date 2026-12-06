"""Tests for safe runtime-tree materialization."""
from __future__ import annotations

import os
import tempfile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from materialize_runtime import MaterializeError, materialize  # noqa: E402


class RuntimeMaterializeTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.source = self.base / "source"
        self.source.mkdir()
        self.destination = self.base / "output"

    def tearDown(self) -> None:
        self.temp.cleanup()

    def test_dereferences_file_and_directory_symlinks(self) -> None:
        (self.source / "lib").mkdir()
        (self.source / "lib" / "libfixture.so").write_bytes(b"ELF-data")
        (self.source / "bin").mkdir()
        (self.source / "bin" / "box64").write_bytes(b"binary")
        (self.source / "lib-link").symlink_to("lib", target_is_directory=True)
        (self.source / "box64-link").symlink_to("bin/box64")

        result = materialize(self.source, self.destination, 100, 1024)
        self.assertEqual((self.destination / "lib-link" / "libfixture.so").read_bytes(), b"ELF-data")
        self.assertEqual((self.destination / "box64-link").read_bytes(), b"binary")
        self.assertFalse((self.destination / "lib-link").is_symlink())
        self.assertFalse((self.destination / "box64-link").is_symlink())
        self.assertEqual(result.copied_bytes, len(b"ELF-data") * 2 + len(b"binary") * 2)

    def test_rejects_symlink_escape(self) -> None:
        outside = self.base / "outside"
        outside.write_text("not part of runtime")
        (self.source / "escape").symlink_to(outside)
        with self.assertRaisesRegex(MaterializeError, "outside root"):
            materialize(self.source, self.destination, 100, 1024)
        self.assertFalse(self.destination.exists())

    def test_rejects_broken_symlink(self) -> None:
        (self.source / "broken").symlink_to("missing")
        with self.assertRaises(MaterializeError):
            materialize(self.source, self.destination, 100, 1024)

    def test_rejects_directory_symlink_cycle(self) -> None:
        (self.source / "sub").mkdir()
        (self.source / "sub" / "back").symlink_to(self.source, target_is_directory=True)
        with self.assertRaisesRegex(MaterializeError, "cycle"):
            materialize(self.source, self.destination, 100, 1024)

    def test_copies_hardlinks_as_independent_files(self) -> None:
        original = self.source / "original"
        original.write_bytes(b"same inode")
        os.link(original, self.source / "alias")
        materialize(self.source, self.destination, 100, 1024)
        self.assertEqual((self.destination / "original").read_bytes(), b"same inode")
        self.assertEqual((self.destination / "alias").read_bytes(), b"same inode")
        self.assertNotEqual(
            (self.destination / "original").stat().st_ino,
            (self.destination / "alias").stat().st_ino,
        )

    def test_enforces_expanded_byte_limit(self) -> None:
        (self.source / "payload").write_bytes(b"12345")
        with self.assertRaisesRegex(MaterializeError, "expanded payload"):
            materialize(self.source, self.destination, 100, 4)
        self.assertFalse(self.destination.exists())

    def test_enforces_entry_limit(self) -> None:
        (self.source / "a").write_text("a")
        (self.source / "b").write_text("b")
        with self.assertRaisesRegex(MaterializeError, "entry count"):
            materialize(self.source, self.destination, 1, 1024)

    def test_rejects_existing_destination(self) -> None:
        self.destination.mkdir()
        with self.assertRaisesRegex(MaterializeError, "already exists"):
            materialize(self.source, self.destination, 100, 1024)


if __name__ == "__main__":
    unittest.main()
