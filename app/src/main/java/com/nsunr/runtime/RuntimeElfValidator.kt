package com.nsunr.runtime

import java.io.File
import java.io.IOException

/**
 * Performs bounded ELF header preflight for the two runtime entry points.
 *
 * Box64 must be an AArch64 Android executable; Wine's Unix loader must be an
 * x86_64 Android/Bionic executable for the Box64 guest path. This verifies
 * headers only, not dependency resolution or successful execution.
 */
internal object RuntimeElfValidator {
    private const val ELF_HEADER_SIZE = 64
    private const val EXPECTED_ELF_HEADER_SIZE = 64
    private const val EV_CURRENT = 1
    private const val ELF_MAGIC_0 = 0x7f
    private const val ELF_MAGIC_1 = 0x45
    private const val ELF_MAGIC_2 = 0x4c
    private const val ELF_MAGIC_3 = 0x46
    private const val ELFCLASS64 = 2
    private const val ELFDATA2LSB = 1
    private const val ET_EXEC = 2
    private const val ET_DYN = 3
    private const val EM_AARCH64 = 183
    private const val EM_X86_64 = 62

    @Throws(IOException::class, IllegalArgumentException::class)
    fun requireAarch64Executable(file: File) =
        requireElf64Executable(file, EM_AARCH64, "AArch64")

    @Throws(IOException::class, IllegalArgumentException::class)
    fun requireX86_64Executable(file: File) =
        requireElf64Executable(file, EM_X86_64, "x86_64")

    private fun requireElf64Executable(file: File, expectedMachine: Int, architecture: String) {
        require(file.isFile) { "Runtime executable is missing: ${file.path}" }
        require(file.length() >= ELF_HEADER_SIZE) {
            "Runtime executable has a truncated ELF header: ${file.path}"
        }

        val header = ByteArray(ELF_HEADER_SIZE)
        file.inputStream().use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) {
                    throw IOException("Cannot read complete ELF header: ${file.path}")
                }
                offset += count
            }
        }

        require(
            header[0].toInt() and 0xff == ELF_MAGIC_0 &&
                header[1].toInt() and 0xff == ELF_MAGIC_1 &&
                header[2].toInt() and 0xff == ELF_MAGIC_2 &&
                header[3].toInt() and 0xff == ELF_MAGIC_3
        ) { "Runtime executable is not an ELF file: ${file.path}" }
        require(header[4].toInt() and 0xff == ELFCLASS64) {
            "Runtime executable must be ELF64: ${file.path}"
        }
        require(header[5].toInt() and 0xff == ELFDATA2LSB) {
            "Runtime executable must be little-endian: ${file.path}"
        }
        require(header[6].toInt() and 0xff == EV_CURRENT) {
            "Runtime executable has an unsupported ELF version: ${file.path}"
        }

        val elfVersion = unsignedIntLe(header, 20)
        require(elfVersion == EV_CURRENT.toLong()) {
            "Runtime executable has an unsupported ELF header version: ${file.path}"
        }
        val declaredHeaderSize = unsignedShortLe(header, 52)
        require(declaredHeaderSize == EXPECTED_ELF_HEADER_SIZE) {
            "Runtime executable has an invalid ELF header size: ${file.path}"
        }

        val type = unsignedShortLe(header, 16)
        val machine = unsignedShortLe(header, 18)
        require(type == ET_EXEC || type == ET_DYN) {
            "Runtime entry point is not an executable/shared ELF: ${file.path}"
        }
        require(machine == expectedMachine) {
            "Runtime executable is not $architecture (e_machine=$machine): ${file.path}"
        }
    }

    private fun unsignedIntLe(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xffL) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xffL) shl 24)

    private fun unsignedShortLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8)
}
