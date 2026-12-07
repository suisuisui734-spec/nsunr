# Android Bionic Runtime Validation Gate

## Purpose

This document defines the evidence required before NSUNR may mark a Box64/Wine
runtime as executable on Android. The APK's current ELF header check is only a
format and architecture preflight. It is not an Android loader compatibility
test and must never be presented as proof that a runtime can start.

## Current verified boundary

The installer currently verifies that `bin/box64` and `bin/wine64`:

- exist as regular files;
- have ELF64, little-endian, AArch64 headers;
- declare a supported executable/shared-object ELF type; and
- can be marked executable in the app-private directory.

The packaging-side ELF auditor additionally checks dynamic interpreter paths,
`DT_NEEDED`, and RPATH/RUNPATH resolution against a conservative allowlist.
The packager now creates a deterministic SHA-256 manifest for every regular
payload file, recording its relative path and size. These checks reduce
packaging mistakes, but they do not model every Android linker namespace rule,
API-level availability, runtime `dlopen()`, or behavior of Box64/Wine.

The current Box64 Android build candidate targets API 28 because the pinned
Box64 revision calls Bionic pthread APIs introduced in Android 9 (API 28).
The APK may retain a lower install minimum, but RuntimeInstaller must refuse to
install/start this runtime below API 28. No runtime payload is currently
admitted as device-validated evidence by this document. The manifest establishes payload file identity, not source provenance:
release engineering must still record exact upstream revisions, build flags,
NDK version, Android API target, and build environment before a payload can be
called reproducible.

## Required validation gates

### Gate 1 — Reproducible payload identity

- Record exact Box64, Wine, wineserver, and supporting-library source revisions.
- Record build flags, NDK version, Android API target, and ABI.
- Generate a manifest containing each file's relative path, size, and SHA-256.
  The packager implements this as `scripts/create_runtime_manifest.py` and
  emits `rootfs_minimal.manifest.json` beside the runtime archive.
- Reject untracked binaries and payloads whose provenance cannot be reproduced.
- Keep game data out of the runtime payload; users import their own game files.

The manifest generator rejects symlinks and special files, applies entry and
expanded-byte limits, hashes files in bounded chunks, checks file metadata
before and after hashing, and writes the JSON sidecar through a temporary file
and atomic replacement. The input runtime tree must remain immutable during
packaging; this is not a filesystem snapshot mechanism.

### Gate 2 — Static ELF and dependency audit

For every ELF object in the expanded runtime:

- Require ELF64, little-endian, AArch64 for Android-host executables and libraries.
- Inspect the ELF interpreter and reject glibc loader paths for a Bionic-host
  executable.
- Resolve every `DT_NEEDED` entry within the packaged root or a documented
  Android platform-library allowlist.
- Inspect RPATH/RUNPATH, including `$ORIGIN` expansion and path containment.
- Review unresolved dynamic-loading dependencies separately; `DT_NEEDED`
  inspection cannot discover arbitrary libraries opened later with `dlopen()`.
- Keep x86_64 Windows guest DLLs distinct from ARM64 Android-host ELF files.

Passing this gate is static evidence only.

### Gate 3 — Android linker smoke test

Run on a physical ARM64 Android device matching the supported API range:

1. Confirm the app-private runtime files are readable and executable.
2. Start Box64 and capture stdout, stderr, and exit status.
3. Confirm all required host libraries resolve under Android's linker namespace.
4. Start the selected Wine build through Box64 and capture diagnostics.
5. Start wineserver and verify clean startup and shutdown.
6. Repeat after app process recreation and device reboot.

A successful ELF header audit is not a substitute for these tests. Emulator
results alone do not establish compatibility with the target MediaTek/Mali
device.

### Gate 4 — Wine prefix lifecycle

- Create a fresh prefix in app-private storage.
- Verify initialization, registry creation, and wineserver shutdown.
- Test interrupted initialization and recovery without deleting user game data.
- Verify storage permissions and available-space handling.
- Verify that runtime upgrades do not silently reuse an incompatible prefix.

### Gate 5 — Graphics, audio, and input

Do not enable the game launch action until each bridge has independent evidence:

- Graphics: real Android surface ownership, Vulkan/EGL device selection,
  presentation, resize, and surface-loss recovery.
- Audio: a functioning Android audio output path with lifecycle-safe teardown.
- Input: touch/controller events mapped into the guest input subsystem, with
  focus-loss and cancellation handling.
- Process lifecycle: launch failure reporting, graceful stop, forced stop,
  child reaping, and no orphaned process group.

A SurfaceView by itself is not a display server, and a native process launcher
by itself is not a graphics/audio/input backend.

## Release decision

The runtime may be labeled **device-validated** only when Gates 1–5 have
recorded test evidence for the exact payload hash and target device/API build.
Until then:

- keep the launch button disabled;
- describe the APK as a shell/importer;
- do not claim Box64/Wine compatibility or game execution; and
- preserve logs and payload hashes for every validation attempt.
