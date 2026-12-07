# Wine Android/Bionic integration plan

## Selected guest architecture

This project uses the x86_64 Wine Unix loader under the AArch64 Box64 host path. ARM64EC is not part of this target.

- Box64 host executable: ELF64, little-endian, AArch64, Android/Bionic.
- Wine Unix loader: ELF64, little-endian, x86_64, Android/Bionic; launched as the guest through Box64.
- Intended Windows guest: x86_64 PE through Box64/Wine. The actual `NSUNSR.exe` has not been inspected, so its PE machine type and bitness remain unverified; do not assume x86_64 until the imported executable is audited.
- Minimum Android API for the current native runtime candidate: API 28.

The runtime installer validates the Box64 and Wine entry points separately. Header validation is a packaging preflight only; it does not prove that Box64 can load Wine or that Wine can initialize a prefix.

## Wine source candidate

Use the Android/Bionic-patched Wine source maintained by GameNative, pinned to:

- Repository: https://github.com/GameNative/wine
- Branch: `wine-11.3`
- Commit: `f3761dbd0f86f0c79be444d379255a42b2ae4f52`
- Build entry point: `build-scripts/build-step-x86_64.sh`
- Target triple: `x86_64-linux-android28`

The pinned build script configures the x86_64 Android target and applies the Android-specific patch set. Its target is the x86_64/Bionic Wine path, not ARM64EC. Do not silently substitute a generic Linux/glibc Wine package: it has a different host ABI and dependency closure. Inspection of the exact script reveals these blockers:

- It sets `LDFLAGS` with an absolute Termux RPATH (`/data/data/com.termux/files/usr/lib`). That path will not exist inside this app's private runtime root. The build must be patched to use a verified relocatable layout, and the final ELF audit must reject any remaining Termux path. Merely replacing the string with `$ORIGIN` is not sufficient until every dependent library is packaged and runtime loader search behavior is verified.
- It sets `WIN_ARCH="x86_64,i386"` while the current Box64 candidate is built with `BOX32=OFF`. This does not establish that the produced runtime is a pure x86_64/WoW64 layout. The build output must be inspected for 32-bit Unix ELF loaders and dependencies; do not claim 32-bit game support unless the chosen WoW64 or Box32 architecture is explicitly built and tested.
- It uses an x86_64 Termux sysroot under `$HOME/termuxfs` and derives its install prefix from that tree. This is a build-time dependency tree, not a deployable application runtime. The packaging step must collect the complete runtime dependency closure and relocate it into the app-managed archive.
- It does not enable strict shell failure handling (`set -euo pipefail`). Several patch applications and copy operations are not guarded by explicit failure checks. A CI wrapper must fail immediately on configure/build/install errors and verify every expected output rather than treating the script's final exit code as proof of a complete runtime.
- Patch files are applied directly without a preceding applicability check or a recorded patch manifest. The build wrapper must verify the pinned source SHA, check each patch applies exactly once, and preserve the patch list and configure summary as build metadata.
- The install phase copies selected executable globs and the `lib/wine` and `share/wine` trees. This is not proof that every required helper, symlink, data file, or shared library is included. Output completeness must be determined from the configure/build outputs and runtime dependency audit, not from successful `cp` commands.

The upstream build script expects an Android NDK, an x86_64 Termux sysroot, and LLVM-MinGW for Windows PE components. These dependencies and their exact revisions must be pinned in our own workflow before an automated build is considered reproducible. This project will use the upstream Wine source directly; third-party WCP packaging workflows are reference material only, not a runtime dependency.

## Integration gates

1. Patch and test the Wine build's RPATH/dependency layout; prove that no ELF depends on an absolute Termux installation path.
2. Decide whether this release targets x86_64-only games or supports 32-bit games through a verified WoW64/Box32 design. Align `WIN_ARCH`, Box64 configuration, and packaging with that decision.
3. Pin and verify all toolchain/sysroot assets; make the build wrapper fail closed on patch, configure, build, and install errors.
4. Build Wine from the pinned source and record the exact source SHA, toolchain versions, configure summary, applied-patch manifest, and output manifest.
5. Audit every ELF file. The Wine loader and Unix-side libraries must have the expected x86_64 Android/Bionic ABI; PE DLLs are not ELF files and must be audited separately.
6. Package Wine's `bin/`, `lib/wine/`, and `share/wine/` output without dropping required symlinks or data files. Merge it with the AArch64 Box64 runtime only after path and license audits.
7. Verify the final archive checksum, bounded extraction, executable bits, and architecture-specific entry-point validation.
8. On a physical ARM64 Android device, run Box64's version check, Wine's version check, first-prefix initialization, wineserver startup/shutdown, and a minimal Windows test application.
9. Only after those tests pass should the application expose a game launch action. Vulkan presentation, audio, touch input, and process cleanup remain separate validation gates.

## Latest CI result and artifact audit

Workflow run #98 (`47715101096`) completed successfully on commit `649f64ef5ac05b28c86c24d8f453b513c9f5e173`.

- APK shell job: success; runtime packaging tests, runtime installer tests, APK build, and APK structure/ABI audit passed.
- Box64 Android job: success; pinned upstream Box64 build and static Android ELF audit passed.
- Run: https://github.com/suisuisui734-spec/nsunr/actions/runs/47715101096

Downloaded artifacts were inspected independently:

