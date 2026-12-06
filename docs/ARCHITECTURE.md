# Architecture and Validation Gates

## Implemented shell

| Component | Current behavior | Validation status |
|---|---|---|
| Android app | ARM64-only Activity, fullscreen surface, status UI | CI build passed for the current shell revision |
| Runtime installer | Verifies a SHA-256 sidecar, extracts a bounded TAR.XZ into staging, rejects unsafe paths and special entries, then installs with rollback | Code present; no production payload |
| Game importer | Uses Android SAF, copies into staging, checks for NSUNSR.exe, then swaps directories | Code present; device test pending |
| Native process bridge | Prepares argv/env before fork; child performs setsid, chdir, execve; stop reaps process group | Code present; runtime launch not enabled |
| Input HUD | Preview implementation exists | Hidden; no input injection |
| Display/audio inspection | Detects whether expected files and Android Surface exist | Diagnostic only; not a renderer/audio server |

## Runtime payload packaging contract

The packaging script no longer downloads arbitrary `latest` release assets or combines unrelated Box64/Wine/DXVK archives. It accepts only a locally prepared payload through `NSUNR_RUNTIME_ROOTFS`. The payload must contain `bin/box64` and `bin/wine64`; both launchers must be 64-bit AArch64 ELF files and, when dynamically linked, request Android's `/system/bin/linker64` interpreter. The packager first materializes the local source tree into a temporary flattened tree: symlink targets must resolve strictly inside the source root, directory cycles and special files are rejected, and hardlinks are copied as independent regular files. Entry-count and expanded-byte limits apply during copying. The generated TAR therefore contains only regular files and directories, allowing the Android installer to continue rejecting all symlink and hardlink TAR entries. The source payload must not be modified concurrently while packaging. Before creating the archive, `scripts/audit_runtime_elf.py` scans every ELF file, checks AArch64/ELF64/little-endian headers and the Android linker interpreter, validates RPATH/RUNPATH stays inside the payload, and checks each `DT_NEEDED` entry against payload library directories or a conservative Android system-library allowlist.

Run the packager only after the payload has been independently built and audited:

```bash
NSUNR_RUNTIME_ROOTFS=/absolute/path/to/audited-rootfs ./scripts/prepare_runtime.sh
```

It creates `app/src/main/assets/rootfs_minimal.tar.xz` and its `rootfs_minimal.tar.xz.sha256` sidecar. The installer verifies the digest before extraction. Archive and expanded-size limits match the Android installer.

This is a supply-chain and ABI admission gate, not proof of Wine functionality. The dependency scan is a conservative static preflight: it does not model Android linker namespaces, device/API-specific library availability, transitive dependencies of platform libraries, dynamic loading via `dlopen`, or runtime search behavior perfectly. Passing the scan does not validate Box64 guest execution, Wine prefix setup, Vulkan, audio, input, or the game. Do not enable game launch based on this check alone.

## Why zero PRoot is a separate runtime problem

Android applications use Bionic and Android's linker environment. Many Linux ARM64 tools and Wine distributions target glibc and a Linux userspace. CPU architecture matching (AArch64) alone does not guarantee ELF interpreter, libc, syscall, filesystem, or shared-library compatibility.

Box64 is an x86-64-on-ARM64 user-mode translator, not a replacement for the Linux userspace ABI. A native Termux Box64 build is documented as experimental and is explicitly not a direct way to execute arbitrary Linux binaries. Therefore, an unmodified Box64 release plus an unmodified Wine archive cannot be assumed to form a no-PRoot runtime.

Before enabling game launch, a curated payload must pass all of these checks:

1. Box64 executable is an Android/Bionic ARM64 ELF with an Android-compatible interpreter and dependencies.
2. Wine's ELF interpreter, libc, loader, and dependent libraries are resolved by the chosen no-PRoot strategy.
3. Windows x86-64 guest execution works under Box64 with the exact Wine build.
4. Graphics path is connected to a real Android surface/Vulkan implementation; a SurfaceView by itself does not provide X11.
5. Audio path is connected end-to-end; finding a PulseAudio binary is not sufficient.
6. Input events from touch/gamepad are delivered into the guest window/input subsystem.
7. Smoke tests and sustained tests pass on the target MediaTek/Mali device.

