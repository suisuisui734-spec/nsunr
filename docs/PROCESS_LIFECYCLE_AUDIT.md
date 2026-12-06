# Native Process Lifecycle Audit

**Scope:** `app/src/main/cpp/native_bridge.cpp`, `MainActivity.kt`, and the JNI process lifecycle.
**Status:** Initial hardening implemented in source. Android CI compilation is pending; no physical-device execution or runtime compatibility is claimed.

## Implemented in this revision

### Exec handshake and start/stop ordering
- The parent creates an `O_CLOEXEC` error pipe before `fork()`.
- The child calls `setsid()` and `chdir()`; setup or `execve()` failures report the saved `errno` through the pipe using `write()`, then exit.
- Successful `execve()` closes the pipe's write end automatically; the parent observes EOF before recording the PID as active.
- The process mutex is held across fork and handshake, so a stop request cannot race ahead of session establishment.
- Interrupted pipe reads and writes are retried. Pipe/setup failures are returned as negative errno values.
- The child branch uses precomputed argv/envp/path pointers and avoids C++ allocation, logging, and mutex operations.

### Launch path validation
- Runtime root, game root, Box64, Wine, and game executable paths are canonicalized before fork.
- The runtime root and game root must be directories.
- Box64 and Wine must resolve inside the canonical runtime root and be regular executable files.
- The game executable must resolve inside the canonical imported game directory and be a regular file.
- A symlink resolving outside the permitted root is rejected.

## Remaining findings and required remediation

### P2 — Inherited file descriptors are not yet fully controlled
The handshake pipe is close-on-exec, but this revision does not yet establish a complete close-on-exec policy for every unrelated descriptor inherited from the Android process.

**Required remediation**
- Prefer creating owned descriptors with close-on-exec flags.
- Explicitly preserve only descriptors the child requires.
- Close other descriptors with a bounded, Android-compatible strategy that does not invoke unsafe library operations after `fork()`.
- Add a test harness that opens sentinel descriptors before launch and verifies they are not visible to the executed test program.

### P2 — State model and child-exit reconciliation need dedicated tests
The implementation retains a single tracked child PID and uses the process mutex. A formal state machine and tests for concurrent lifecycle calls are still required.

**Required remediation**
- Test start/start, start/stop, stop/stop, child-exits-during-start, and stop-during-child-exit.
- Verify every error path closes both pipe ends and reaps the child where applicable.
- Verify a later start is permitted after the prior child has exited and been reaped.
- Consider a dedicated process-controller abstraction if lifecycle complexity grows.

### Path validation limitation
Canonicalization and containment checks reduce accidental path escape, but a mutable filesystem can still create time-of-check/time-of-use races between validation and `execve()`. The runtime and imported game directories are app-private; they must not be concurrently modified while launch is being prepared. Stronger descriptor-relative execution and file-identity checks remain future hardening work.

## Required test matrix before UI integration

1. Valid executable: handshake reports success only after `execve()` closes the pipe.
2. Missing Box64 or Wine: start fails and does not leave a tracked child.
3. Invalid working directory or game path: start fails before fork.
4. `setsid()` / `chdir()` / `execve()` failure: parent receives the child error and reaps the child.
5. Stop during startup: stop cannot run before the handshake completes.
6. Child exits immediately: state is reconciled and a later start is permitted.
7. Repeated start: second start is rejected while a live child is tracked.
8. Repeated stop: operation is idempotent and does not signal a stale child.
9. Descriptor inheritance: sentinel descriptors are not visible to the executed test program unless explicitly allowlisted.
10. Path traversal and symlink escape: all are rejected before launch.

## Integration gates

Do not connect the launch UI or enable game execution based solely on a successful APK build. Require:
- Native unit/instrumentation tests for handshake, lifecycle races, cleanup, descriptor inheritance, and path validation.
- Device smoke tests on the target Android/MediaTek device.
- Evidence that the exact Box64/Wine payload is compatible with Android's Bionic linker and required system libraries.
- Separate graphics, audio, input, and game-process lifecycle validation.

## Current limitation

This revision hardens the JNI process-start path, but it is not yet backed by a native lifecycle test harness or physical-device validation. The UI still does not call `NativeBridge.startRuntime()`; launch remains disabled. This work does not prove Box64/Wine can execute on the target device or that the target game is playable. The current APK remains a shell/importer.
