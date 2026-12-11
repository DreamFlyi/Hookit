package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DexMemoryTest {
    @Test fun mapsParserSeparatesMetadataFromPaths() {
        val file = DexMemory.parseRegion("70000000-70200000 r--p 00001000 fd:01 42 /data/app/host/base.apk (deleted)")!!
        assertEquals("/data/app/host/base.apk (deleted)", file.path)
        assertEquals(0x70000000L, file.start)
        assertTrue(file.readable)
        assertEquals("", DexMemory.parseRegion("10000-20000 rw-p 00000000 00:00 0")!!.path)
        assertEquals("[anon:dalvik-main space]", DexMemory.parseRegion("10000-20000 rw-p 00000000 00:00 0 [anon:dalvik-main space]")!!.path)
        assertNull(DexMemory.parseRegion("20000-10000 rw-p 0 0 0"))
        assertNull(DexMemory.parseRegion("invalid"))
    }

    @Test fun mappingScanFindsDexPastFirstMegabyteWithJniSizedReads() {
        val bytes = ByteArray(2 * 1024 * 1024)
        val offset = 1536 * 1024
        image(512).copyInto(bytes, offset)
        val memory = Bytes(bytes)
        val found = mutableListOf<Long>()
        scanner(memory).scanMappings(listOf(memory.region("/data/app/host/base.apk"))) { _, address, size ->
            found += address
            assertEquals(512, size)
        }
        assertEquals(listOf(memory.base + offset), found)
        assertTrue(memory.largestRead <= 65536)
    }

    @Test fun heapScanFindsAnonymousAndNamedArtAllocations() {
        for (path in listOf("", "[heap]", "[anon:dalvik-main space]")) {
            val memory = Bytes(ByteArray(4096).also { image(512).copyInto(it, 512) })
            var found = 0
            val scanner = scanner(memory)
            scanner.scanMappings(listOf(memory.region(path))) { _, _, _ -> found++ }
            assertEquals(0, found)
            scanner.scanHeap(listOf(memory.region(path))) { _, _, _ -> found++ }
            assertEquals(1, found)
        }
    }

    @Test fun failedCandidateTransferCanBeRetried() {
        val memory = Bytes(ByteArray(65536).also { image(512).copyInto(it) })
        val scanner = scanner(memory)
        val regions = listOf(memory.region("/data/local/host.dex"))
        try {
            scanner.scanMappings(regions) { _, _, _ -> error("transfer interrupted") }
            fail("expected failed transfer")
        } catch (_: IllegalStateException) { }
        assertEquals(0, scanner.images)
        scanner.scanMappings(regions) { _, _, _ -> }
        assertEquals(1, scanner.images)
    }

    @Test fun mappingScanSkipsCompactDex() {
        val compact = image(512).also { bytes ->
            "cdex001\u0000".toByteArray().copyInto(bytes)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(36, 136)
        }
        val memory = Bytes(ByteArray(4096).also { compact.copyInto(it, 512) })
        val found = mutableListOf<Long>()
        scanner(memory).scanMappings(listOf(memory.region("/data/host.cdex"))) { _, address, size ->
            found += address
            assertEquals(512, size)
        }
        assertTrue(found.isEmpty())
    }

    @Test fun unreadableMappingsStillConsumeTheScanBudget() {
        var attempts = 0
        var requested = 0L
        val memory = object : MemoryReader {
            override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
                attempts++
                requested += size
                return false
            }
        }
        scanner(memory).scanMappings(listOf(MemoryRegion(0x10000, 0x10000 + DexMemory.SCAN_BYTES * 10, true, "/data/host.bin"))) { _, _, _ -> fail() }
        assertTrue(attempts > 0)
        assertTrue(requested <= DexMemory.SCAN_BYTES)
    }

    @Test fun failedLargeReadStillFindsDexBeforeAnUnreadablePage() {
        val bytes = Bytes(ByteArray(65536).also { image(512).copyInto(it, 512) })
        val memory = object : MemoryReader {
            override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
                if (address < bytes.base + 8192 && address + size > bytes.base + 4096) return false
                return bytes.read(address, buffer, size)
            }
        }
        val found = mutableListOf<Long>()
        scanner(memory).scanMappings(listOf(bytes.region("/data/host.bin"))) { _, address, _ -> found += address }
        assertEquals(listOf(bytes.base + 512), found)
    }

    @Test fun falseMagicDoesNotHideANearbyValidHeader() {
        val memory = Bytes(ByteArray(4096).also {
            "dex\n".toByteArray().copyInto(it, 512)
            image(512).copyInto(it, 528)
        })
        val found = mutableListOf<Long>()
        scanner(memory).scanMappings(listOf(memory.region("/data/host.bin"))) { _, address, _ -> found += address }
        assertEquals(listOf(memory.base + 528), found)
    }

    @Test fun pointerProbeHandlesShortArtObjectsAndTaggedPointers() {
        for (width in listOf(4, 8)) {
            val memory = Bytes(ByteArray(4096).also { bytes ->
                image(512).copyInto(bytes, 512)
                val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (width == 8) {
                    view.putLong(4096 - 16, 0xab00_0000_0010_0200UL.toLong())
                    view.putLong(4096 - 8, 512)
                } else {
                    view.putInt(4096 - 16, 0x100200)
                    view.putInt(4096 - 12, 512)
                }
            })
            val found = mutableListOf<Long>()
            val unresolved = DexMemory.Scanner(memory, {}, {}, pointerWidth = { width }).scanCookies(
                longArrayOf(memory.base + 4096 - 16)) { _, address, _ -> found += address }
            assertEquals(listOf(memory.base + 512), found)
            assertTrue(unresolved.isEmpty())
        }
    }

    @Test fun refreshedPassCanCaptureChangedBytesAtTheSameAddress() {
        val memory = Bytes(ByteArray(4096).also { image(512).copyInto(it) })
        val seen = mutableSetOf<Long>()
        val found = mutableListOf<Byte>()
        fun pass() = DexMemory.Scanner(memory, {}, {}, seen).scanMappings(listOf(memory.region("/data/host.bin"))) { _, _, _ ->
            found += memory.bytes[200]
        }
        pass(); pass()
        memory.bytes[200] = 1
        seen.clear(); pass()
        assertEquals(listOf(0.toByte(), 1.toByte()), found)
    }

    @Test fun cookieExtractionRequiresMatchingBeginAndSizeAndDoesNotSweepUnrelatedImages() {
        for (width in listOf(4, 8)) {
            val memory = Bytes(ByteArray(4096).also { bytes ->
                image(512).copyInto(bytes, 512)
                image(512).copyInto(bytes, 2048) // No cookie owns this image.
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                    if (width == 8) { putLong(8, 0x100200); putLong(16, 513) }
                    else { putInt(4, 0x100200); putInt(8, 513) }
                }
            })
            val found = mutableListOf<Long>()
            val invalid = DexMemory.Scanner(memory, {}, {}, pointerWidth = { width }).scanCookies(longArrayOf(memory.base)) {
                _, address, _ -> found += address
            }
            assertArrayEquals(longArrayOf(memory.base), invalid)
            assertTrue(found.isEmpty())
            ByteBuffer.wrap(memory.bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                if (width == 8) putLong(16, 512) else putInt(8, 512)
            }
            val unresolved = DexMemory.Scanner(memory, {}, {}, pointerWidth = { width }).scanCookies(longArrayOf(memory.base, memory.base)) {
                _, address, _ -> found += address
            }
            assertTrue(unresolved.isEmpty())
            assertEquals(listOf(memory.base + 512), found)
        }
    }

    @Test fun unresolvedCookieWrappersCanBeFollowedWithoutReadingMaps() {
        val memory = Bytes(ByteArray(4096).also { bytes ->
            image(512).copyInto(bytes, 512)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                putLong(0, 0x100100) // Wrapper, not a Begin()/Size() pair.
                putLong(256, 0x100200)
                putLong(264, 512)
            }
        })
        val scanner = DexMemory.Scanner(memory, {}, {}, pointerWidth = { 8 })
        val found = mutableListOf<Long>()
        val unresolved = scanner.scanCookies(longArrayOf(memory.base)) { _, address, _ -> found += address }
        assertArrayEquals(longArrayOf(memory.base), unresolved)
        scanner.scanObjectGraph(unresolved, emptyList()) { _, address, _ -> found += address }
        assertEquals(listOf(memory.base + 512), found)
    }

    @Test fun exportedImageDoesNotValidateAnotherCookiesMismatchedSize() {
        for (width in listOf(4, 8)) {
            val memory = Bytes(ByteArray(4096).also { bytes ->
                image(512).copyInto(bytes, 512)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                    if (width == 8) {
                        putLong(8, 0x100200); putLong(16, 512)
                        putLong(264, 0x100200); putLong(272, 513)
                    } else {
                        putInt(4, 0x100200); putInt(8, 512)
                        putInt(260, 0x100200); putInt(264, 513)
                    }
                }
            })
            val scanner = DexMemory.Scanner(memory, {}, {}, pointerWidth = { width })
            var exported = 0
            val unresolved = scanner.scanCookies(longArrayOf(memory.base, memory.base + 256)) { _, _, _ -> exported++ }
            assertEquals(1, exported)
            assertArrayEquals(longArrayOf(memory.base + 256), unresolved)
        }
    }

    @Test fun objectScanChecksDirectImagePointersWithoutAnAdjacentSize() {
        for (width in listOf(4, 8)) {
            val memory = Bytes(ByteArray(4096).also { bytes ->
                image(512).copyInto(bytes, 2048)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                    if (width == 8) putLong(0, 0x100800) else putInt(0, 0x100800)
                }
            })
            val scanner = DexMemory.Scanner(memory, {}, {}, pointerWidth = { width })
            val found = mutableListOf<Long>()
            val unresolved = scanner.scanCookies(longArrayOf(memory.base)) { _, address, _ -> found += address }
            assertTrue(found.isEmpty())
            assertArrayEquals(longArrayOf(memory.base), unresolved)
            scanner.scanObjectGraph(unresolved, emptyList()) { _, address, _ -> found += address }
            assertEquals(listOf(memory.base + 2048), found)
            scanner.scanObjectGraph(unresolved, emptyList()) { _, address, _ -> found += address }
            assertEquals(1, found.size)
        }
    }

    @Test fun nativeLibraryUsesTheAbiZipEntry() {
        assertEquals("/data/app/module/base.apk!/lib/arm64-v8a/libhookit.so",
            NativeMemory.apkLibraryPath("/data/app/module/base.apk", "arm64-v8a"))
    }

    @Test fun boundedSweepsResumeAndDoNotDeclareStabilityBeforeCoverage() {
        val memory = Bytes(ByteArray(3 * 65536).also { image(512).copyInto(it, 2 * 65536) })
        val cursor = DexMemory.ScanCursor()
        val found = mutableListOf<Long>()
        repeat(3) { pass ->
            val scanner = DexMemory.Scanner(memory, {}, {}, cursor = cursor)
            scanner.resetBudget(65536)
            scanner.scanMappings(listOf(memory.region("/data/host.bin"))) { _, address, _ -> found += address }
            assertEquals(pass < 2, cursor.pending)
        }
        assertEquals(listOf(memory.base + 2 * 65536), found)
    }

    @Test fun mappingAndHeapCursorsAreIndependent() {
        val memory = Bytes(ByteArray(2 * 65536).also { image(512).copyInto(it, 65536) })
        val cursor = DexMemory.ScanCursor()
        val scanner = DexMemory.Scanner(memory, {}, {}, cursor = cursor)
        scanner.resetBudget(65536)
        scanner.scanMappings(listOf(memory.region("/data/host.bin"))) { _, _, _ -> }
        scanner.resetBudget(65536)
        scanner.scanHeap(listOf(memory.region("[heap]"))) { _, _, _ -> }
        assertEquals(memory.base + 65536, cursor.mappings)
        assertEquals(memory.base + 65536, cursor.heap)
    }

    @Test fun completedBroadSweepIsNotRepeatedOnLaterPasses() {
        val bytes = Bytes(ByteArray(4096).also { image(512).copyInto(it, 512) })
        var reads = 0
        val memory = object : MemoryReader {
            override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
                reads++
                return bytes.read(address, buffer, size)
            }
        }
        val cursor = DexMemory.ScanCursor()
        var found = 0
        repeat(3) { pass ->
            val before = reads
            DexMemory.Scanner(memory, {}, {}, cursor = cursor).scanMappings(listOf(bytes.region("/data/host.bin"))) { _, _, _ -> found++ }
            if (pass > 0) assertEquals(before, reads)
            assertFalse(cursor.pending)
        }
        assertEquals(1, found)
    }

    @Test fun malformedHeadersAndModuleImagesAreNotExported() {
        val bytes = ByteArray(4096)
        image(512).apply { this[7] = 1 }.copyInto(bytes, 512)
        image(512).apply { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(96, Int.MAX_VALUE) }.copyInto(bytes, 1024)
        image(512).copyInto(bytes, 2048)
        val memory = Bytes(bytes)
        val found = mutableListOf<Long>()
        scanner(memory).scanMappings(listOf(memory.region("/data/host.bin"))) { _, address, _ -> found += address }
        assertEquals(listOf(memory.base + 2048), found)
        scanner(memory).scanMappings(listOf(memory.region("/data/app/~~id/com.dreamfly.hookit-hash/base.apk"))) { _, _, _ -> fail("module image") }
    }

    private fun scanner(memory: MemoryReader) = DexMemory.Scanner(memory, {}, {})

    private fun image(size: Int): ByteArray = ByteArray(size).also { bytes ->
        "dex\n039\u0000".toByteArray().copyInto(bytes)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(32, size); putInt(36, 112); putInt(40, 0x12345678)
        }
    }

    private class Bytes(val bytes: ByteArray) : MemoryReader {
        val base = 0x100000L
        var largestRead = 0
        override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
            largestRead = maxOf(largestRead, size)
            if (size > 65536 || address < base || address + size > base + bytes.size) return false
            bytes.copyInto(buffer, 0, (address - base).toInt(), (address - base).toInt() + size)
            return true
        }
        fun region(path: String) = MemoryRegion(base, base + bytes.size, true, path)
    }
}
