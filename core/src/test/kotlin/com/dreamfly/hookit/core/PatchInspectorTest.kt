package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PatchInspectorTest {
    private fun dex(version: String = "039", size: Int = 131072): ByteArray {
        val bytes = ByteArray(size)
        val headerSize = if (version == "041") 120 else 112
        val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n$version\u0000".toByteArray().copyInto(bytes)
        view.putInt(32, size).putInt(36, headerSize).putInt(40, 0x12345678)
        if (version == "041") view.putInt(112, size)
        view.putInt(104, size - headerSize).putInt(108, headerSize)
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(bytes, 32, size - 32)
        sha1.digest().copyInto(bytes, 12)
        view.putInt(8, Adler32().apply { update(bytes, 12, size - 12) }.value.toInt())
        return bytes
    }

    private fun archive(vararg entries: Pair<String, ByteArray>, stored: Boolean = false): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.setComment("归档备注")
            for ((name, bytes) in entries) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test fun checksOriginalDexHeaderAndDigestsIncluding041() {
        for (version in listOf("035", "039", "041")) {
            val bytes = dex(version)
            val report = PatchInspector.inspect(bytes.inputStream())
            assertEquals("DEX", report.format)
            val hash = SnapshotCodec.sha256(bytes)
            assertEquals(hash, report.sha256)
            assertEquals(PatchDexEntry("classes.dex", version, bytes.size.toLong(), hash), report.entries.single())
        }
    }

    @Test fun reportsTheFailedDigestOrLengthWithoutNormalizingTheInput() {
        val original = dex()
        val cases = listOf(
            original.copyOf().apply { this[lastIndex] = 1 } to "SHA-1",
            original.copyOf().apply { this[8] = (this[8].toInt() xor 1).toByte() } to "Adler-32",
            original.copyOf(original.size - 1) to "不完整",
            original.copyOf(original.size + 1) to "实际长度",
            original.copyOf(25) to "文件头不完整",
        )
        for ((bytes, expected) in cases) {
            val before = bytes.copyOf()
            val error = assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(bytes.inputStream()) }
            assertTrue(error.message, expected in error.message.orEmpty())
            assertArrayEquals(before, bytes)
        }
    }

    @Test fun readsStoredAndDeflatedMultidexAndIncludesZipMetadataInWholeFileHash() {
        for (stored in listOf(false, true)) {
            val main = dex()
            val extra = dex("041")
            val bytes = archive("assets/内部.txt" to byteArrayOf(9), "classes.dex" to main,
                "assets/classes.dex" to byteArrayOf(1), "classes10.dex" to extra, stored = stored)
            val report = PatchInspector.inspect(bytes.inputStream())
            assertEquals("APK/ZIP", report.format)
            assertEquals(SnapshotCodec.sha256(bytes), report.sha256)
            assertEquals(listOf("classes.dex", "classes10.dex"), report.entries.map { it.name })
            assertEquals(listOf(SnapshotCodec.sha256(main), SnapshotCodec.sha256(extra)), report.entries.map { it.sha256 })
        }
    }

    @Test fun rejectsNestedOnlyCorruptCentralOffsetsAndTruncatedArchives() {
        val nested = archive("../classes.dex" to dex(), "assets/classes.dex" to dex())
        assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(nested.inputStream()) }
        val zip = archive("classes.dex" to dex())
        val commentSize = "归档备注".toByteArray().size
        val view = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val central = view.getInt(zip.size - commentSize - 22 + 16)
        val wrongName = zip.copyOf().apply { this[central + 46] = 'x'.code.toByte() }
        val wrongOffset = zip.copyOf().apply { this[central + 42] = 1 }
        for (bad in listOf(wrongName, wrongOffset, zip.copyOf(central), zip.copyOf(zip.size - 1))) {
            assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(bad.inputStream()) }
        }
    }

    @Test fun acceptsAndroidApkPaddingRecordsWithoutTreatingThemAsCentralEntries() {
        val zip = archive("classes.dex" to dex(), stored = true)
        val padding = ByteArray(46)
        ByteBuffer.wrap(padding).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, 0x04034b50)
            putShort(4, 20)
            putShort(28, 16)
        }
        val footer = zip.size - "归档备注".toByteArray().size - 22
        val view = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
        val central = view.getInt(footer + 16)
        view.putInt(central + 42, padding.size)
        view.putInt(footer + 16, central + padding.size)
        val bytes = padding + zip
        val report = PatchInspector.inspect(bytes.inputStream())
        assertEquals("classes.dex", report.entries.single().name)
        assertEquals(SnapshotCodec.sha256(bytes), report.sha256)
    }

    @Test fun refusesDuplicateLocalDexNamesAndAttributesCorruptionToTheEntry() {
        val input = archive("classes2.dex" to dex(), "classes3.dex" to dex())
        val old = "classes3.dex".toByteArray()
        val new = "classes2.dex".toByteArray()
        for (start in 0..input.size - old.size) {
            if (old.indices.all { i -> input[start + i] == old[i] }) new.copyInto(input, start)
        }
        val duplicate = assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(input.inputStream()) }
        assertTrue(duplicate.message.orEmpty().contains("重名 DEX：classes2.dex"))
        val corrupted = dex().apply { this[lastIndex] = 1 }
        val zip = archive("classes.dex" to dex(), "classes2.dex" to corrupted)
        val error = assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(zip.inputStream()) }
        assertTrue(error.message.orEmpty().contains("classes2.dex：SHA-1"))
    }

    @Test fun countsNonDexExpansionAndWholeArchiveSizeAgainstIndependentBudgets() {
        val zip = archive("classes.dex" to dex(size = 256), "assets/padding" to ByteArray(4096))
        assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(zip.inputStream(), zip.size - 1L, 10000) }
        assertThrows(IllegalArgumentException::class.java) { PatchInspector.inspect(zip.inputStream(), 10000, 4351) }
        assertEquals(1, PatchInspector.inspect(zip.inputStream(), zip.size.toLong(), 4352).entries.size)
    }

    @Test fun honorsInterruptionAndLeavesTheCallerInControlOfTheStream() {
        var closed = false
        val source = object : ByteArrayInputStream(archive("classes.dex" to dex())) {
            override fun close() { closed = true }
        }
        Thread.currentThread().interrupt()
        try {
            assertThrows(InterruptedIOException::class.java) { PatchInspector.inspect(source) }
        } finally { Thread.interrupted() }
        PatchInspector.inspect(source)
        assertFalse(closed)
    }
}
