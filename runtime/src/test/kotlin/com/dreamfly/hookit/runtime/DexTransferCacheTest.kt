package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class DexTransferCacheTest {
    @Test fun contentChangeAwayFromHeaderAndSamplesIsNotDeduplicated() {
        val bytes = ByteArray(200000)
        val memory = reader(bytes)
        val cache = DexTransferCache(2)
        val buffer = ByteArray(65536)
        val first = cache.digest(memory, 0, bytes.size, buffer) {}!!
        cache.remember(first)
        assertTrue(cache.contains(cache.digest(memory, 0, bytes.size, buffer) {}!!))
        bytes[87321] = 1 // Neither a header checksum nor a middle/tail sample changes.
        assertFalse(cache.contains(cache.digest(memory, 0, bytes.size, buffer) {}!!))
    }

    @Test fun unreadableAndUnacknowledgedImagesAreNeverCached() {
        val cache = DexTransferCache(2)
        val memory = object : MemoryReader {
            override fun read(address: Long, buffer: ByteArray, size: Int) = address == 0L
        }
        assertNull(cache.digest(memory, 0, 100, ByteArray(50)) {})
        val hash = cache.digest(reader(ByteArray(100)), 0, 100, ByteArray(50)) {}!!
        assertFalse(cache.contains(hash))
    }

    @Test fun cacheEvictionBoundsSessionMemory() {
        val cache = DexTransferCache(2)
        cache.remember("a"); cache.remember("b"); cache.remember("b"); cache.remember("c")
        assertFalse(cache.contains("a"))
        assertTrue(cache.contains("b")); assertTrue(cache.contains("c"))
    }

    @Test fun hashingChecksCancellationBetweenChunks() {
        var calls = 0
        try {
            DexTransferCache(2).digest(reader(ByteArray(200000)), 0, 200000, ByteArray(65536)) {
                if (++calls == 2) throw InterruptedException()
            }
            fail("must propagate cancellation")
        } catch (_: InterruptedException) { assertEquals(2, calls) }
    }

    @Test fun checksumChangesDoNotRetransferTheSameDex() {
        val bytes = ByteArray(4096)
        val cache = DexTransferCache(2)
        val buffer = ByteArray(13) // Checksum fields span several reads.
        val first = cache.digest(reader(bytes), 0, bytes.size, buffer) {}!!
        bytes.fill(42, 8, 32)
        assertEquals(first, cache.digest(reader(bytes), 0, bytes.size, buffer) {})
        bytes[40] = 1
        assertNotEquals(first, cache.digest(reader(bytes), 0, bytes.size, buffer) {})
    }

    private fun reader(bytes: ByteArray) = object : MemoryReader {
        override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
            bytes.copyInto(buffer, 0, address.toInt(), address.toInt() + size)
            return true
        }
    }
}
