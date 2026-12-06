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
./configure --host=x86_64-linux-android28
git apply ./android/patches/example.patch
cp -r $install_dir/lib/wine $OUTPUT_DIR/lib
"""
        codes = {finding.code for finding in audit.audit_text(source)}
        self.assertIn("ABSOLUTE_RPATH", codes)
        self.assertIn("I386_GUEST_REQUESTED", codes)
        self.assertIn("NO_FAIL_FAST", codes)
        self.assertIn("UNCHECKED_PATCH_APPLICATION", codes)
        self.assertIn("PATCHES_AFTER_CONFIGURE", codes)
        self.assertIn("UNVERIFIED_COPY_LAYOUT", codes)

    def test_detects_absolute_rpath_equals_form(self) -> None:
        codes = {finding.code for finding in audit.audit_text(
            'LDFLAGS="-Wl,-rpath=/opt/termux/lib"'
        )}
        self.assertIn("ABSOLUTE_RPATH", codes)

    def test_detects_home_based_absolute_rpath(self) -> None:
        codes = {finding.code for finding in audit.audit_text(
            'LDFLAGS="-Wl,-rpath,${HOME}/termux/lib"'
        )}
        self.assertIn("ABSOLUTE_RPATH", codes)

    def test_accepts_simple_hardened_x86_64_script(self) -> None:
        source = """
set -Eeuo pipefail
export WIN_ARCH="x86_64"
export LDFLAGS="-L$deps/lib -Wl,-rpath,$ORIGIN/../lib"
sha256sum source.tar.xz
git apply --check ./patches/example.patch
"""
        self.assertEqual(audit.audit_text(source), [])

    def test_ignores_commented_out_commands(self) -> None:
        source = """
set -e
# ./configure --host=ignored
# git apply ./patches/ignored.patch
"""
        codes = {finding.code for finding in audit.audit_text(source)}
        self.assertNotIn("UNCHECKED_PATCH_APPLICATION", codes)
        self.assertNotIn("PATCHES_AFTER_CONFIGURE", codes)


if __name__ == "__main__":
    unittest.main()
