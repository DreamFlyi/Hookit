package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class DexArchiveTest {
    private fun image(code: Int, name: Char = 'A') = ByteArray(256).apply {
        "dex\n039\u0000".toByteArray().copyInto(this)
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(32, size); putInt(36, 112); putInt(40, 0x12345678)
            putInt(56, 1); putInt(60, 112); putInt(64, 1); putInt(68, 116)
            putInt(96, 1); putInt(100, 120); putInt(104, size - 152); putInt(108, 152)
            putInt(112, 152)
        }
        byteArrayOf(3, 'L'.code.toByte(), name.code.toByte(), ';'.code.toByte(), 0).copyInto(this, 152)
        this[200] = code.toByte()
    }

    @Test fun refillReplacesSnapshotWhileEqualSizeDistinctDexRemains() {
        val directory = Files.createTempDirectory("hookit-archive").toFile()
        try {
            val archive = DexArchive(directory, 2, 512)
            fun store(bytes: ByteArray): Boolean {
                val incoming = File(directory, "incoming.part").apply { writeBytes(bytes) }
                return archive.accept(incoming, DexImage.prepare(incoming, 1024), DexImage.layoutKey(incoming, 1024))
            }
            assertTrue(store(image(0)))
            val original = directory.listFiles()!!.single { it.extension == "dex" }
            assertFalse(store(image(0)))
            assertEquals(1, archive.revision)
            assertTrue(store(image(42)))
            assertFalse(original.exists())
            assertEquals(1, archive.files)
            assertEquals(256L, archive.bytes)
            assertEquals(2, archive.revision)
            assertTrue(store(image(42, 'B')))
            assertEquals(2, archive.files)
            assertEquals(512L, archive.bytes)
            assertEquals(2, directory.listFiles()!!.count { it.extension == "dex" })
        } finally { directory.deleteRecursively() }
    }

    @Test fun budgetFailurePreservesPreviousSnapshot() {
        val directory = Files.createTempDirectory("hookit-budget").toFile()
        try {
            val archive = DexArchive(directory, 1, 256)
            fun store(name: Char) {
                val incoming = File(directory, "incoming.part").apply { writeBytes(image(1, name)) }
                archive.accept(incoming, DexImage.prepare(incoming, 1024), DexImage.layoutKey(incoming, 1024))
            }
            store('A')
            val previous = directory.listFiles()!!.single { it.extension == "dex" }
            assertThrows(IllegalStateException::class.java) { store('B') }
            assertTrue(previous.isFile)
            assertEquals(1, archive.files)
            assertEquals(1, archive.revision)
        } finally { directory.deleteRecursively() }
    }
}
