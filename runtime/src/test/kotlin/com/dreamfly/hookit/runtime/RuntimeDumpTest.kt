package com.dreamfly.hookit.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RuntimeDumpTest {
    @Test fun memoryCookiesRejectNonArrayBookkeepingFieldsAndBoundThePointerCount() {
        for (value in listOf(null, 17, 0x20000L, arrayOf(0L, 0x20000L), intArrayOf(0, 0x20000),
            longArrayOf(), longArrayOf(0), longArrayOf(0, 0), longArrayOf(0, 17), longArrayOf(0, -1))) {
            assertTrue(ArtDexCookie.pointers(value).isEmpty())
        }
        val cookie = longArrayOf(0, 0x20000, 0x30000)
        assertArrayEquals(longArrayOf(0x20000, 0x30000), ArtDexCookie.pointers(cookie))
        val many = LongArray(ArtDexCookie.MAX_POINTERS + 2) { 0x20000L + it * 4 }
        org.junit.Assert.assertEquals(ArtDexCookie.MAX_POINTERS, ArtDexCookie.pointers(many).size)
    }

    @Test fun memoryProbesSkipOatSlotAndSalvageOnlyValidDexSlots() {
        assertArrayEquals(longArrayOf(0x20000, 0x30000), ArtDexCookie.pointers(
            longArrayOf(0x10000, 0, 0x20000, -1), longArrayOf(0, 0x30000, 0x20000), 17))
    }

    @Test fun taggedPointersAreNormalizedOnlyForMemoryReads() {
        val tagged = 0xab00_0000_0002_0000UL.toLong()
        val cookie = longArrayOf(0, tagged)
        org.junit.Assert.assertEquals(tagged, cookie[1])
        assertArrayEquals(longArrayOf(0x20000), ArtDexCookie.pointers(cookie))
    }

    @Test fun primaryCookieDoesNotMergeStaleInternalDexFiles() {
        assertArrayEquals(longArrayOf(0x20000), ArtDexCookie.dexFiles(
            longArrayOf(0, 0x20000), longArrayOf(0, 0x30000)))
        assertArrayEquals(longArrayOf(0x30000), ArtDexCookie.dexFiles(
            longArrayOf(0), longArrayOf(0, 0x30000)))
        assertTrue(ArtDexCookie.dexFiles(null, 0x30000L).isEmpty())
    }

    @Test fun refillResumesWithoutRepeatingSmallTablesOrSkippingUnprocessedClasses() {
        val queue = DexRefillQueue<String>()
        queue.offer(listOf("a.A", "b.B", "c.C"))
        org.junit.Assert.assertEquals("a.A", queue.poll())
        queue.offer(listOf("a.A", "b.B", "c.C", "d.D"))
        assertTrue(queue.hasPending())
        org.junit.Assert.assertEquals(listOf("b.B", "c.C", "d.D"), List(3) { queue.poll() })
        assertNull(queue.poll())
        assertFalse(queue.hasPending())
    }

    @Test fun classCandidatesUseLoaderIdentityEvenWhenLoadersOverrideEquality() {
        fun loader() = object : ClassLoader(javaClass.classLoader) {
            override fun equals(other: Any?) = other is ClassLoader
            override fun hashCode() = 0
        }
        val first = loader()
        val second = loader()
        val queue = DexRefillQueue<DexDiscovery.Target>()
        queue.offer(listOf(DexDiscovery.Target("host.Target", first), DexDiscovery.Target("host.Target", second),
            DexDiscovery.Target("host.Target", first)))
        assertSame(first, queue.poll()?.loader)
        assertSame(second, queue.poll()?.loader)
        assertNull(queue.poll())
    }

    @Test fun permissionErrnoInCauseChainEntersRootFallback() {
        val errno = IOException("open failed: EACCES (Permission denied)")
        assertTrue(isMemoryPermissionDenied(IOException("read failed", errno)))
        assertTrue(isMemoryPermissionDenied(SecurityException("Operation not permitted")))
    }

    @Test fun ordinaryMemoryIoErrorsRemainRetryableFailures() {
        assertFalse(isMemoryPermissionDenied(IOException("Input/output error")))
        assertFalse(isMemoryPermissionDenied(IOException("short read")))
    }
}