| Artifact | Result |
| --- | --- |
| `nsunr-debug-apk-shell.zip` | Contains `app-debug.apk` (5,127,522 bytes); APK SHA-256: `c3f3976bef0943292eec1e59389f968981e97f2ac6c9f17bde116e135beac6d4` |
| `nsunr-box64-android-candidate.zip` | Contains a Box64 executable (73,770,840 bytes) and build metadata; binary SHA-256: `b862ff28a6c9dfe7cd1a40e59d0d0647cc1c375e7f55db24a17d40b9034e2fdf` |

The Box64 candidate was independently inspected with `file` and `readelf`: ELF64 AArch64 PIE, Android interpreter `/system/bin/linker64`, target API 28, and direct dynamic dependencies `libc.so`, `libm.so`, and `libdl.so`. Its build metadata records upstream `ptitSeb/box64` revision `76a690cf67ccdfd45900751873d972954001b12c` and Android NDK r26b. This confirms its Android/Bionic ELF shape, not successful execution on a device.

The APK archive contains `lib/arm64-v8a/libnsunr_native.so` and `libc++_shared.so`, but no Box64 or Wine runtime payload. CI's APK audit explicitly reports: `Runtime payload: not bundled (shell build)`. The APK and Box64 binary are therefore separate build artifacts at this stage.

These results validate compile/package checks and static artifact inspection only. They do not validate Wine, game execution, graphics, audio, or physical-device behavior.

## Current status

- Box64 Android/Bionic candidate: compiled successfully, artifact inspected, and static ELF audit passed; physical-device execution not validated.
- APK shell: built successfully and inspected; does not contain Box64 or Wine payload.
- Wine: source candidate selected and build-script risks documented; not yet built or integrated.
- Device execution: not validated.
- Game executable format: not yet inspected; x86_64-only compatibility must not be asserted until PE headers are checked.
- Game launch: intentionally remains unavailable until Wine, runtime dependencies, and presentation/input/audio paths pass device tests.


## CI verification update — 2026-12-07

Workflow run `47721951105` completed successfully for commit `4ca1600f5ced1e5966cdf4258ed160fcb9003dc4`.

- `build-apk`: success, including Python regression tests, Kotlin unit tests, APK assembly, and APK structure/ABI audit.
- `build-box64-android`: success, including the pinned Box64 Android ARM64 compile and static ELF checks.
- Run: https://github.com/suisuisui734-spec/nsunr/actions/runs/47721951105

This is a CI compile/package result only. It does not change the Wine status: the pinned GameNative Wine build script still has admission blockers, no Wine payload has been produced by this workflow, and no physical-device or game execution test has passed. Keep game launch disabled until the Wine build and runtime gates above are completed.


## ELF dependency policy: host ARM64 versus x86_64 guest

The runtime ELF audit uses separate system-library allowlists by ELF machine. This prevents an ARM64 Android library such as `libvulkan.so`, `libEGL.so`, or `libGLESv2.so` from being treated as automatically available to an x86_64 Wine guest.

- AArch64 host ELF: Android/Bionic system-library allowlist applies.
- x86_64 guest ELF: only the core `libc.so`, `libm.so`, and `libdl.so` Box64 bridge names are accepted by default.
- Other x86_64 dependencies, including graphics and media libraries, must be present as compatible x86_64 ELF files inside the runtime root or be explicitly admitted after their bridge implementation is verified.
- The generic `--system-lib` override is an explicit exception applied to both ABIs; it must not be used merely to silence unresolved-dependency errors.

Regression tests cover the ABI split and the explicit override. This is still a static admission policy: it does not prove Box64 wrapper behavior or Android linker namespace access on a physical device.

## Wine source admission audit hardening — 2026-12-07

The static admission audit now fails closed unless the candidate explicitly declares:

- Unix loader architecture `ARCH=x86_64`.
- Windows guest architecture exactly `WIN_ARCH=x86_64`; i386 is rejected while Box64 remains `BOX32=OFF`.
- Android target exactly `x86_64-linux-android28`.
- A non-Termux build sysroot; a Termux sysroot is not accepted as an app-private runtime dependency closure.

Regression tests cover an i386 request, a mismatched Android API target, a Termux sysroot, and a hardened x86_64-only configuration. These checks are static source-policy gates; they do not build Wine or establish that the selected sysroot/toolchain is reproducible. The pinned upstream candidate is expected to fail until its build process is replaced or safely adapted.


## CI verification update — workflow #131

Workflow run `47725355738` completed successfully for commit `a484a095d2f75ac3c7633670a3a8a33909285d99`.

- `build-box64-android`: success; pinned Box64 compiled for Android ARM64 and passed the static ELF checks.
- `build-apk`: success; the pinned Wine source admission audit detected the expected blockers, Python regression tests and Kotlin unit tests passed, and the APK shell built and passed its structure/ABI audit.
- Run: https://github.com/suisuisui734-spec/nsunr/actions/runs/47725355738

The successful Wine audit step is intentionally a negative test: it verifies that the current upstream Wine script is rejected. It is not a Wine build. The upstream script still requests `WIN_ARCH=x86_64,i386`, uses a Termux sysroot and absolute Termux RPATH, lacks strict failure handling, applies patches without checking applicability, and copies a partial install layout. No Wine payload has been built, and no physical-device execution has been validated.

The next integration milestone is therefore not to package this upstream output. It is to produce a separately controlled, pinned Android/Bionic build environment and a fail-closed build recipe whose output passes per-ELF ABI, RPATH, and dependency-closure audits. Until then, retain the disabled game-launch gate and keep PR #2 in Draft.
