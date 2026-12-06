# NSUNR Android Runtime

Android ARM64 launcher/runtime research project for **Naruto Shippuden: Ultimate Ninja Storm Revolution**.

## Current deliverable

This repository currently contains an Android application shell, native process-lifecycle bridge, secure runtime archive installer, and SAF-based game-folder importer. The GitHub Actions workflow builds the APK shell independently from optional runtime payload assembly.

The APK shell is **not yet a playable emulator**. No game files are bundled, and no Box64/Wine payload has been verified for the required Android Bionic + no-PRoot configuration.

## Target

- Android ARM64 (arm64-v8a), minimum API 26
- Package: com.Nsunr.NarutoRevolution
- Expected game executable: NSUNSR.exe
- Native bridge: C++20 / Android NDK
- Game data: imported by the Android Storage Access Framework into app-private storage

## Important runtime constraints

Removing PRoot does not make arbitrary Linux/glibc executables directly compatible with Android Bionic. The Box64 project describes native Termux support as experimental and states that it does not run Linux binaries directly. A no-PRoot implementation therefore needs a deliberately designed and validated userspace ABI/runtime strategy; downloading arbitrary ARM64 release archives is not enough.

Likewise, Android SurfaceView is only a display surface. It is not an X11 server, and the presence of X11/PulseAudio executable files alone does not establish a working graphics or audio bridge.

See docs/ARCHITECTURE.md for the implementation boundary and next validation gates.

## Build

Open the repository in Android Studio or run the GitHub Actions workflow from the Actions tab. The workflow produces a **debug shell APK**. Runtime payloads are intentionally excluded until their ABI, dynamic linker, dependency set, and licensing are verified.

## Game data

Use **Impor folder game** in the app to select a legally obtained installation folder containing NSUNSR.exe. The importer copies the directory into app-private storage and rejects unsafe path components. Do not upload copyrighted game data to this repository.

## Current limitations

- Box64/Wine payload: not packaged or validated for this Android no-PRoot design.
- Graphics: X11/Android Surface bridge not implemented.
- Audio: Android/Wine audio bridge not implemented.
- Touch controls: preview code exists but is hidden until actual input injection is implemented.
- Device testing: no launch/FPS/stability result claimed for any phone.
