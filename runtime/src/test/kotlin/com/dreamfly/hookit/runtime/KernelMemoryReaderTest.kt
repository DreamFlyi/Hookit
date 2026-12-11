package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class KernelMemoryReaderTest {
    @Test fun deniedVmReadSwitchesOnceAndOwnsOneProcDescriptor() {
        val access = Access(vmResult = -13)
        val reader = KernelMemoryReader(true, access)
        repeat(3) { assertTrue(reader.read(0x10000, ByteArray(16), 16)) }
        assertEquals(1, access.vmCalls)
        assertEquals(1, access.opens)
        assertEquals(3, access.procCalls)
        reader.close(); reader.close()
        assertEquals(listOf(42), access.closed)
        assertThrows(IllegalStateException::class.java) { reader.read(0x10000, ByteArray(16), 16) }
    }

    @Test fun stalePointersAndPartialCopiesDoNotOpenProcMemory() {
        for (result in listOf(-14, -22, 8)) {
            val access = Access(vmResult = result)
            KernelMemoryReader(true, access).use { reader ->
                assertFalse(reader.read(0x10000, ByteArray(16), 16))
            }
            assertEquals(0, access.opens)
            assertTrue(access.closed.isEmpty())
        }
    }

    @Test fun minimalProcNeverOpensTheFallback() {
        val access = Access(vmResult = -1)
        KernelMemoryReader(false, access).use { reader ->
            assertThrows(DexMemoryAccessDenied::class.java) { reader.read(0x10000, ByteArray(16), 16) }
        }
        assertEquals(0, access.opens)
    }

    @Test fun procPermissionErrorsRemainEligibleForExternalRootButFdExhaustionDoesNot() {
        val denied = Access(vmResult = -38, openResult = -13)
        KernelMemoryReader(true, denied).use { reader ->
            assertThrows(DexMemoryAccessDenied::class.java) { reader.read(0x10000, ByteArray(16), 16) }
        }
        val exhausted = Access(vmResult = -13, openResult = -24)
        KernelMemoryReader(true, exhausted).use { reader ->
            val error = assertThrows(IOException::class.java) { reader.read(0x10000, ByteArray(16), 16) }
            assertFalse(error is DexMemoryAccessDenied)
        }
        assertTrue(denied.closed.isEmpty())
        assertTrue(exhausted.closed.isEmpty())
    }

    @Test fun procReadFaultSkipsOnlyThatCandidateAndFdClosesAfterFailure() {
        val access = Access(vmResult = -13, procResult = -14)
        KernelMemoryReader(true, access).use { reader ->
            assertFalse(reader.read(0x10000, ByteArray(16), 16))
            access.procResult = -1
            assertThrows(DexMemoryAccessDenied::class.java) { reader.read(0x20000, ByteArray(16), 16) }
        }
        assertEquals(1, access.vmCalls)
        assertEquals(listOf(42), access.closed)
    }

    @Test fun transportFailuresAreNotReportedAsStaleCandidates() {
        for (result in listOf(-12 /* ENOMEM */, -9 /* EBADF */)) {
            val direct = Access(vmResult = result)
            KernelMemoryReader(true, direct).use { reader ->
                val error = assertThrows(IOException::class.java) { reader.read(0x10000, ByteArray(16), 16) }
                assertTrue(error.message!!.contains("errno=${-result}"))
                assertFalse(error is DexMemoryAccessDenied)
            }
            assertEquals(0, direct.opens)

            val fallback = Access(vmResult = -13, procResult = result)
            KernelMemoryReader(true, fallback).use { reader ->
                assertThrows(IOException::class.java) { reader.read(0x10000, ByteArray(16), 16) }
            }
            assertEquals(listOf(42), fallback.closed)
        }
    }

    @Test fun unmappedProcMemoryRemainsASkippableCandidate() {
        val access = Access(vmResult = -13, procResult = -5)
        KernelMemoryReader(true, access).use { reader ->
            assertFalse(reader.read(0x10000, ByteArray(16), 16))
            access.procResult = 16
            assertTrue(reader.read(0x20000, ByteArray(16), 16))
        }
        assertEquals(listOf(42), access.closed)
    }

    private class Access(val vmResult: Int, val openResult: Int = 42, var procResult: Int = 16) : KernelMemoryAccess {
        var vmCalls = 0
        var opens = 0
        var procCalls = 0
        val closed = mutableListOf<Int>()
        override fun copy(address: Long, output: ByteArray, size: Int): Int { vmCalls++; return vmResult }
        override fun openProc(): Int { opens++; return openResult }
        override fun copyProc(fd: Int, address: Long, output: ByteArray, size: Int): Int {
            assertEquals(42, fd); procCalls++; return procResult
        }
        override fun closeProc(fd: Int) { closed += fd }
    }
}
