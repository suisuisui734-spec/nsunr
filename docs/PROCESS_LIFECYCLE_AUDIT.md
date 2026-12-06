# Native Process Lifecycle Audit

**Scope:** `app/src/main/cpp/native_bridge.cpp`, `MainActivity.kt`, and the JNI process lifecycle.
**Status:** Source-level audit only. No runtime execution or physical-device validation is claimed.

## Executive summary

The native bridge currently provides a basic process-group start/stop mechanism, but it is not ready to be connected to the game-launch UI. The UI does not call `NativeBridge.startRuntime()`; launch remains disabled. Keep that restriction until the issues and validation gates below are addressed.

## Findings

### P1 — Start reports success before exec is known to have succeeded

The parent stores the child PID and returns immediately after `fork()`. Failures in child-side `setsid()`, `chdir()`, or `execve()` are only reflected by the child's exit code. The caller therefore cannot distinguish a successfully launched runtime from a child that is about to exit.

**Required remediation**
- Create a close-on-exec error pipe before `fork()`.
- On child setup or `execve()` failure, write the saved `errno` to the pipe using only async-signal-safe operations, then `_exit()`.
- On successful `execve()`, the kernel closes the close-on-exec write end; the parent observes EOF.
- Define bounded handling for interrupted reads and unexpected pipe errors. Do not report launch success until the handshake has completed.
- Ensure all pipe ends are closed on every parent and child path.

### P1 — Process-group establishment is not synchronized with stop

The child calls `setsid()` after the parent has already returned the PID. A concurrent stop request can attempt to signal the process group before the child has established it.

**Required remediation**
- Make successful session/process-group establishment part of the parent-child handshake, or use a single handshake protocol that reports the stage and errno.
- Keep stop idempotent and distinguish “starting”, “running”, “stopping”, and “exited” states.
- Test stop requests racing with startup and child exit. Never signal an unverified process group.

### P1 — Executable and working-directory paths are not sufficiently validated

The bridge derives executable paths from caller-supplied root/game paths. Before launching, it must reject malformed paths, unexpected file types, missing execute permissions, and paths that escape the app-private runtime or imported-game directories.

**Required remediation**
- Canonicalize and validate the runtime root and imported game root before creating the child.
- Require Box64 and Wine executables to be regular executable files within the expected runtime root.
- Require the game executable and working directory to remain within the imported game root.
- Reject symlink escapes and unexpected path components. Revalidate file identity where practical to reduce time-of-check/time-of-use exposure.
- Do not accept arbitrary external paths from UI intents or untrusted input.

### P2 — Child may inherit unrelated Android file descriptors

The current source does not establish a complete close-on-exec policy for descriptors inherited from the Android process. Leaked descriptors can keep resources alive or expose unrelated handles to the runtime.

**Required remediation**
- Prefer creating owned descriptors with close-on-exec flags.
- Explicitly preserve only the descriptors the child requires.
- Close other descriptors in the child using a bounded, platform-compatible strategy; avoid unsafe library work after `fork()`.
- Verify descriptor behavior with a test harness that opens sentinel descriptors before launch.

### P2 — Post-fork child path should be strictly async-signal-safe

The child branch should avoid C++ library operations and avoid constructing or querying strings/vectors after `fork()`. Even when the parent prepares most arguments in advance, expressions such as obtaining string pointers after the fork should be moved before it.

**Required remediation**
- Prepare stable argv/envp pointer arrays and all required scalar values before `fork()`.
- In the child, restrict work to async-signal-safe syscalls and simple precomputed pointer access.
- Keep logging, allocation, mutex use, and C++ container operations out of the child branch.

## Required test matrix before UI integration

1. Valid executable: handshake reports success only after `execve()` closes the pipe.
2. Missing Box64 or Wine: start fails with a precise error and leaves no tracked child.
3. Invalid working directory: start fails and cleans up the child.
4. `setsid()` / `chdir()` / `execve()` failure: parent receives the child error and reaps the child.
5. Stop during startup: no process-group signal is sent before group establishment; no orphan remains.
6. Child exits immediately: state is reconciled and a later start is permitted.
7. Repeated start: second start is rejected while a live child is tracked.
8. Repeated stop: operation is idempotent and does not signal a reused PID/group.
9. Descriptor inheritance: sentinel descriptors are not visible to the executed test program unless explicitly allowlisted.
10. Path traversal and symlink escape: all are rejected before launch.

## Integration gates

Do not connect the launch UI or enable game execution based solely on a successful APK build. Require:
- Native unit/instrumentation tests for the handshake, state machine, cleanup, and path validation.
- Device smoke tests on the target Android/MediaTek device.
- Evidence that the exact Box64/Wine payload is compatible with Android's Bionic linker and required system libraries.
- Separate graphics, audio, input, and game-process lifecycle validation.

## Current limitation

This document records source-level risks and remediation requirements. It does not claim that any remediation has been implemented, that Box64/Wine can execute on the target device, or that the target game is playable. The current APK remains a shell/importer and launch stays disabled.
