package com.nsunr.runtime

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream

class GameDataImporter(private val context: Context) {
    data class Progress(val filesCopied: Int, val bytesCopied: Long, val message: String)
    data class Result(val filesCopied: Int, val bytesCopied: Long, val executableArchitecture: String)

    fun importFromTree(treeUri: Uri, onProgress: (Progress) -> Unit): Result {
        val gameParent = File(context.filesDir, "rootfs/drive_c")
        check(gameParent.mkdirs() || gameParent.isDirectory) {
            "Direktori instalasi game tidak dapat dibuat"
        }

        val staging = File(gameParent, "game.importing")
        val target = File(gameParent, "game")
        val backup = File(gameParent, "game.previous")
        if (!target.exists() && backup.exists()) {
            check(backup.renameTo(target)) { "Instalasi sebelumnya gagal dipulihkan" }
        }
        staging.deleteRecursively()
        backup.deleteRecursively()
        check(staging.mkdirs()) { "Direktori sementara tidak dapat dibuat" }

        val counters = Counters()
        try {
            val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            copyDirectory(treeUri, rootDocumentId, staging, staging, counters, 0, onProgress)
            val executableExists = staging.listFiles().orEmpty().any {
                it.isFile && it.name.equals("NSUNSR.exe", ignoreCase = true)
            }
            check(executableExists) {
                "NSUNSR.exe tidak ditemukan di folder utama. Pilih folder instalasi game yang benar."
            }
            val executable = File(staging, "NSUNSR.exe")
            val pe = PeExecutableInspector.inspect(executable)
            check(pe.supportedByCurrentPath) {
                "Arsitektur NSUNSR.exe adalah ${pe.architecture.label}; runtime saat ini hanya menargetkan x86_64."
            }

            if (target.exists()) {
                check(target.renameTo(backup)) { "Instalasi lama tidak dapat dipindahkan" }
            }
            if (!staging.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                error("Folder game hasil impor tidak dapat dipasang")
            }
            backup.deleteRecursively()
            onProgress(Progress(counters.files, counters.bytes, "Impor game selesai"))
            return Result(counters.files, counters.bytes, pe.architecture.label)
        } catch (error: Exception) {
            staging.deleteRecursively()
            if (!target.exists() && backup.exists()) backup.renameTo(target)
            throw error
        }
    }

    private fun copyDirectory(
        treeUri: Uri,
        documentId: String,
        destination: File,
        stagingRoot: File,
        counters: Counters,
        depth: Int,
        onProgress: (Progress) -> Unit
    ) {
        require(depth <= MAX_DEPTH) { "Struktur folder melebihi batas kedalaman" }
        require(counters.visited.add(documentId)) {
            "Penyedia dokumen mengembalikan siklus direktori"
        }
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )

        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)

            while (cursor.moveToNext()) {
                check(counters.entries < MAX_ENTRIES) { "Jumlah entri melebihi batas impor" }
                counters.entries++
                val childId = cursor.getString(idIndex) ?: error("ID dokumen kosong")
                val name = cursor.getString(nameIndex)?.trim().orEmpty()
                val mimeType = cursor.getString(mimeIndex).orEmpty()
                validateName(name)

                val output = File(destination, name)
                val canonicalRoot = stagingRoot.canonicalFile.toPath()
                require(output.canonicalFile.toPath().startsWith(canonicalRoot)) {
                    "Path dokumen tidak valid"
                }

                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    check(output.mkdirs() || output.isDirectory) {
                        "Folder tidak dapat dibuat: $name"
                    }
                    copyDirectory(
                        treeUri, childId, output, stagingRoot, counters, depth + 1, onProgress
                    )
                } else {
                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    val input = resolver.openInputStream(documentUri)
                        ?: error("Dokumen tidak dapat dibaca: $name")
                    input.use { source ->
                        FileOutputStream(output).use { sink ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val count = source.read(buffer)
                                if (count < 0) break
                                require(count.toLong() <= MAX_IMPORT_BYTES - counters.bytes) {
                                    "Ukuran total folder game melebihi batas impor 20 GiB"
                                }
                                sink.write(buffer, 0, count)
                                counters.bytes += count
                                if (counters.bytes - counters.lastReportedBytes >= REPORT_INTERVAL) {
                                    counters.lastReportedBytes = counters.bytes
                                    onProgress(
                                        Progress(counters.files, counters.bytes, "Menyalin: $name")
                                    )
                                }
                            }
                            sink.fd.sync()
                        }
                    }
                    counters.files++
                }
            }
        } ?: error("Folder tidak dapat dibaca oleh penyedia dokumen")
    }

    private fun validateName(name: String) {
        require(name.isNotBlank() && name != "." && name != "..") {
            "Nama file/folder tidak valid"
        }
        require('/' !in name && '\\' !in name && '\u0000' !in name) {
            "Nama file/folder mengandung karakter path terlarang"
        }
    }

    private class Counters {
        val visited = HashSet<String>()
        var entries = 0
        var files = 0
        var bytes = 0L
        var lastReportedBytes = 0L
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val REPORT_INTERVAL = 4L * 1024L * 1024L
        const val MAX_DEPTH = 32
        const val MAX_ENTRIES = 100_000
        const val MAX_IMPORT_BYTES = 20L * 1024L * 1024L * 1024L
    }
}
