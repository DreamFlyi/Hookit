package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.DexHeader
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SocialDexArchiveTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun combinesApkSplitAndDumpImagesAndDeduplicatesTheirContents() {
        val first = image(1)
        val second = image(2)
        val third = image(3)
        val base = apk("base.apk", "classes.dex" to first, "classes2.dex" to second,
            "assets/classes.dex" to image(99), "AndroidManifest.xml" to byteArrayOf(1))
        val split = apk("split.apk", "classes.dex" to third)
        val dump = temporary.newFile("dump.dex").apply { writeBytes(first) }
        val scratch = temporary.newFolder("scratch")
        var merged: File? = null

        SocialDexArchive.use(listOf(base.path, split.path, dump.path), scratch, {}) { path ->
            merged = File(path)
            assertNotEquals(base.path, path)
            ZipFile(path).use { zip ->
                val entries = zip.entries().asSequence().toList()
                assertEquals(listOf("classes.dex", "classes2.dex", "classes3.dex"), entries.map { it.name })
                assertTrue(entries.all { it.method == ZipEntry.STORED })
                listOf(first, second, third).zip(entries).forEach { (expected, entry) ->
                    assertArrayEquals(expected, zip.getInputStream(entry).use { it.readBytes() })
                }
            }
        }

        assertFalse(requireNotNull(merged).exists())
        assertEquals(0, scratch.listFiles()!!.size)
        assertTrue(base.exists())
        assertTrue(split.exists())
        assertTrue(dump.exists())
    }

    @Test fun singleCompleteApkReusesItsExistingMultidexInput() {
        val base = apk("base.apk", "classes.dex" to image(1), "classes2.dex" to image(2))
        val result = SocialDexArchive.use(listOf(base.path), null, {}) { path ->
            assertEquals(base.path, path)
            "resolved"
        }
        assertEquals("resolved", result)
        assertTrue(base.exists())
    }

    @Test fun repeatedApkPathsRetainTheNoCopyFastPath() {
        val base = apk("base.apk", "classes.dex" to image(1))
        assertEquals(base.path, SocialDexArchive.use(listOf(base.path, base.path), null, {}) { it })
    }

    @Test fun malformedAndCompactImagesAreNotPassedToNativeParsing() {
        val valid = image(1)
        val truncated = image(2).copyOf(DexHeader.SIZE)
        val compact = image(3).apply { "cdex001\u0000".toByteArray().copyInto(this) }
        val base = apk("base.apk", "classes.dex" to valid, "classes2.dex" to truncated,
            "classes3.dex" to compact)
        val scratch = temporary.newFolder("scratch")
        SocialDexArchive.use(listOf(base.path), scratch, {}) { path ->
            assertNotEquals(base.path, path)
            ZipFile(path).use { zip ->
                assertEquals(1, zip.size())
                assertArrayEquals(valid, zip.getInputStream(zip.getEntry("classes.dex")).use { it.readBytes() })
            }
        }
        assertEquals(0, scratch.listFiles()!!.size)
    }

    @Test fun archiveIsRemovedWhenResolutionFails() {
        val dump = temporary.newFile("dump.dex").apply { writeBytes(image(1)) }
        val scratch = temporary.newFolder("scratch")
        val failure = IllegalStateException("resolution failed")
        val actual = runCatching {
            SocialDexArchive.use(listOf(dump.path), scratch, {}) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, actual)
        assertEquals(0, scratch.listFiles()!!.size)
    }

    @Test fun cancellationDuringStreamingRemovesThePartialArchive() {
        val dump = temporary.newFile("dump.dex").apply { writeBytes(image(1, 256 * 1024)) }
        val scratch = temporary.newFolder("scratch")
        val cancelled = IllegalStateException("cancelled")
        var copyingChecks = 0
        val actual = runCatching {
            SocialDexArchive.use(listOf(dump.path), scratch, {
                if (scratch.listFiles()!!.isNotEmpty() && ++copyingChecks == 4) throw cancelled
            }) { fail("A cancelled archive must not be opened by DexKit") }
        }.exceptionOrNull()
        assertSame(cancelled, actual)
        assertEquals(0, scratch.listFiles()!!.size)
    }

    @Test fun imageAndByteBudgetsRejectInputsBeforeNativeAllocation() {
        SocialDexArchive.checkBudget(SocialDexArchive.MAX_IMAGES - 1, SocialDexArchive.MAX_BYTES - 128, 128)
        assertThrows(IllegalArgumentException::class.java) {
            SocialDexArchive.checkBudget(SocialDexArchive.MAX_IMAGES, 0, 128)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SocialDexArchive.checkBudget(1, SocialDexArchive.MAX_BYTES - 127, 128)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SocialDexArchive.checkBudget(1, 128, Long.MAX_VALUE)
        }
    }

    @Test fun noValidImagesDoesNotStartNativeParsingOrCreateTemporaryFiles() {
        val invalid = temporary.newFile("invalid.dex").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertNull(SocialDexArchive.use(listOf(invalid.path), null, {}) { fail("No valid images") })
    }

    private fun image(marker: Int, size: Int = 128): ByteArray = ByteArray(size).apply {
        "dex\n039\u0000".toByteArray().copyInto(this)
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(32, size)
            putInt(36, DexHeader.SIZE)
            putInt(40, 0x12345678)
        }
        this[120] = marker.toByte()
    }

    private fun apk(name: String, vararg entries: Pair<String, ByteArray>): File = temporary.newFile(name).apply {
        ZipOutputStream(outputStream()).use { output ->
            for ((entry, bytes) in entries) {
                output.putNextEntry(ZipEntry(entry))
                output.write(bytes)
                output.closeEntry()
            }
        }
    }
}
