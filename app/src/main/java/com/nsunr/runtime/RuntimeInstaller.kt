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

    fun installIfNeeded(onProgress: (Progress) -> Unit): Boolean {
        if (flag.isFile && flag.readText() == version &&
            File(root, "bin/box64").canExecute() && File(root, "bin/wine64").canExecute()) {
            onProgress(Progress(100, "Payload runtime sudah terpasang"))
            return true
        }

        val assetNames = context.assets.list("").orEmpty()
        if ("rootfs_minimal.tar.xz" !in assetNames) {
            onProgress(Progress(-1, "APK shell siap; payload runtime ARM64 belum tersedia"))
            return false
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
                output.fd.sync()
            }
        }

        val staging = File(context.filesDir, "rootfs.staging")
        staging.deleteRecursively()
        try {
            extractTarXz(archive, staging) { count ->
                onProgress(Progress(-1, "Mengekstrak: $count entri"))
            }
            val box64 = File(staging, "bin/box64")
            val wine64 = File(staging, "bin/wine64")
            check(box64.isFile && wine64.isFile) { "Payload tidak lengkap: box64/wine64 tidak ditemukan" }
            root.deleteRecursively()
            check(staging.renameTo(root)) { "Tidak dapat memasang direktori runtime" }
            root.walkTopDown().filter { it.isFile }.forEach { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                if (relative.startsWith("bin/") || relative.endsWith(".so") || relative.contains(".so.")) {
                    file.setExecutable(true, true)
                }
            }
            check(File(root, "bin/box64").canExecute()) { "box64 tidak dapat dieksekusi" }
            check(File(root, "bin/wine64").canExecute()) { "wine64 tidak dapat dieksekusi" }
            flag.writeText(version)
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        } finally {
            archive.delete()
        }
        onProgress(Progress(100, "Payload runtime berhasil diekstrak"))
        return true
    }

    private fun extractTarXz(archive: File, destination: File, progress: (Int) -> Unit) {
        check(destination.mkdirs() || destination.isDirectory)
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
                        val parent = output.parentFile
                        check(parent != null && (parent.mkdirs() || parent.isDirectory))
                        FileOutputStream(output).use { tar.copyTo(it) }
                        if ((entry.mode and 73) != 0) output.setExecutable(true, true)
                    }
                }
                extracted++
                if (extracted % 100 == 0) progress(extracted)
            }
        }
        progress(extracted)
    }
}
