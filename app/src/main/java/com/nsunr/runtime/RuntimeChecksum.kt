package com.nsunr.runtime

/**
 * Strict parser for GNU-style SHA-256 sidecar files.
 * Input size is bounded by the caller before decoding.
 */
internal object RuntimeChecksum {
    const val MAX_CHECKSUM_BYTES = 4096

    private val checksumPattern =
        Regex("^([a-fA-F0-9]{64})(?:\\s+\\*?[^\\r\\n]+)?$")

    fun parseSha256(raw: String): String {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_CHECKSUM_BYTES) {
            "Checksum sidecar exceeds 4 KiB"
        }
        val normalized = raw.removePrefix("\uFEFF").trim()
        val match = checksumPattern.matchEntire(normalized)
            ?: throw IllegalArgumentException("Invalid SHA-256 sidecar format")
        return match.groupValues[1].lowercase()
    }
}
