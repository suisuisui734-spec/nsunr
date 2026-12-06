package com.nsunr.runtime

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeExecutableInspectorTest {
    @Test
    fun detectsX86_64Pe32Plus() {
        val file = createPe(0x8664, 0x20B)
        try {
            val result = PeExecutableInspector.inspect(file)
            assertEquals(PeExecutableInspector.Architecture.X86_64, result.architecture)
            assertTrue(result.supportedByCurrentPath)
        } finally {
            file.delete()
        }
    }

    @Test
    fun detectsX86ButDoesNotClaimBox64Support() {
        val file = createPe(0x014C, 0x10B)
        try {
            val result = PeExecutableInspector.inspect(file)
            assertEquals(PeExecutableInspector.Architecture.X86, result.architecture)
            assertFalse(result.supportedByCurrentPath)
        } finally {
            file.delete()
        }
    }

    @Test
    fun rejectsMismatchedMachineAndOptionalHeader() {
        val file = createPe(0x8664, 0x10B)
        try {
            expectIOException { PeExecutableInspector.inspect(file) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun rejectsInvalidDosHeader() {
        val file = createPe(0x8664, 0x20B).apply {
            RandomAccessFileWriter.writeByte(this, 0, 0)
        }
        try {
            expectIOException { PeExecutableInspector.inspect(file) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun rejectsOutOfBoundsPeOffset() {
        val file = createPe(0x8664, 0x20B).apply {
            RandomAccessFileWriter.writeInt32(this, 0x3C, 0x7FFFFFFF)
        }
        try {
            expectIOException { PeExecutableInspector.inspect(file) }
        } finally {
            file.delete()
        }
    }

    private fun createPe(machine: Int, magic: Int): File {
        val peOffset = 0x80
        val optionalHeaderSize = 0xF0
        val bytes = ByteArray(peOffset + 24 + optionalHeaderSize)
        putU16(bytes, 0, 0x5A4D)
        putU32(bytes, 0x3C, peOffset)
        putU32(bytes, peOffset, 0x00004550)
        putU16(bytes, peOffset + 4, machine)
        putU16(bytes, peOffset + 20, optionalHeaderSize)
        putU16(bytes, peOffset + 24, magic)
        val file = File.createTempFile("nsunr-pe-", ".exe")
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
        return file
    }

    private fun putU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
    }

    private fun putU32(bytes: ByteArray, offset: Int, value: Int) {
        for (index in 0 until 4) {
            bytes[offset + index] = (value ushr (index * 8)).toByte()
        }
    }

    private fun expectIOException(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IOException")
        } catch (_: IOException) {
            // Expected.
        }
    }

    private object RandomAccessFileWriter {
        fun writeByte(file: File, offset: Long, value: Int) {
            java.io.RandomAccessFile(file, "rw").use { it.seek(offset); it.write(value) }
        }

        fun writeInt32(file: File, offset: Long, value: Int) {
            java.io.RandomAccessFile(file, "rw").use { output ->
                output.seek(offset)
                for (index in 0 until 4) output.write(value ushr (index * 8))
            }
        }
    }
}
