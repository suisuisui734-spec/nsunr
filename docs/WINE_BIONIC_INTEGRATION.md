# Wine Android/Bionic integration plan

## Selected guest architecture

This project uses the x86_64 Wine Unix loader under the AArch64 Box64 host path. ARM64EC is not part of this target.

- Box64 host executable: ELF64, little-endian, AArch64, Android/Bionic.
- Wine Unix loader: ELF64, little-endian, x86_64, Android/Bionic; launched as the guest through Box64.
- Windows game executable: x86_64 PE; supplied by the user through the game's import flow.
- Minimum Android API for the current native runtime candidate: API 28.

The runtime installer validates the Box64 and Wine entry points separately. Header validation is a packaging preflight only; it does not prove that Box64 can load Wine or that Wine can initialize a prefix.

## Wine source candidate

Use the Android/Bionic-patched Wine source maintained by GameNative, pinned to:

- Repository: https://github.com/GameNative/wine
- Branch: `wine-11.3`
- Commit: `f3761dbd0f86f0c79be444d379255a42b2ae4f52`
- Build entry point: `build-scripts/build-step-x86_64.sh`
- Target triple: `x86_64-linux-android28`

The pinned build script configures the x86_64 Android target and applies the Android-specific patch set. Its target is the x86_64/Bionic Wine path, not ARM64EC. Do not silently substitute a generic Linux/glibc Wine package: it has a different host ABI and dependency closure. However, inspection of the exact script reveals two integration blockers that must be resolved before building a candidate:

- It sets `LDFLAGS` with an absolute Termux RPATH (`/data/data/com.termux/files/usr/lib`). That path will not exist inside this app's private runtime root. The build must be patched to use a verified relocatable layout, and the final ELF audit must reject any remaining Termux path. Merely replacing the string with `$ORIGIN` is not sufficient until every dependent library is packaged and runtime loader search behavior is verified.
- It sets `WIN_ARCH="x86_64,i386"` while the current Box64 candidate is built with `BOX32=OFF`. This does not establish that the produced runtime is a pure x86_64/WoW64 layout. The build output must be inspected for 32-bit Unix ELF loaders and dependencies; do not claim 32-bit game support unless the chosen WoW64 or Box32 architecture is explicitly built and tested.

The upstream build script expects an Android NDK, an x86_64 Termux sysroot, and LLVM-MinGW for Windows PE components. These dependencies and their exact revisions must be pinned in our own workflow before an automated build is considered reproducible. This project will use the upstream Wine source directly; third-party WCP packaging workflows are reference material only, not a runtime dependency.

## Integration gates

1. Patch and test the Wine build's RPATH/dependency layout; prove that no ELF depends on an absolute Termux installation path.
2. Decide whether this release targets x86_64-only games or supports 32-bit games through a verified WoW64/Box32 design. Align `WIN_ARCH`, Box64 configuration, and packaging with that decision.
3. Build Wine from the pinned source and record the exact source SHA, toolchain versions, configure summary, and output manifest.
4. Audit every ELF file. The Wine loader and Unix-side libraries must have the expected x86_64 Android/Bionic ABI; PE DLLs are not ELF files and must be audited separately.
5. Package Wine's `bin/`, `lib/wine/`, and `share/wine/` output without dropping required symlinks or data files. Merge it with the AArch64 Box64 runtime only after path and license audits.
6. Verify the final archive checksum, bounded extraction, executable bits, and architecture-specific entry-point validation.
7. On a physical ARM64 Android device, run Box64's version check, Wine's version check, first-prefix initialization, wineserver startup/shutdown, and a minimal Windows test application.
8. Only after those tests pass should the application expose a game launch action. Vulkan presentation, audio, touch input, and process cleanup remain separate validation gates.

## Current status

- Box64 Android/Bionic candidate: compiled successfully in CI and passed static ELF audit.
- APK shell: built successfully in CI and passed APK structure/ABI audit.
- Wine: source candidate selected and architecture contract documented; not yet built or integrated. The pinned script has an absolute Termux RPATH and requests `x86_64,i386`; both are explicit blockers, not accepted runtime settings.
- Device execution: not validated.
- Game launch: intentionally remains unavailable until the runtime and presentation/input/audio paths pass device tests.
