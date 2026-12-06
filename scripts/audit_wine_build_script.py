#!/usr/bin/env python3
"""Static admission audit for the pinned Android/Bionic Wine build script."""
from __future__ import annotations
import argparse
import re
import sys
from dataclasses import dataclass
from pathlib import Path

@dataclass(frozen=True)
class Finding:
    code: str
    severity: str
    message: str

def _has_absolute_rpath(source: str) -> bool:
    for value in re.findall(r"-Wl,-rpath(?:=|,)(\S+)", source):
        value = value.strip("\"'")
        if value.startswith(("/", "$\{HOME}", "$HOME")):
            return True
    runtime = re.search(r"RUNTIME_PATH=(\S+)", source)
    if runtime:
        path = runtime.group(1).strip("\"'")
        if path.startswith(("/", "$HOME/")) and re.search(
            r"-Wl,-rpath(?:=|,)\$?\{?RUNTIME_PATH", source
        ):
            return True
    return False

def audit_text(source: str) -> list[Finding]:
    findings: list[Finding] = []
    if _has_absolute_rpath(source):
        findings.append(Finding("ABSOLUTE_RPATH", "blocker", "Build script embeds an absolute RPATH; app-private relocation is unsafe."))
    win_arch = re.search(r"WIN_ARCH=(\S+)", source)
    if win_arch and "i386" in win_arch.group(1).strip("\"'").split(","):
        findings.append(Finding("I386_GUEST_REQUESTED", "blocker", "Build requests i386 components while Box64 has BOX32=OFF."))
    if not re.search(r"^\s*set\s+-[^\n]*e", source, re.MULTILINE):
        findings.append(Finding("NO_FAIL_FAST", "blocker", "Build script does not enable shell fail-fast handling."))
    apply_commands = list(re.finditer(r"^\s*(?!#).*?\bgit\s+apply\s+(?!--check\b)", source, re.MULTILINE))
    if apply_commands:
        findings.append(Finding("UNCHECKED_PATCH_APPLICATION", "warning", "Patch application is not guarded by an applicability check."))
    configure = re.search(r"^\s*(?!#).*?\b(?:\./)?configure(?:\s|$)", source, re.MULTILINE)
    if configure and apply_commands and configure.start() < apply_commands[0].start():
        findings.append(Finding("PATCHES_AFTER_CONFIGURE", "blocker", "Android patches are applied after configure."))
    if re.search(r"^\s*(?!#).*?\bcp\s+-r\b", source, re.MULTILINE):
        findings.append(Finding("UNVERIFIED_COPY_LAYOUT", "warning", "Recursive copies do not prove runtime dependency closure."))
    if not re.search(r"sha256sum|shasum\s+-a\s+256", source):
        findings.append(Finding("NO_TOOLCHAIN_OR_SOURCE_DIGEST", "warning", "Script does not record source/toolchain digests."))
    return findings

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("script", type=Path)
    parser.add_argument("--fail-on-warning", action="store_true")
    args = parser.parse_args()
    try:
        source = args.script.read_text(encoding="utf-8")
    except OSError as exc:
        print(f"[wine-script-audit][ERROR] {exc}", file=sys.stderr)
        return 1
    findings = audit_text(source)
    if not findings:
        print("[wine-script-audit] No known static blockers detected.")
        return 0
    for finding in findings:
        print(f"[{finding.severity.upper()}] {finding.code}: {finding.message}")
    blockers = any(item.severity == "blocker" for item in findings)
    warnings = any(item.severity == "warning" for item in findings)
    print(f"[wine-script-audit] findings={len(findings)} blockers={sum(x.severity == 'blocker' for x in findings)}")
    return 2 if blockers or (args.fail_on_warning and warnings) else 0

if __name__ == "__main__":
    raise SystemExit(main())
