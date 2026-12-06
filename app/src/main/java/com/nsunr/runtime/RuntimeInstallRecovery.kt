package com.nsunr.runtime

import java.io.File

/**
 * Repairs the two-directory swap if the process was killed between renaming
 * the old root, installing the staged root, and committing the version marker.
 */
internal object RuntimeInstallRecovery {
    fun recover(root: File, backup: File, versionFile: File, expectedVersion: String) {
        if (!backup.exists()) return

        val committed = root.isDirectory &&
            versionFile.isFile &&
            runCatching { versionFile.readText() == expectedVersion }.getOrDefault(false) &&
            File(root, "bin/box64").let { it.isFile && it.canExecute() } &&
            File(root, "bin/wine64").let { it.isFile && it.canExecute() }

        if (committed) {
            check(backup.deleteRecursively()) {
                "Runtime baru sudah aktif, tetapi backup lama tidak dapat dibersihkan"
            }
            return
        }

        if (root.exists()) {
            check(root.deleteRecursively()) {
                "Runtime sementara yang tidak ter-commit tidak dapat dibersihkan"
            }
        }
        check(backup.renameTo(root)) {
            "Runtime lama tidak dapat dipulihkan setelah instalasi terputus"
        }
    }
}
