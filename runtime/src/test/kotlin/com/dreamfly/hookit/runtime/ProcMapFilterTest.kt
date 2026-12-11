package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class ProcMapFilterTest {
    @Test fun readerBookkeepingDoesNotInvokeHostEqualityMethods() {
        val reader = object {
            override fun hashCode(): Int = error("host hashCode")
            override fun equals(other: Any?): Boolean = error("host equals")
        }
        assertFalse(ProcMapFilter.shouldFilter(null))
        repeat(3) { assertFalse(ProcMapFilter.shouldFilter(reader)) }
    }

    @Test fun cacheUsesIdentityInsteadOfReaderEquality() {
        class EqualReader {
            override fun hashCode(): Int = error("must not call hashCode")
            override fun equals(other: Any?) = other is EqualReader
        }
        val cache = ProcMapFilter.ReaderCache()
        val first = EqualReader()
        val second = EqualReader()
        cache[first] = true
        assertEquals(true, cache[first])
        assertNull(cache[second])
        cache[second] = false
        assertEquals(false, cache[second])
        cache[first]?.let { assertTrue(it) }
    }

    @Test fun boundedCacheEvictionNeverAliasesReaderDecisions() {
        val cache = ProcMapFilter.ReaderCache()
        val readers = List(4096) { Any() }
        readers.forEachIndexed { index, reader -> cache[reader] = index % 2 == 0 }
        var retained = 0
        readers.forEachIndexed { index, reader ->
            cache[reader]?.let { result ->
                assertEquals(index % 2 == 0, result)
                retained++
            }
        }
        assertTrue(retained in 1..512)
    }

    @Test fun concurrentReaderDecisionsRemainAssociatedWithTheirOwnObjects() {
        val cache = ProcMapFilter.ReaderCache()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        val start = java.util.concurrent.CountDownLatch(1)
        try {
            val jobs = (0 until 8).map { worker ->
                pool.submit {
                    val readers = List(64) { Any() }
                    start.await()
                    repeat(4096) { turn ->
                        val reader = readers[turn % readers.size]
                        val expected = (worker + turn) % 2 == 0
                        cache[reader] = expected
                        cache[reader]?.let { assertEquals(expected, it) }
                    }
                }
            }
            start.countDown()
            jobs.forEach { it.get(15, java.util.concurrent.TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
    }

}
