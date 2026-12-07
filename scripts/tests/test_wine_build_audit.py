"""Regression tests for the pinned Wine build-script admission audit."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from audit_wine_build_script import audit_text


class WineBuildScriptAuditTest(unittest.TestCase):
    def codes(self, source: str) -> set[str]:
        return {finding.code for finding in audit_text(source)}

    def test_rejects_absolute_termux_rpath(self) -> None:
        findings = self.codes('LDFLAGS="-Wl,-rpath=/data/data/com.termux/files/usr/lib"')
        self.assertIn("ABSOLUTE_RPATH", findings)

    def test_rejects_i386_when_box32_is_disabled(self) -> None:
        findings = self.codes(
            'export ARCH="x86_64"\n'
            'export WIN_ARCH="x86_64,i386"\n'
            'export TARGET="x86_64-linux-android28"\n'
            'export deps="$HOME/android-sysroot"\n'
            'set -euo pipefail'
        )
        self.assertIn("NON_X86_64_ONLY_GUEST", findings)

    def test_rejects_missing_fail_fast(self) -> None:
        findings = self.codes("echo configure")
        self.assertIn("NO_FAIL_FAST", findings)

    def test_flags_patch_after_configure(self) -> None:
        source = "set -euo pipefail\n./configure --host=x86_64-linux-android28\ngit apply android.patch\n"
        self.assertIn("PATCHES_AFTER_CONFIGURE", self.codes(source))

    def test_flags_unverified_recursive_install_copy(self) -> None:
        source = "set -euo pipefail\ncp -r install/lib/wine output/lib\n"
        self.assertIn("UNVERIFIED_COPY_LAYOUT", self.codes(source))

    def test_clean_minimal_script_has_no_findings(self) -> None:
        source = (
            'set -euo pipefail\n'
            'export ARCH="x86_64"\n'
            'export WIN_ARCH="x86_64"\n'
            'export TARGET="x86_64-linux-android28"\n'
            'export deps="$HOME/android-sysroot"\n'
            ': "pinned build wrapper"\n'
            'sha256sum source.tar.gz\n'
        )
        self.assertEqual(set(), self.codes(source))


if __name__ == "__main__":
    unittest.main()
