package com.nsunr.runtime

/**
 * Normalizes untrusted TAR entry paths before resolving them under the staging root.
 * Returns null for the archive root directory entry.
 */
internal object RuntimeArchivePath {
    fun normalizeEntryPath(rawPath: String): String? {
        require(rawPath.isNotBlank() && '\u0000' !in rawPath && '\\' !in rawPath) {
            "Nama entri arsip tidak valid"
        }
        require(!rawPath.startsWith("/")) { "Path absolut ditolak: $rawPath" }

        var path = rawPath
        while (path.startsWith("./")) path = path.substring(2)
        path = path.trimEnd('/')
        if (path.isEmpty() || path == ".") return null

        val segments = path.split('/')
        require(segments.none { it.isEmpty() || it == "." || it == ".." }) {
            "Path traversal ditolak: $rawPath"
        }
        return segments.joinToString("/")
    }
}
