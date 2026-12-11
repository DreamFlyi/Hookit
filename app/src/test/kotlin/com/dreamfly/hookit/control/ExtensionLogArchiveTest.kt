package com.dreamfly.hookit.control

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.*
import org.junit.Test

class ExtensionLogArchiveTest {
    @Test fun successfulSnapshotTransfersOwnershipToTheCaller() {
        val worker = Executors.newSingleThreadExecutor()
        val file = Files.createTempFile("snapshot-delivery-test", ".zip").toFile()
        try {
            awaitLogSnapshot(worker, 5_000) { LogSnapshot(emptyList(), "", extensionArchive = file) }.use {
                assertEquals(file, it.extensionArchive)
                assertTrue(file.exists())
            }
            assertFalse(file.exists())
        } finally { worker.shutdownNow(); file.delete() }
    }

    @Test fun aSnapshotFinishingAfterTimeoutReleasesItsTemporaryArchive() {
        val worker = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val file = Files.createTempFile("snapshot-timeout-test", ".zip").toFile()
        try {
            assertThrows(TimeoutException::class.java) {
                awaitLogSnapshot(worker, 200) {
                    started.countDown()
                    // Some document providers finish I/O even after Future.cancel(true).
                    var released = false
                    while (!released) try { released = release.await(5, TimeUnit.SECONDS) }
                    catch (_: InterruptedException) { }
                    LogSnapshot(emptyList(), "", extensionArchive = file)
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            release.countDown()
            worker.submit { }.get(5, TimeUnit.SECONDS)
            assertFalse(file.exists())
        } finally { release.countDown(); worker.shutdownNow(); file.delete() }
    }

    @Test fun cancellingAQueuedSnapshotDoesNotCreateAnArchiveLater() {
        val worker = Executors.newSingleThreadExecutor()
        val occupied = CountDownLatch(1)
        val release = CountDownLatch(1)
        var created = false
        try {
            worker.execute { occupied.countDown(); release.await(5, TimeUnit.SECONDS) }
            assertTrue(occupied.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) {
                awaitLogSnapshot(worker, 20) { created = true; LogSnapshot(emptyList(), "") }
            }
            release.countDown()
            worker.submit { }.get(5, TimeUnit.SECONDS)
            assertFalse(created)
        } finally { release.countDown(); worker.shutdownNow() }
    }

    @Test fun extensionArchiveIsStreamedInFullAndTemporarySnapshotIsReleased() {
        val file = Files.createTempFile("extension-export-test", ".zip").toFile()
        val raw = "{\"message\":\"完整扩展记录\"}\n".repeat(2000)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("extensions/com.example.fixture/current.jsonl"))
            zip.write(raw.toByteArray()); zip.closeEntry()
        }
        val output = ByteArrayOutputStream()
        LogSnapshot(emptyList(), "", extensionArchive = file, extensionCount = 2000).use { snapshot ->
            assertEquals(2000, snapshot.totalRecords)
            LogArchive.write(output, snapshot, "environment")
        }
        assertFalse(file.exists())
        val files = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(raw, files["extensions/com.example.fixture/current.jsonl"])
        assertTrue(files.getValue("environment.txt").contains("Records: 2000"))
        assertTrue(files.getValue("runtime.txt").contains("extensions/"))
    }
}
