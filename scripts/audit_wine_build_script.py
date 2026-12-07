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
        if value.startswith(("/", "${HOME}", "$HOME")):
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
    arch = re.search(r"^\s*export\s+ARCH=(.+)$", source, re.MULTILINE)
    if not arch or arch.group(1).strip("\"'") != "x86_64":
        findings.append(Finding("UNVERIFIED_UNIX_ARCH", "blocker", "Build must explicitly target the x86_64 Unix loader."))

    win_arch = re.search(r"^\s*export\s+WIN_ARCH=(.+)$", source, re.MULTILINE)
    if not win_arch:
        findings.append(Finding("MISSING_WINDOWS_ARCH_POLICY", "blocker", "Build must explicitly declare the Windows guest architecture."))
    elif win_arch.group(1).strip("\"'").split(",") != ["x86_64"]:
        findings.append(Finding("NON_X86_64_ONLY_GUEST", "blocker", "Current Box64 configuration is BOX32=OFF; only x86_64 Windows components are admitted."))

    target = re.search(r"^\s*export\s+TARGET=(.+)$", source, re.MULTILINE)
    if not target or target.group(1).strip("\"'") != "x86_64-linux-android28":
        findings.append(Finding("UNPINNED_ANDROID_TARGET", "blocker", "Build target must explicitly be x86_64-linux-android28."))

    deps = re.search(r"^\s*export\s+deps=(.+)$", source, re.MULTILINE)
    if not deps or "termux" in deps.group(1).lower():
        findings.append(Finding("TERMUX_SYSROOT_DEPENDENCY", "blocker", "Build depends on a Termux sysroot; it is not an app-private runtime dependency closure."))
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
