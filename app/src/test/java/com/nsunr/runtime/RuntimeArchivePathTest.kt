package com.nsunr.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class RuntimeArchivePathTest {
    @Test
    fun normalizesSafeRelativePaths() {
        assertEquals("bin/box64", RuntimeArchivePath.normalizeEntryPath("./bin/box64"))
        assertEquals("usr/lib", RuntimeArchivePath.normalizeEntryPath("usr/lib/"))
        assertEquals("file.dat", RuntimeArchivePath.normalizeEntryPath("file.dat"))
    }

    @Test
    fun ignoresArchiveRootEntries() {
        assertNull(RuntimeArchivePath.normalizeEntryPath("."))
        assertNull(RuntimeArchivePath.normalizeEntryPath("./"))
        assertNull(RuntimeArchivePath.normalizeEntryPath(""))
    }

    @Test
    fun rejectsTraversalAndMalformedPaths() {
        val invalid = listOf(
            "../outside",
            "bin/../../outside",
            "/absolute/path",
            "bin\\\\escape",
            "bin//box64",
            "bin/./box64",
            "bin/../box64",
            "bad\u0000name"
        )
        invalid.forEach { path ->
            try {
                RuntimeArchivePath.normalizeEntryPath(path)
                fail("Expected invalid path to be rejected: $path")
            } catch (_: IllegalArgumentException) {
                // Expected: untrusted archive paths must fail closed.
            }
        }
    }
}
