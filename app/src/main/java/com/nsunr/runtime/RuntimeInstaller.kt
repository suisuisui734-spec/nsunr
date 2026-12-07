package com.nsunr.runtime

import android.content.Context
import android.net.Uri
import android.os.Build
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import com.github.luben.zstd.ZstdInputStream

class RuntimeInstaller(private val context: Context) {
    data class Progress(val percent: Int, val status: String)

    private val root = File(context.filesDir, "rootfs")
    private val staging = File(context.filesDir, "rootfs.staging")
    private val backup = File(context.filesDir, "rootfs.previous")
    private val flag = File(context.filesDir, "runtime.version")
    private val version = "nsunr-runtime-3"

    fun installIfNeeded(onProgress: (Progress) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < MIN_RUNTIME_API) {
            onProgress(
                Progress(
                    -1,
                    "Runtime Box64 ini membutuhkan Android 9 (API 28) atau lebih baru"
                )
            )
            return false
        }

        return synchronized(INSTALL_MONITOR) {
            val lockFile = File(context.filesDir, INSTALL_LOCK_FILE)
            RandomAccessFile(lockFile, "rw").use { lockHandle ->
                lockHandle.channel.lock().use {
                    installLocked(onProgress)
                }
            }
        }
    }

    private fun installLocked(onProgress: (Progress) -> Unit): Boolean {
        recoverInterruptedInstall()
        if (isInstalled()) {
            onProgress(Progress(100, "Payload runtime sudah terpasang"))
            return true
        }

        val assetNames = context.assets.list("").orEmpty()
        if (ASSET_NAME !in assetNames) {
            onProgress(Progress(-1, "APK shell siap; payload runtime ARM64 belum tersedia"))
            return false
        }
        require(CHECKSUM_ASSET in assetNames) {
            "Checksum payload tidak tersedia; runtime ditolak"
        }

        val archive = File(context.cacheDir, ASSET_NAME)
        var newRootInstalled = false
        var installationCommitted = false
        val previousVersion = runCatching { if (flag.isFile) flag.readText() else null }.getOrNull()
        try {
            copyAssetWithLimit(archive, onProgress)
            verifyArchiveChecksum(archive)
            staging.deleteRecursively()
            check(staging.mkdirs()) { "Direktori staging tidak dapat dibuat" }

            extractTarXz(archive, staging) { count ->
                onProgress(Progress(-1, "Mengekstrak: $count entri"))
            }
            validatePayload(staging)
            val installId = UUID.randomUUID().toString()
            writeInstallId(staging, installId)
            installTransactionally()
            newRootInstalled = true
            writeVersionAtomically("$version:$installId")
            installationCommitted = true
            backup.deleteRecursively()

            onProgress(Progress(100, "Payload runtime berhasil dipasang; kompatibilitas ABI tetap perlu divalidasi"))
            return true
        } catch (error: Exception) {
            staging.deleteRecursively()
            if (newRootInstalled && !installationCommitted) {
                root.deleteRecursively()
                if (backup.exists()) {
                    check(backup.renameTo(root)) {
                        "Pemasangan gagal dan pemulihan runtime sebelumnya juga gagal"
                    }
                }
                if (previousVersion == null) {
                    flag.delete()
                } else {
                    writeVersionAtomically(previousVersion)
                }
            }
            throw error
        } finally {
            archive.delete()
        }
    }


    fun installExternalPayload(archiveUri: Uri, checksumUri: Uri, onProgress: (Progress) -> Unit): Boolean {
        require(Build.VERSION.SDK_INT >= MIN_RUNTIME_API) { "Android 9/API 28 atau lebih baru diperlukan" }
        return synchronized(INSTALL_MONITOR) {
            RandomAccessFile(File(context.filesDir, INSTALL_LOCK_FILE), "rw").use { lock ->
                lock.channel.lock().use {
                    recoverInterruptedInstall()
                    val archive = File(context.cacheDir, "external-${UUID.randomUUID()}.tzst")
                    var installed = false
                    var committed = false
                    val previousVersion = if (flag.isFile) flag.readText() else null
                    try {
                        var total = 0L
                        val source = context.contentResolver.openInputStream(archiveUri)
                            ?: throw IOException("Tidak dapat membaca arsip .tzst")
                        source.use { input ->
                            FileOutputStream(archive).use { output ->
                                val buffer = ByteArray(BUFFER_SIZE)
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    require(n.toLong() <= MAX_ARCHIVE_BYTES - total) { "Arsip melebihi 4 GiB" }
                                    output.write(buffer, 0, n)
                                    total += n
                                }
                                output.fd.sync()
                            }
                        }
                        val checksumInput = context.contentResolver.openInputStream(checksumUri)
                            ?: throw IOException("Tidak dapat membaca file .sha256")
                        val checksumText = checksumInput.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(256)
                            var size = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(count <= 4096 - size) { "File checksum terlalu besar" }
                                output.write(buffer, 0, count)
                                size += count
                            }
                            output.toString(Charsets.UTF_8.name()).trim()
                        }
                        val checksumMatch = Regex("^([a-fA-F0-9]{64})(?:\\\\s+\\\\*?[^\\\\r\\\\n]+)?$").matchEntire(checksumText)
                            ?: throw IOException("Format SHA-256 tidak valid")
                        val expected = checksumMatch.groupValues[1]
                        val digest = MessageDigest.getInstance("SHA-256")
                        FileInputStream(archive).use { input ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                digest.update(buffer, 0, n)
                            }
                        }
                        val actual = digest.digest().joinToString("") { "%02x".format(it) }
                        require(actual.equals(expected, true)) { "Checksum payload tidak cocok" }

                        staging.deleteRecursively()
                        check(staging.mkdirs()) { "Gagal membuat staging" }
                        extractTarZstd(archive, staging) { count ->
                            onProgress(Progress(-1, "Mengekstrak payload: $count entri"))
                        }
                        validatePayload(staging)
                        val id = UUID.randomUUID().toString()
                        writeInstallId(staging, id)
                        installTransactionally()
                        installed = true
                        writeVersionAtomically("$version:$id")
                        committed = true
                        backup.deleteRecursively()
                        onProgress(Progress(100, "Payload .tzst terpasang; kompatibilitas runtime belum tervalidasi"))
                        true
                    } catch (error: Exception) {
                        staging.deleteRecursively()
                        if (installed && !committed) {
                            root.deleteRecursively()
                            if (backup.exists()) check(backup.renameTo(root)) { "Rollback runtime gagal" }
                            if (previousVersion == null) flag.delete() else writeVersionAtomically(previousVersion)
                        }
                        throw error
                    } finally {
                        archive.delete()
                    }
                }
            }
        }
    }

    private fun extractTarZstd(archive: File, destination: File, progress: (Int) -> Unit) {
        val canonicalRoot = destination.canonicalFile.toPath()
        val seen = HashSet<String>()
        var count = 0
        var bytes = 0L
        TarArchiveInputStream(ZstdInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                count++
                require(count <= MAX_ENTRIES) { "Terlalu banyak entri arsip" }
                val relative = RuntimeArchivePath.normalizeEntryPath(entry.name) ?: continue
                require(seen.add(relative)) { "Path duplikat: $relative" }
                val output = File(destination, relative)
                require(output.canonicalFile.toPath().startsWith(canonicalRoot)) { "Path traversal ditolak" }
                when {
                    entry.isDirectory -> check(output.mkdirs() || output.isDirectory)
                    entry.isFile -> {
                        require(entry.size in 0..MAX_SINGLE_FILE_BYTES)
                        require(entry.size <= MAX_EXTRACTED_BYTES - bytes) { "Payload melebihi 12 GiB" }
                        check(output.parentFile?.let { it.mkdirs() || it.isDirectory } == true)
                        var written = 0L
                        FileOutputStream(output).use { sink ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val n = tar.read(buffer)
                                if (n < 0) break
                                require(n.toLong() <= entry.size - written)
                                sink.write(buffer, 0, n)
                                written += n
                            }
                            sink.fd.sync()
                        }
                        require(written == entry.size) { "File arsip terpotong: $relative" }
                        bytes += written
                        if ((entry.mode and EXECUTABLE_BITS) != 0) check(output.setExecutable(true, true))
                    }
                    else -> throw IOException("Tipe entri tidak didukung: $relative")
                }
                if (count % PROGRESS_INTERVAL == 0) progress(count)
            }
        }
        progress(count)
    }

    private fun recoverInterruptedInstall() {
        RuntimeInstallRecovery.recover(root, backup, flag, version)
    }

    private fun isInstalled(): Boolean =
        flag.isFile &&
            runCatching {
                val marker = flag.readText().split(':', limit = 2)
                marker.size == 2 && marker[0] == version &&
                    File(root, INSTALL_ID_FILE).readText() == marker[1]
            }.getOrDefault(false) &&
            File(root, "bin/box64").isFile &&
            File(root, "bin/box64").canExecute() &&
            File(root, "bin/wine64").isFile &&
            File(root, "bin/wine64").canExecute()

    private fun copyAssetWithLimit(archive: File, onProgress: (Progress) -> Unit) {
        var total = 0L
        context.assets.open(ASSET_NAME).use { input ->
            FileOutputStream(archive).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(count.toLong() <= MAX_ARCHIVE_BYTES - total) {
                        "Arsip runtime melebihi batas ukuran"
                    }
                    output.write(buffer, 0, count)
                    total += count
                    onProgress(Progress(-1, "Menyalin arsip runtime: $total byte"))
                }
                output.fd.sync()
            }
        }
    }

    private fun verifyArchiveChecksum(archive: File) {
        val expected = context.assets.open(CHECKSUM_ASSET).bufferedReader().use {
            it.readText().trim().substringBefore(' ')
        }.lowercase()
        require(expected.matches(Regex("[a-f0-9]{64}"))) {
            "Format checksum payload tidak valid"
        }

        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(archive).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        require(actual == expected) { "Checksum SHA-256 payload tidak cocok" }
    }

    private fun extractTarXz(archive: File, destination: File, progress: (Int) -> Unit) {
        val canonicalRoot = destination.canonicalFile.toPath()
        val seenPaths = HashSet<String>()
        var extractedEntries = 0
        var extractedBytes = 0L

        TarArchiveInputStream(
            XZCompressorInputStream(BufferedInputStream(FileInputStream(archive)))
        ).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                extractedEntries++
                require(extractedEntries <= MAX_ENTRIES) {
                    "Jumlah entri arsip melebihi batas"
                }

                val relativePath = RuntimeArchivePath.normalizeEntryPath(entry.name) ?: continue
                require(seenPaths.add(relativePath)) {
                    "Arsip memiliki path duplikat: $relativePath"
                }

                val output = File(destination, relativePath)
                require(output.canonicalFile.toPath().startsWith(canonicalRoot)) {
                    "Path traversal ditolak: ${entry.name}"
                }

                when {
                    entry.isDirectory -> {
                        check(output.mkdirs() || output.isDirectory) {
                            "Direktori tidak dapat dibuat: $relativePath"
                        }
                    }
                    entry.isFile -> {
                        require(entry.size >= 0L && entry.size <= MAX_SINGLE_FILE_BYTES) {
                            "Ukuran file arsip tidak valid: $relativePath"
                        }
                        require(entry.size <= MAX_EXTRACTED_BYTES - extractedBytes) {
                            "Ukuran hasil ekstraksi melebihi batas"
                        }
                        val parent = output.parentFile
                        check(parent != null && (parent.mkdirs() || parent.isDirectory)) {
                            "Direktori induk tidak dapat dibuat: $relativePath"
                        }

                        var written = 0L
                        FileOutputStream(output).use { sink ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val count = tar.read(buffer)
                                if (count < 0) break
                                require(count.toLong() <= entry.size - written) {
                                    "Data file melampaui ukuran header: $relativePath"
                                }
                                sink.write(buffer, 0, count)
                                written += count
                            }
                            sink.fd.sync()
                        }
                        require(written == entry.size) {
                            "File arsip terpotong: $relativePath"
                        }
                        extractedBytes += written
                        if ((entry.mode and EXECUTABLE_BITS) != 0) {
                            check(output.setExecutable(true, true)) {
                                "Izin eksekusi tidak dapat diatur: $relativePath"
                            }
                        }
                    }
                    else -> throw IOException("Tipe entri arsip tidak didukung: $relativePath")
                }

                if (extractedEntries % PROGRESS_INTERVAL == 0) progress(extractedEntries)
            }
        }
        progress(extractedEntries)
    }

    private fun validatePayload(directory: File) {
        val box64 = File(directory, "bin/box64")
        val wine64 = File(directory, "bin/wine64")
        require(box64.isFile && wine64.isFile) {
            "Payload tidak lengkap: bin/box64 dan bin/wine64 wajib tersedia"
        }
        RuntimeElfValidator.requireAarch64Executable(box64)
        RuntimeElfValidator.requireX86_64Executable(wine64)
        check(box64.setExecutable(true, true)) { "Izin eksekusi box64 gagal" }
        check(wine64.setExecutable(true, true)) { "Izin eksekusi wine64 gagal" }
    }

    private fun installTransactionally() {
        backup.deleteRecursively()
        val hadPreviousRoot = root.exists()
        if (hadPreviousRoot) {
            check(root.renameTo(backup)) { "Runtime lama tidak dapat diamankan" }
        }

        try {
            check(staging.renameTo(root)) { "Direktori runtime baru tidak dapat dipasang" }
        } catch (error: Exception) {
            if (hadPreviousRoot && backup.exists()) {
                check(backup.renameTo(root)) {
                    "Pemasangan gagal dan runtime lama tidak dapat dipulihkan"
                }
            }
            throw error
        }
    }

    private fun writeInstallId(directory: File, installId: String) {
        val marker = File(directory, INSTALL_ID_FILE)
        FileOutputStream(marker).use { output ->
            output.write(installId.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }

    private fun writeVersionAtomically(content: String) {
        val temporary = File(context.filesDir, "runtime.version.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Files.move(
            temporary.toPath(),
            flag.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    }

    private companion object {
        const val MIN_RUNTIME_API = 28
        val INSTALL_MONITOR = Any()
        const val INSTALL_LOCK_FILE = "runtime.install.lock"
        const val INSTALL_ID_FILE = ".nsunr-install-id"
        const val ASSET_NAME = "rootfs_minimal.tar.xz"
        const val CHECKSUM_ASSET = "rootfs_minimal.tar.xz.sha256"
        const val BUFFER_SIZE = 64 * 1024
        const val PROGRESS_INTERVAL = 100
        const val EXECUTABLE_BITS = 73
        const val MAX_ENTRIES = 200_000
        const val MAX_ARCHIVE_BYTES = 4L * 1024L * 1024L * 1024L
        const val MAX_EXTRACTED_BYTES = 12L * 1024L * 1024L * 1024L
        const val MAX_SINGLE_FILE_BYTES = 4L * 1024L * 1024L * 1024L
    }
}
