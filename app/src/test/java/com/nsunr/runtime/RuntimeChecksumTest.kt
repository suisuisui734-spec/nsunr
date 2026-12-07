package com.nsunr.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class RuntimeChecksumTest {
    private val digest = "a".repeat(64)

    @Test
    fun acceptsBareDigestAndNormalizesCase() {
        assertEquals(digest, RuntimeChecksum.parseSha256(digest.uppercase()))
    }

    @Test
    fun acceptsGnuChecksumSidecarWithFilename() {
        assertEquals(digest, RuntimeChecksum.parseSha256("$digest  rootfs_minimal.tzst\n"))
        assertEquals(digest, RuntimeChecksum.parseSha256("$digest *rootfs_minimal.tzst"))
    }

    @Test
    fun acceptsUtf8Bom() {
        assertEquals(digest, RuntimeChecksum.parseSha256("\uFEFF$digest"))
    }

    @Test
    fun rejectsMalformedOrOversizedInput() {
        val invalid = listOf(
            "z".repeat(64),
            digest + "\n" + digest,
            digest + " filename\nextra",
            "0".repeat(63),
            "0".repeat(65)
        )
        invalid.forEach { value ->
            try {
                RuntimeChecksum.parseSha256(value)
                fail("Expected invalid checksum input to be rejected")
            } catch (_: IllegalArgumentException) {
                // Expected: checksum parser fails closed.
            }
        }
        try {
            RuntimeChecksum.parseSha256("x".repeat(RuntimeChecksum.MAX_CHECKSUM_BYTES + 1))
            fail("Expected oversized checksum to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
