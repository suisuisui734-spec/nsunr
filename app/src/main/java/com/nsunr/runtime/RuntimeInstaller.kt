package com.nsunr.runtime

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream

class RuntimeInstaller(private val context: Context) {
    data class Progress(val percent: Int, val status: String)
    private val root = File(context.filesDir, "rootfs")
    private val flag = File(context.filesDir, "runtime.version")
    private val version = "nsunr-runtime-1"

    fun installIfNeeded(onProgress: (Progress) -> Unit) {
        if (flag.isFile && flag.readText() == version && File(root, "bin/box64").canExecute()) {
            onProgress(Progress(100, "Runtime sudah terpasang"))
            return
        }
        val archive = File(context.cacheDir, "rootfs_minimal.tar.xz")
        context.assets.open("rootfs_minimal.tar.xz").use { input ->
            FileOutputStream(archive).use { output ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    total += count
                    onProgress(Progress(-1, "Menyalin runtime: $total byte"))
                }
            }
        }
        extractTarXz(archive, root) { count -> onProgress(Progress(-1, "Mengekstrak: $count entri")) }
        archive.delete()
        root.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = file.relativeTo(root).invariantSeparatorsPath
            if (relative.startsWith("bin/") || relative.endsWith(".so") || relative.contains(".so.")) {
                file.setExecutable(true, true)
            }
        }
        check(File(root, "bin/box64").isFile) { "box64 tidak ditemukan" }
        check(File(root, "bin/wine64").isFile) { "wine64 tidak ditemukan" }
        flag.writeText(version)
        onProgress(Progress(100, "Runtime siap"))
    }

    private fun extractTarXz(archive: File, destination: File, progress: (Int) -> Unit) {
        destination.mkdirs()
        val canonicalRoot = destination.canonicalFile.toPath()
        var extracted = 0
        TarArchiveInputStream(XZCompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                val output = File(destination, entry.name)
                require(output.canonicalFile.toPath().startsWith(canonicalRoot)) {
                    "Path traversal ditolak: ${entry.name}"
                }
                when {
                    entry.isDirectory -> check(output.mkdirs() || output.isDirectory)
                    entry.isFile -> {
                        output.parentFile?.mkdirs()
                        FileOutputStream(output).use { tar.copyTo(it) }
                        if (entry.mode and 73 != 0) output.setExecutable(true, true)
                    }
                }
                extracted++
                if (extracted % 100 == 0) progress(extracted)
            }
        }
        progress(extracted)
    }
}
