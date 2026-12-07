"""Unit tests for the conservative runtime ELF preflight."""
from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import audit_runtime_elf as auditor  # noqa: E402


HEADER = """ELF Header:
  Class:                             ELF64
  Data:                              2's complement, little endian
  Machine:                           AArch64
"""
HEADER_X86_64 = """ELF Header:
  Class:                             ELF64
  Data:                              2's complement, little endian
  Machine:                           Advanced Micro Devices X86-64
"""
PROGRAM_HEADERS = """Program Headers:
      [Requesting program interpreter: /system/bin/linker64]
"""
NO_NEEDED = "There is no dynamic section in this file.\n"


class RuntimeElfAuditTests(unittest.TestCase):
    def test_system_library_allowlist_is_architecture_specific(self) -> None:
        arm64 = auditor.allowed_system_libraries(auditor.MACHINE_AARCH64, set())
        x86_64 = auditor.allowed_system_libraries(auditor.MACHINE_X86_64, set())
        self.assertIn("libvulkan.so", arm64)
        self.assertNotIn("libvulkan.so", x86_64)
        self.assertIn("libc.so", x86_64)
        self.assertIn("libm.so", x86_64)
        self.assertIn("libdl.so", x86_64)

    def test_explicit_system_library_override_is_applied_to_both_abis(self) -> None:
        for machine in (auditor.MACHINE_AARCH64, auditor.MACHINE_X86_64):
            self.assertIn(
                "libcustom-bridge.so",
                auditor.allowed_system_libraries(machine, {"libcustom-bridge.so"}),
            )

    def test_parse_elf_header_accepts_x86_64_guest(self) -> None:
        self.assertEqual(
            auditor.parse_elf_header(HEADER_X86_64, Path("wine64")),
            auditor.MACHINE_X86_64,
        )

    def test_parse_dynamic_needed_and_runpath(self) -> None:
        needed, paths = auditor.parse_dynamic(
            " 0x1 (NEEDED) Shared library: [libc.so]\n"
            " 0x2 (RUNPATH) Library runpath: [$ORIGIN/../lib:/system/lib64]\n"
        )
        self.assertEqual(needed, ("libc.so",))
        self.assertEqual(paths, ("$ORIGIN/../lib", "/system/lib64"))

    def test_reject_needed_with_path_separator(self) -> None:
        with self.assertRaises(auditor.AuditError):
            auditor.parse_dynamic("Shared library: [../lib/libbad.so]\n")

    def test_reject_rpath_escape(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            origin = root / "bin"
            with self.assertRaises(auditor.AuditError):
                auditor.expand_search_path("$ORIGIN/../../outside", origin, root)

    def test_accept_explicit_android_system_library_directory(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            origin = root / "bin"
            self.assertEqual(
                auditor.expand_search_path("/system/lib64", origin, root),
                Path("/system/lib64"),
            )
            with self.assertRaises(auditor.AuditError):
                auditor.expand_search_path("/vendor/lib64", origin, root)

    def test_accept_origin_path_inside_root(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            origin = root / "bin"
            actual = auditor.expand_search_path("$ORIGIN/../lib", origin, root)
            self.assertEqual(actual, root / "lib")

    def test_reject_absolute_termux_rpath(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            origin = root / "bin"
            with self.assertRaisesRegex(auditor.AuditError, "escapes runtime root"):
                auditor.expand_search_path(
                    "/data/data/com.termux/files/usr/lib", origin, root
                )

    def test_reject_rpath_with_unresolved_loader_token(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            origin = root / "bin"
            with self.assertRaisesRegex(auditor.AuditError, "Unsupported dynamic path token"):
                auditor.expand_search_path("$LIB/../lib", origin, root)

    def _fixture(self, dependency: str = "libfixture.so"):
        temp = tempfile.TemporaryDirectory()
        root = Path(temp.name)
        (root / "bin").mkdir()
        (root / "lib").mkdir()
        (root / "bin" / "box64").write_bytes(b"\x7fELF" + b"fixture")
        (root / "lib" / "libfixture.so").write_bytes(b"\x7fELF" + b"fixture")

        def fake_run(command, check, capture_output, text):
            path = Path(command[-1])
            if "-h" in command:
                output = HEADER
            elif "-l" in command:
                output = PROGRAM_HEADERS
            elif "-dW" in command:
                output = f"Shared library: [{dependency}]\n" if path.name == "box64" else NO_NEEDED
            else:
                raise AssertionError(f"Unexpected readelf arguments: {command}")
            return subprocess.CompletedProcess(command, 0, output, "")

        return temp, root, fake_run

    def test_recursive_audit_resolves_payload_library(self) -> None:
        temp, root, fake_run = self._fixture()
        with temp, patch.object(auditor.subprocess, "run", side_effect=fake_run):
            self.assertEqual(auditor.audit_root(root, "readelf", set()), (2, 1))

    def test_recursive_audit_accepts_mixed_aarch64_and_x86_64_elfs(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "bin").mkdir()
            (root / "lib").mkdir()
            (root / "bin" / "box64").write_bytes(b"\x7fELFbox64")
            (root / "bin" / "wine64").write_bytes(b"\x7fELFwine64")
            (root / "lib" / "libguest.so").write_bytes(b"\x7fELFguest")

            def fake_run(command, check, capture_output, text):
                path = Path(command[-1])
                if "-h" in command:
                    output = HEADER if path.name == "box64" else HEADER_X86_64
                elif "-l" in command:
                    output = PROGRAM_HEADERS
                elif "-dW" in command:
                    needed = {
                        "box64": "libc.so",
                        "wine64": "libguest.so",
                    }.get(path.name)
                    output = f"Shared library: [{needed}]\n" if needed else NO_NEEDED
                else:
                    raise AssertionError(f"Unexpected readelf arguments: {command}")
                return subprocess.CompletedProcess(command, 0, output, "")

            with patch.object(auditor.subprocess, "run", side_effect=fake_run):
                self.assertEqual(
                    auditor.audit_root(root, "readelf", {"libc.so"}),
                    (3, 2),
                )

    def test_recursive_audit_rejects_wrong_architecture_dependency(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "bin").mkdir()
            (root / "lib").mkdir()
            (root / "bin" / "wine64").write_bytes(b"\x7fELFwine64")
            (root / "lib" / "libguest.so").write_bytes(b"\x7fELFguest")

            def fake_run(command, check, capture_output, text):
                path = Path(command[-1])
                if "-h" in command:
                    output = HEADER_X86_64 if path.name == "wine64" else HEADER
                elif "-l" in command:
                    output = PROGRAM_HEADERS
                elif "-dW" in command:
                    output = "Shared library: [libguest.so]\n" if path.name == "wine64" else NO_NEEDED
                else:
                    raise AssertionError(f"Unexpected readelf arguments: {command}")
                return subprocess.CompletedProcess(command, 0, output, "")

            with patch.object(auditor.subprocess, "run", side_effect=fake_run):
                with self.assertRaisesRegex(auditor.AuditError, "Unresolved DT_NEEDED"):
                    auditor.audit_root(root, "readelf", set())

    def test_recursive_audit_rejects_missing_dependency(self) -> None:
        temp, root, fake_run = self._fixture("libnotfound.so")
        with temp, patch.object(auditor.subprocess, "run", side_effect=fake_run):
            with self.assertRaisesRegex(auditor.AuditError, "Unresolved DT_NEEDED"):
                auditor.audit_root(root, "readelf", set())

    def test_recursive_audit_rejects_wrong_interpreter(self) -> None:
        temp, root, fake_run = self._fixture()
        def wrong_interpreter(command, check, capture_output, text):
            if "-l" in command:
                return subprocess.CompletedProcess(
                    command, 0,
                    " [Requesting program interpreter: /lib/ld-linux-aarch64.so.1]\n",
                    "",
                )
            return fake_run(command, check, capture_output, text)
        with temp, patch.object(auditor.subprocess, "run", side_effect=wrong_interpreter):
            with self.assertRaisesRegex(auditor.AuditError, "not Android"):
                auditor.audit_root(root, "readelf", set())


if __name__ == "__main__":
    unittest.main()
