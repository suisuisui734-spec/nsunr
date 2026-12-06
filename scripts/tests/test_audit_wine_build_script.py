"""Tests for static admission checks on the upstream Wine build script."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import audit_wine_build_script as audit  # noqa: E402


class WineBuildScriptAuditTests(unittest.TestCase):
    def test_detects_current_known_blockers(self) -> None:
        source = """
export WIN_ARCH="x86_64,i386"
export RUNTIME_PATH="/data/data/com.termux/files/usr"
export LDFLAGS="-L$deps/lib -Wl,-rpath,$RUNTIME_PATH/lib"
git apply ./android/patches/example.patch
cp -r $install_dir/lib/wine $OUTPUT_DIR/lib
"""
        codes = {finding.code for finding in audit.audit_text(source)}
        self.assertIn("ABSOLUTE_RPATH", codes)
        self.assertIn("I386_GUEST_REQUESTED", codes)
        self.assertIn("NO_FAIL_FAST", codes)
        self.assertIn("UNCHECKED_PATCH_APPLICATION", codes)
        self.assertIn("UNVERIFIED_COPY_LAYOUT", codes)

    def test_detects_absolute_rpath_equals_form(self) -> None:
        source = 'LDFLAGS="-Wl,-rpath=/opt/termux/lib"'
        codes = {finding.code for finding in audit.audit_text(source)}
        self.assertIn("ABSOLUTE_RPATH", codes)

    def test_accepts_simple_hardened_x86_64_script(self) -> None:
        source = """
set -Eeuo pipefail
export WIN_ARCH="x86_64"
export LDFLAGS="-L$deps/lib -Wl,-rpath,$ORIGIN/../lib"
sha256sum source.tar.xz
"""
        self.assertEqual(audit.audit_text(source), [])

    def test_does_not_flag_checked_patch_command_as_unchecked(self) -> None:
        source = """
set -e
git apply --check ./patches/example.patch
"""
        codes = {finding.code for finding in audit.audit_text(source)}
        self.assertNotIn("UNCHECKED_PATCH_APPLICATION", codes)


if __name__ == "__main__":
    unittest.main()
