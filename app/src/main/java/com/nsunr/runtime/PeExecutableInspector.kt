package com.nsunr.runtime

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Reads only the DOS header, PE signature, COFF machine and optional-header magic.
 * This is a format/architecture preflight, not a guarantee that the game will run.
 */
object PeExecutableInspector {
    enum class Architecture(val label: String, val bits: Int, val supportedByBox64Path: Boolean) {
        X86_64("x86_64", 64, true),
        X86("x86", 32, false),
        ARM64("ARM64", 64, false),
        ARM("ARM", 32, false),
        UNKNOWN("unknown", 0, false)
    }

    data class Result(
        val architecture: Architecture,
        val machine: Int,
        val optionalHeaderMagic: Int
    ) {
        val supportedByCurrentPath: Boolean
            get() = architecture.supportedByBox64Path
    }

    @Throws(IOException::class)
    fun inspect(file: File): Result {
        if (!file.isFile || !file.canRead()) {
            throw IOException("Executable tidak ada atau tidak dapat dibaca")
        }

        RandomAccessFile(file, "r").use { input ->
            if (input.length() < DOS_HEADER_MIN_SIZE) {
                throw IOException("File terlalu kecil untuk menjadi executable PE")
            }
            if (readU16(input, 0L) != DOS_MAGIC) {
                throw IOException("Header DOS MZ tidak ditemukan")
            }

            val peOffset = readU32(input, PE_OFFSET_FIELD)
            if (peOffset < DOS_HEADER_MIN_SIZE || peOffset > input.length() - PE_HEADER_MIN_SIZE) {
                throw IOException("Offset header PE berada di luar file")
            }
            if (readU32(input, peOffset) != PE_SIGNATURE) {
                throw IOException("Signature PE tidak valid")
            }

            val machine = readU16(input, peOffset + 4L)
            val optionalHeaderSize = readU16(input, peOffset + 20L)
            if (optionalHeaderSize < OPTIONAL_HEADER_MAGIC_SIZE ||
                peOffset + PE_HEADER_MIN_SIZE + optionalHeaderSize > input.length()
            ) {
                throw IOException("Optional header PE terpotong atau tidak valid")
            }

            val magic = readU16(input, peOffset + PE_HEADER_MIN_SIZE)
            val architecture = when (machine) {
                IMAGE_FILE_MACHINE_AMD64 ->
                    if (magic == PE32_PLUS) Architecture.X86_64 else Architecture.UNKNOWN
                IMAGE_FILE_MACHINE_I386 ->
                    if (magic == PE32) Architecture.X86 else Architecture.UNKNOWN
                IMAGE_FILE_MACHINE_ARM64 ->
                    if (magic == PE32_PLUS) Architecture.ARM64 else Architecture.UNKNOWN
                IMAGE_FILE_MACHINE_ARM ->
                    if (magic == PE32) Architecture.ARM else Architecture.UNKNOWN
                else -> Architecture.UNKNOWN
            }

            if (architecture == Architecture.UNKNOWN) {
                throw IOException(
                    "Kombinasi PE machine/magic tidak dikenal: machine=0x" +
                        machine.toString(16) + ", magic=0x" + magic.toString(16)
                )
            }
            return Result(architecture, machine, magic)
        }
    }

    private fun readU16(file: RandomAccessFile, offset: Long): Int {
        file.seek(offset)
        val low = file.read()
        val high = file.read()
        if (low < 0 || high < 0) throw IOException("Header PE terpotong")
        return low or (high shl 8)
    }

    private fun readU32(file: RandomAccessFile, offset: Long): Long {
        file.seek(offset)
        val b0 = file.read()
        val b1 = file.read()
        val b2 = file.read()
        val b3 = file.read()
        if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) {
            throw IOException("Header PE terpotong")
        }
        return (b0.toLong()) or
            (b1.toLong() shl 8) or
            (b2.toLong() shl 16) or
            (b3.toLong() shl 24)
    }

    private const val DOS_MAGIC = 0x5A4D
    private const val PE_SIGNATURE = 0x00004550L
    private const val PE_OFFSET_FIELD = 0x3CL
    private const val DOS_HEADER_MIN_SIZE = 0x40L
    private const val PE_HEADER_MIN_SIZE = 24L
    private const val OPTIONAL_HEADER_MAGIC_SIZE = 2
    private const val PE32 = 0x10B
    private const val PE32_PLUS = 0x20B
    private const val IMAGE_FILE_MACHINE_I386 = 0x014C
    private const val IMAGE_FILE_MACHINE_AMD64 = 0x8664
    private const val IMAGE_FILE_MACHINE_ARM = 0x01C0
    private const val IMAGE_FILE_MACHINE_ARM64 = 0xAA64
}
