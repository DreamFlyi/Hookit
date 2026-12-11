package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class ProcMapsViewTest {
    private fun redact(line: String) = ProcMapsView.redact(line, Hardening::tracedMapPath)

    @Test fun hiddenRowsRetainRangesAndPermissionsButNotFileIdentity() {
        assertEquals("70000000-70001000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]",
            redact("70000000-70001000 r-xp 00004000 08:01 42 /data/libhookit.so"))
        assertEquals("70001000-70002000 r--p 00000000 00:00 0",
            redact("70001000-70002000 r--p 00004000 08:01 42 /data/libhookit.so"))
        assertEquals("7f1234567000-7f1234577000 rw-s 0000000000000000 00:00 0",
            redact("7f1234567000-7f1234577000 rw-s 0000000000001000 08:01 999 /data/libdexkit.so (deleted)"))
    }

    @Test fun artSpaceNamesCollapseToANeutralHeapLabel() {
        assertEquals("30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-heap]",
            ProcMapsView.relabelHeap("30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-main space]"))
        assertEquals("30001000-30002000 rw-p 00000000 00:00 0 [anon:dalvik-heap]",
            ProcMapsView.relabelHeap("30001000-30002000 rw-p 00000000 00:00 0 [anon:dalvik-main space (new thread allocation)]"))
        val host = "30002000-30003000 rw-p 00000000 08:01 7 /data/app/host/base.apk"
        assertSame(host, ProcMapsView.relabelHeap(host))
        val plain = "30002000-30003000 rw-p 00000000 00:00 0"
        assertSame(plain, ProcMapsView.relabelHeap(plain))
        assertEquals("71000000-71001000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]",
            ProcMapsView.relabelHeap("71000000-71001000 r-xp 00000000 00:00 0"))
        assertSame("hookit: a normal document paragraph", ProcMapsView.relabelHeap("hookit: a normal document paragraph"))
    }

    @Test fun untouchedRowsPreserveOriginalBytesAndObjectIdentity() {
        for (line in listOf("10000000-10001000\tr-xp  00000000 08:01 42 /system/lib64/libc.so",
            "30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-main space]", "plain text", "")) {
            assertSame(line, redact(line))
        }
    }

    @Test fun malformedRowsAndOverflowFailOpen() {
        for (prefix in listOf("20001000-20000000 r-xp 00000000 00:00 0",
            "20000000-20000000 r-xp 00000000 00:00 0",
            "10000000000000000-20000000000000000 r-xp 0 00:00 0",
            "20000000-20001000 r-xpx 0 00:00 0",
            "20000000-20001000 r-xp +0 00:00 0",
            "20000000-20001000 r-xp 0 100000000:00 0",
            "20000000-20001000 r-xp 0 00:00 18446744073709551616")) {
            val line = "$prefix /data/libhookit.so"
            assertSame(line, redact(line))
            assertFalse(Hardening.tracedMapLine(line))
        }
        val nul = "20000000-20001000 r-xp 0 00:00 0 /data/libhookit.so\u0000"
        assertSame(nul, redact(nul))
    }

    @Test fun adjacentAndGappedMappingsKeepExactlyTheOriginalTopology() {
        val lines = listOf("10000000-10001000 r-xp 00000000 08:01 42 /host/libmain.so",
            "10001000-10002000 rw-p 00001000 08:01 43 /data/libhookit.so",
            "10004000-10005000 r--p 00000000 08:01 44 /host/data")
        val output = lines.map(::redact)
        assertEquals(lines.map { it.substringBefore(' ') }, output.map { it.substringBefore(' ') })
        assertEquals(lines.size, output.size)
        assertSame(output[1], redact(output[1]))
    }
}
