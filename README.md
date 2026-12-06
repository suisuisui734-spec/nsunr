# NSUNR Android Runtime

Android ARM64 runtime shell for Naruto Shippuden: Ultimate Ninja Storm Revolution.

This repository starts with an Android application shell, native process lifecycle support, runtime packaging scripts and GitHub Actions. It does not contain copyrighted game files.

Important: PRoot removal does not make generic Linux glibc binaries directly compatible with Android Bionic. Runtime artifacts must be Android-compatible and validated by ABI, linker and dependencies. SurfaceView is not itself an X11 server.