## Upstream evidence and implementation boundary

The upstream Box64 documentation distinguishes ordinary Linux builds from its Termux-native build. It labels the native Termux path experimental and warns that it will not run arbitrary Linux binaries. This supports the project's fail-closed policy: a generic Linux Box64/Wine archive is not a valid no-PRoot payload merely because its CPU architecture is AArch64. See the [Box64 compilation guide](https://github.com/ptitSeb/box64/blob/master/docs/COMPILE.md).

There are community Android projects that describe Bionic-targeted Wine/Proton components alongside Box64, demonstrating that a Bionic route is a real engineering direction rather than something provided by stock Linux release archives. These projects are references for investigation only; they are not approved binary sources for this repository. Their patches, exact revisions, licensing, ABI assumptions, and device compatibility must be independently reviewed before reuse. See [GameNative](https://github.com/orgs/GameNative/repositories) and the [Wine WCP builder notes](https://github.com/TouseefX/wine-wcp-builder).

Implementation boundary for this repository:

- Keep the x86_64 Windows guest path through Box64; do not silently switch to ARM64EC/FEX.
- Treat Bionic Wine as a separately built and pinned component, not as a drop-in replacement for WineHQ Linux archives.
- Do not import binaries from community forks without a source/revision/license and reproducible build record.
- The packager now runs a recursive ELF preflight across payload ELF files. Its Android system-library allowlist is an explicit assumption, and device linker namespace/runtime tests remain mandatory.
- Until a reproducible Bionic runtime and device smoke tests exist, the application remains a shell/importer and game launch remains disabled.

## Bionic runtime decision (December 2026)

The no-PRoot target must use a deliberately Android/Bionic-compatible userspace. The fact that Box64 and Wine both have AArch64 builds is not enough: the host-side Box64 executable and every host-side dependency must load under Android's linker, while the Wine build must be compiled and packaged for the same Android/Bionic environment. A generic glibc Linux Wine/Box64 bundle is not an acceptable payload for this APK.

The selected guest path remains x86_64 Windows through Box64. Do not switch the project to ARM64EC as a shortcut; that is a different guest-translation path and does not satisfy the current x86_64 Box64 design. Any candidate Bionic Wine build is treated as an external, versioned runtime component: record its upstream source, exact revision, build flags, license notices, and SHA-256 before admission. Do not consume floating `latest` assets.

The packager now performs a conservative dependency audit for every ELF in the payload. Before a runtime can be marked supported, validate the actual system-library allowlist against the target Android API and perform on-device smoke tests for Box64 startup, Wine prefix creation, x86_64 guest execution, Vulkan surface presentation, audio, and input. A successful APK CI build does not satisfy these runtime gates.

## Launcher process model

The parent prepares C++ strings, argv and envp before fork(). The child path is intentionally limited to async-signal-safe operations before execve(), avoiding heap allocation and setenv() after fork in a multi-threaded Android process. A mutex protects the parent-side child PID, and an exited child is reaped before another launch can be accepted.

The process bridge is not currently called from the UI. This is deliberate: launch stays disabled until the runtime, display and audio paths are validated.

## Performance policy

Do not pin threads to assumed CPU core IDs or use speculative Box64 dynarec flags before measuring the target device. Android scheduling, thermal control and vendor cpusets affect the effective CPU topology. Establish baseline frame pacing, CPU/GPU load, memory pressure and thermals first; only then add per-device tuning.

## Test matrix still required

- Installer: missing archive, truncated archive, malicious ../ entry, missing Box64/Wine, interrupted extraction.
- Game import: cancelled picker, revoked URI grant, duplicate names, unreadable document, interrupted copy, missing NSUNSR.exe, recovery after process death during directory swap.
- Native process: invalid path, missing executable, rapid start/stop, process exits before stop, Activity pause/destroy.
- Device: clean install, offline behavior, storage pressure, thermal soak, repeated launch/exit.
