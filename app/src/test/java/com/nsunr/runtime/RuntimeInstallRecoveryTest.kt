package com.nsunr.runtime

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeInstallRecoveryTest {
    @Test
    fun restoresBackupWhenProcessStoppedBeforeNewRootWasInstalled() {
        withFixture { base ->
            val root = base.resolve("rootfs").toFile()
            val backup = base.resolve("rootfs.previous").toFile()
            val flag = base.resolve("runtime.version").toFile()
            backup.resolve("bin").mkdirs()
            backup.resolve("bin/box64").writeText("old-box64")
            backup.resolve("bin/wine64").writeText("old-wine")
            flag.writeText("old-version")

            RuntimeInstallRecovery.recover(root, backup, flag, "new-version")

            assertTrue(root.isDirectory)
            assertEquals("old-box64", root.resolve("bin/box64").readText())
            assertFalse(backup.exists())
        }
    }

    @Test
    fun restoresBackupWhenNewRootExistsButVersionWasNotCommitted() {
        withFixture { base ->
            val root = base.resolve("rootfs").toFile()
            val backup = base.resolve("rootfs.previous").toFile()
            val flag = base.resolve("runtime.version").toFile()
            root.mkdirs()
            root.resolve("partial-new-runtime").writeText("incomplete")
            backup.resolve("bin").mkdirs()
            backup.resolve("bin/box64").writeText("old-box64")
            backup.resolve("bin/wine64").writeText("old-wine")
            flag.writeText("old-version")

            RuntimeInstallRecovery.recover(root, backup, flag, "new-version")

            assertEquals("old-box64", root.resolve("bin/box64").readText())
            assertFalse(root.resolve("partial-new-runtime").exists())
            assertFalse(backup.exists())
        }
    }

    @Test
    fun keepsCommittedNewRootAndDeletesBackup() {
        withFixture { base ->
            val root = base.resolve("rootfs").toFile()
            val backup = base.resolve("rootfs.previous").toFile()
            val flag = base.resolve("runtime.version").toFile()
            root.resolve("bin").mkdirs()
            root.resolve("bin/box64").writeText("new-box64")
            root.resolve("bin/wine64").writeText("new-wine")
            root.resolve(".nsunr-install-id").writeText("generation-123")
            root.resolve("bin/box64").setExecutable(true, true)
            root.resolve("bin/wine64").setExecutable(true, true)
            backup.mkdirs()
            backup.resolve("old").writeText("old")
            flag.writeText("new-version:generation-123")

            RuntimeInstallRecovery.recover(root, backup, flag, "new-version")

            assertEquals("new-box64", root.resolve("bin/box64").readText())
            assertFalse(backup.exists())
        }
    }

    @Test
    fun doesNothingWhenThereIsNoBackup() {
        withFixture { base ->
            val root = base.resolve("rootfs").toFile()
            val backup = base.resolve("rootfs.previous").toFile()
            val flag = base.resolve("runtime.version").toFile()
            root.mkdirs()
            root.resolve("marker").writeText("untouched")

            RuntimeInstallRecovery.recover(root, backup, flag, "new-version")

            assertTrue(root.resolve("marker").isFile)
        }
    }


    @Test
    fun restoresBackupWhenSameVersionMarkerBelongsToDifferentGeneration() {
        withFixture { base ->
            val root = base.resolve("rootfs").toFile()
            val backup = base.resolve("rootfs.previous").toFile()
            val flag = base.resolve("runtime.version").toFile()

            root.resolve("bin").mkdirs()
            root.resolve("bin/box64").writeText("incomplete-new-box64")
            root.resolve("bin/wine64").writeText("incomplete-new-wine")
            root.resolve(".nsunr-install-id").writeText("new-generation")
            root.resolve("bin/box64").setExecutable(true, true)
            root.resolve("bin/wine64").setExecutable(true, true)

            backup.resolve("bin").mkdirs()
            backup.resolve("bin/box64").writeText("previous-box64")
            backup.resolve("bin/wine64").writeText("previous-wine")
            flag.writeText("same-version:previous-generation")

            RuntimeInstallRecovery.recover(root, backup, flag, "same-version")

            assertEquals("previous-box64", root.resolve("bin/box64").readText())
            assertEquals("previous-wine", root.resolve("bin/wine64").readText())
            assertFalse(backup.exists())
        }
    }

    private inline fun withFixture(block: (java.nio.file.Path) -> Unit) {
        val directory = Files.createTempDirectory("runtime-recovery")
        try {
            block(directory)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
