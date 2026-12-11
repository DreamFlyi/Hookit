package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32

class DexImageTest {
    private fun image(size: Int = 196608): ByteArray = ByteArray(size).apply {
        "dex\n039\u0000".toByteArray().copyInto(this)
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(32, size); putInt(36, 112); putInt(40, 0x12345678)
            putInt(104, size - 112); putInt(108, 112)
        }
    }
    @Test fun repairsChecksumsWithBoundedBuffersAndIsIdempotent() {
        val file = File.createTempFile("hookit-dex", ".dex")
        try {
            file.writeBytes(image())
            val digest = DexImage.prepare(file, 1L shl 20)
            val bytes = file.readBytes()
            val sha = MessageDigest.getInstance("SHA-1").digest(bytes.copyOfRange(32, bytes.size))
            assertArrayEquals(sha, bytes.copyOfRange(12, 32))
            val checksum = Adler32().apply { update(bytes, 12, bytes.size - 12) }.value.toInt()
            assertEquals(checksum, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(8))
            assertEquals(SnapshotCodec.sha256(bytes), digest)
            assertEquals(digest, DexImage.prepare(file, 1L shl 20))
            // Same file size must not cause changed/unpacked code to be discarded as a duplicate.
            bytes[bytes.lastIndex] = 42
            file.writeBytes(bytes)
            assertNotEquals(digest, DexImage.prepare(file, 1L shl 20))
        } finally { file.delete() }
    }
    @Test fun rejectsTruncationOversizeUnknownVersionAndOverflowingTables() {
        val valid = image()
        assertEquals(valid.size, DexHeader.fileSize(valid, valid.size.toLong(), valid.size.toLong()))
        assertThrows(IllegalArgumentException::class.java) { DexHeader.fileSize(valid, valid.size.toLong() - 1) }
        assertThrows(IllegalArgumentException::class.java) { DexHeader.fileSize(valid, 1L shl 20, 112) }
        assertThrows(IllegalArgumentException::class.java) { DexHeader.fileSize(valid.copyOf(111), 1L shl 20) }
        val invalid = valid.copyOf().apply { this[6] = '1'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { DexHeader.fileSize(invalid, 1L shl 20) }
        val table = valid.copyOf().apply {
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply { putInt(96, Int.MAX_VALUE); putInt(100, 112) }
        }
        assertThrows(IllegalArgumentException::class.java) { DexHeader.fileSize(table, 1L shl 20) }
    }

    /** Every version Android has shipped must be readable; 031 never existed and must not be. */
    @Test fun acceptsShippedDexHeadersAndIdentifiesCompactDexWithoutExportingIt() {
        listOf("035", "037", "038", "039", "040", "041").forEach { version ->
            val header = image().copyOf().apply {
                version.toByteArray().copyInto(this, 4)
                if (version == "041") ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(36, 120); putInt(104, size - 120); putInt(108, 120)
                    putInt(112, size); putInt(116, 0)
                }
            }
            assertEquals(DexHeader.Format.DEX, DexHeader.probe(header, 1L shl 20).format)
            assertTrue(version, DexHeader.probe(header, 1L shl 20).strict)
        }
        listOf("031", "036", "042", "999").forEach { version ->
            assertFalse(version, DexHeader.probe(image().apply { version.toByteArray().copyInto(this, 4) }, 1L shl 20).strict)
        }
        val compact = compactImage()
        val probe = DexHeader.probe(compact, 1L shl 20)
        assertEquals(DexHeader.Format.COMPACT_DEX, probe.format)
        assertEquals(compact.size, probe.size)
        assertFalse(probe.strict)
    }

    @Test fun rejectsImagesWithIncompleteTablesBeforeChecksumRepair() {
        val broken = image().copyOf().apply {
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply { putInt(96, Int.MAX_VALUE); putInt(100, 112) }
        }
        assertFalse(DexHeader.probe(broken, 1L shl 20).strict)
        val file = File.createTempFile("hookit-lenient", ".dex")
        try {
            val original = broken.copyOf()
            file.writeBytes(broken)
            assertThrows(IllegalArgumentException::class.java) { DexImage.prepare(file, 1L shl 20) }
            assertArrayEquals(original, file.readBytes())
        } finally { file.delete() }
    }

    @Test fun validatesMapRecordsAgainstFileBoundsAndHeaderBeforeRepair() {
        val file = File.createTempFile("hookit-map", ".dex")
        try {
            val valid = image(172)
            ByteBuffer.wrap(valid).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(52, 120)
                putInt(56, 1)
                putInt(60, 112)
                putInt(104, 56)
                putInt(108, 116)
                putInt(112, 116)
                putInt(120, 4)
                // Header, one string ID, the empty string's data, then the map itself.
                putInt(128, 1)
                putShort(136, 1)
                putInt(140, 1)
                putInt(144, 112)
                putShort(148, 0x2002)
                putInt(152, 1)
                putInt(156, 116)
                putShort(160, 0x1000)
                putInt(164, 1)
                putInt(168, 120)
            }
            file.writeBytes(valid)
            assertEquals(64, DexImage.prepare(file, 1024).length)

            val corruptions = listOf<ByteBuffer.() -> Unit>(
                { putInt(120, Int.MAX_VALUE) }, // impossible map byte length
                { putInt(120, 5) },             // fifth record is past EOF
                { putShort(136, 0) },           // duplicate section type
                { putInt(140, 2) },             // table count disagrees with the header
                { putInt(144, 108) },           // table overlaps the header
                { putInt(168, 124) },           // wrong self-reference
                { putInt(104, 52) },            // map straddles the end of the data section
            )
            for (corrupt in corruptions) {
                val bytes = valid.copyOf()
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).corrupt()
                file.writeBytes(bytes)
                assertThrows(IllegalArgumentException::class.java) { DexImage.prepare(file, 1024) }
                assertArrayEquals(bytes, file.readBytes())
            }
        } finally { file.delete() }
    }

    @Test fun compactDexIsNeverMislabeledAsAStandaloneDex() {
        val compact = compactImage()
        val file = File.createTempFile("hookit-cdex", ".dex")
        try {
            file.writeBytes(compact)
            assertThrows(IllegalArgumentException::class.java) { DexImage.prepare(file, 1L shl 20) }
            assertArrayEquals(compact, file.readBytes())
        } finally { file.delete() }
    }

    private fun compactImage(size: Int = 4096): ByteArray = ByteArray(size).apply {
        "cdex001\u0000".toByteArray().copyInto(this)
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(32, size); putInt(36, DexHeader.COMPACT_HEADER_SIZE)
            putInt(104, size - DexHeader.COMPACT_HEADER_SIZE); putInt(108, DexHeader.COMPACT_HEADER_SIZE)
        }
    }

    @Test fun rejectsFalseMagicEndianMisalignmentAndInvalidContainerHeaders() {
        val badHeaders = listOf(
            image().apply { this[7] = 1 },
            image().apply { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(40, 0x78563412) },
            image().apply { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(56, 1).putInt(60, 113) },
            image().apply { "041".toByteArray().copyInto(this, 4) },
            image().apply {
                "041".toByteArray().copyInto(this, 4)
                ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(36, 120).putInt(112, size).putInt(116, 120)
            }
        )
        badHeaders.forEach { assertThrows(IllegalArgumentException::class.java) { DexHeader.fileSize(it, 1L shl 20) } }
    }

    @Test fun checksumOnlyVariantsHaveTheSameExportIdentity() {
        val file = File.createTempFile("hookit-identity", ".dex")
        try {
            file.writeBytes(image())
            val first = DexImage.prepare(file, 1L shl 20)
            file.writeBytes(image().apply { fill(42, 8, 32) })
            assertEquals(first, DexImage.prepare(file, 1L shl 20))
        } finally { file.delete() }
    }

    @Test fun hostileFixedHeadersAreClassifiedWithoutThrowingOrRepairingThem() {
        assertEquals(DexHeader.Format.UNKNOWN, DexHeader.probe(ByteArray(112), 1024).format)
        assertEquals(DexHeader.Format.UNKNOWN, DexHeader.probe(ByteArray(111), 1024).format)
        val random = java.util.Random(20261211)
        repeat(1000) {
            val header = image(120)
            random.nextBytes(header)
            // Keep recognizable magic so random lengths, offsets and endian values are inspected.
            "dex\n039\u0000".toByteArray().copyInto(header)
            assertFalse(DexHeader.probe(header, Long.MAX_VALUE).strict)
        }
    }
}
