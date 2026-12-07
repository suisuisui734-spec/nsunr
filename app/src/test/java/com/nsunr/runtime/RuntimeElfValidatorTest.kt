package com.nsunr.runtime

import java.io.File
import java.nio.file.Files
import org.junit.Assert.fail
import org.junit.Test

class RuntimeElfValidatorTest {
    @Test
    fun acceptsAarch64ExecutableAndSharedObjectHeaders() {
        val executable = fixture(type = 2, machine = 183)
        val sharedObject = fixture(type = 3, machine = 183)
        try {
            RuntimeElfValidator.requireAarch64Executable(executable)
            RuntimeElfValidator.requireAarch64Executable(sharedObject)
        } finally {
            executable.delete()
            sharedObject.delete()
        }
    }

    @Test
    fun acceptsX8664WineGuestAndRejectsAarch64ForThatRole() {
        val wineGuest = fixture(type = 2, machine = 62)
        val wrongArchitecture = fixture(type = 2, machine = 183)
        try {
            RuntimeElfValidator.requireX86_64Executable(wineGuest)
            assertRejectedX86_64(wrongArchitecture)
        } finally {
            wineGuest.delete()
            wrongArchitecture.delete()
        }
    }

    @Test
    fun rejectsNonElfAndTruncatedFiles() {
        val notElf = Files.createTempFile("runtime-not-elf", ".bin").toFile()
        val truncated = Files.createTempFile("runtime-truncated", ".bin").toFile()
        val shortHeader = fixture(type = 2, machine = 183).apply {
            writeBytes(readBytes().copyOf(20))
        }
        try {
            notElf.writeBytes(ByteArray(32))
            truncated.writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
            assertRejected(notElf)
            assertRejected(truncated)
            assertRejected(shortHeader)
        } finally {
            notElf.delete()
            truncated.delete()
            shortHeader.delete()
        }
    }

    @Test
    fun rejectsWrongClassEndiannessAndMachine() {
        val wrongClass = fixture(type = 2, machine = 183, elfClass = 1)
        val wrongEndian = fixture(type = 2, machine = 183, dataEncoding = 2)
        val wrongMachine = fixture(type = 2, machine = 62)
        try {
            assertRejected(wrongClass)
            assertRejected(wrongEndian)
            assertRejected(wrongMachine)
        } finally {
            wrongClass.delete()
            wrongEndian.delete()
            wrongMachine.delete()
        }
    }

    @Test
    fun rejectsInvalidHeaderVersionAndDeclaredHeaderSize() {
        val wrongVersion = fixture(type = 2, machine = 183, elfVersion = 2)
        val wrongHeaderSize = fixture(type = 2, machine = 183, headerSize = 52)
        try {
            assertRejected(wrongVersion)
            assertRejected(wrongHeaderSize)
        } finally {
            wrongVersion.delete()
            wrongHeaderSize.delete()
        }
    }

    @Test
    fun rejectsUnsupportedElfType() {
        val relocatable = fixture(type = 1, machine = 183)
        try {
            assertRejected(relocatable)
        } finally {
            relocatable.delete()
        }
    }

    private fun assertRejected(file: File) {
        try {
            RuntimeElfValidator.requireAarch64Executable(file)
            fail("Expected invalid ELF header to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: runtime entry points must be valid AArch64 ELF files.
        }
    }

    private fun assertRejectedX86_64(file: File) {
        try {
            RuntimeElfValidator.requireX86_64Executable(file)
            fail("Expected non-x86_64 ELF header to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: Wine's Unix entry point must be x86_64 for Box64.
        }
    }

    private fun fixture(
        type: Int,
        machine: Int,
        elfClass: Int = 2,
        dataEncoding: Int = 1,
        elfVersion: Int = 1,
        headerSize: Int = 64
    ): File {
        val bytes = ByteArray(64)
        bytes[0] = 0x7f
        bytes[1] = 0x45
        bytes[2] = 0x4c
        bytes[3] = 0x46
        bytes[4] = elfClass.toByte()
        bytes[5] = dataEncoding.toByte()
        bytes[6] = 1
        bytes[20] = (elfVersion and 0xff).toByte()
        bytes[21] = ((elfVersion ushr 8) and 0xff).toByte()
        bytes[22] = ((elfVersion ushr 16) and 0xff).toByte()
        bytes[23] = ((elfVersion ushr 24) and 0xff).toByte()
        bytes[52] = (headerSize and 0xff).toByte()
        bytes[53] = ((headerSize ushr 8) and 0xff).toByte()
        bytes[16] = (type and 0xff).toByte()
        bytes[17] = ((type ushr 8) and 0xff).toByte()
        bytes[18] = (machine and 0xff).toByte()
        bytes[19] = ((machine ushr 8) and 0xff).toByte()
        return Files.createTempFile("runtime-elf", ".bin").toFile().apply {
            writeBytes(bytes)
        }
    }
}
