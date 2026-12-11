package com.dreamfly.hookit.control

import com.dreamfly.hookit.core.SnapshotCodec
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DexExportTest {
    private fun source(directory: File, text: String): File {
        val bytes = text.toByteArray()
        return File(directory, "${SnapshotCodec.sha256(bytes)}.dex").apply { writeBytes(bytes) }
    }

    @Test fun repeatedExportsNeverReuseOrDeleteAnExistingExport() {
        val parent = Files.createTempDirectory("hookit-export").toFile()
        try {
            val image = source(parent, "previous successful export")
            val sizes = mapOf(image to image.length())
            val first = DexExport.exportLocal(parent, "same-session", sizes, ExportControl())
            val second = DexExport.exportLocal(parent, "same-session", sizes, ExportControl())
            assertNotEquals(first, second)
            for (export in listOf(first, second)) {
                assertEquals(image.name, export.listFiles()!!.single().name)
                assertArrayEquals(image.readBytes(), File(export, image.name).readBytes())
            }
        } finally { parent.deleteRecursively() }
    }

    @Test fun aConflictingFileIsAlsoPreserved() {
        val parent = Files.createTempDirectory("hookit-export-file").toFile()
        try {
            val existing = File(parent, "same-session").apply { writeText("keep") }
            val image = source(parent, "export")
            val directory = DexExport.exportLocal(parent, existing.name, mapOf(image to image.length()), ExportControl())
            assertNotEquals(existing, directory)
            assertTrue(directory.isDirectory)
            assertEquals("keep", existing.readText())
        } finally { parent.deleteRecursively() }
    }

    @Test fun sameLengthCorruptionInSecondImageDiscardsTheWholeNewExport() {
        val parent = Files.createTempDirectory("hookit-export-digest").toFile()
        try {
            val first = source(parent, "first")
            val second = source(parent, "verified")
            val sizes = linkedMapOf(first to first.length(), second to second.length())
            val previous = DexExport.exportLocal(parent, "session", sizes, ExportControl())
            val before = parent.list()!!.toSet()
            second.writeText("modified")
            assertThrows(IllegalStateException::class.java) {
                DexExport.exportLocal(parent, "session", sizes, ExportControl())
            }
            assertEquals(before, parent.list()!!.toSet())
            assertEquals("verified", File(previous, second.name).readText())
        } finally { parent.deleteRecursively() }
    }

    @Test fun concurrentExportsWithTheSameNameEachPublishACompleteDirectory() {
        val parent = Files.createTempDirectory("hookit-export-race").toFile()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val image = source(parent, "export")
            val start = CountDownLatch(1)
            val exports = List(4) {
                pool.submit<File> {
                    start.await()
                    DexExport.exportLocal(parent, "session", mapOf(image to image.length()), ExportControl())
                }
            }
            start.countDown()
            val directories = exports.map { it.get(5, TimeUnit.SECONDS) }.toSet()
            assertEquals(exports.size, directories.size)
            directories.forEach { assertArrayEquals(image.readBytes(), File(it, image.name).readBytes()) }
        } finally {
            pool.shutdownNow()
            parent.deleteRecursively()
        }
    }
}
