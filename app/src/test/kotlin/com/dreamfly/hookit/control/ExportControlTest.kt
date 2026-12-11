package com.dreamfly.hookit.control

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class ExportControlTest {
    @Test fun cancellationMarksImmediatelyAndClosesResourcesOffCallerThread() {
        val pending = mutableListOf<() -> Unit>()
        val control = ExportControl { pending += it }
        var closed = 0
        control.onCancel { closed++ }
        control.cancel()
        control.cancel()
        assertThrows(IOException::class.java) { control.checkActive() }
        assertEquals(0, closed)
        assertEquals(1, pending.size)
        pending.single()()
        assertEquals(1, closed)
        control.onCancel { closed++ }
        assertEquals(2, closed)
    }

    @Test fun completedResourcesAreNotClosedAgainAndOneFailureDoesNotSkipOthers() {
        val control = ExportControl()
        var closed = 0
        control.onCancel { error("closed resource") }.close()
        control.onCancel { throw IOException("provider unavailable") }
        control.onCancel { closed++ }
        control.cancel()
        assertEquals(1, closed)
    }

    @Test fun cancellationDuringReadDoesNotWriteAnotherChunk() {
        val control = ExportControl()
        val source = object : ByteArrayInputStream(ByteArray(32)) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(bytes, offset, length)
                control.cancel()
                return count
            }
        }
        val output = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { DexExport.copyExact(source, output, 32, control::checkActive) }
        assertEquals(0, output.size())
    }

    @Test fun incompleteOrGrowingSourceCannotBeReportedAsSuccessfulExport() {
        for (expected in listOf(31L, 33L)) {
            assertThrows(IllegalStateException::class.java) {
                DexExport.copyExact(ByteArrayInputStream(ByteArray(32)), ByteArrayOutputStream(), expected)
            }
        }
        val bytes = ByteArray(130_000) { it.toByte() }
        val output = ByteArrayOutputStream()
        DexExport.copyExact(ByteArrayInputStream(bytes), output, bytes.size.toLong())
        assertArrayEquals(bytes, output.toByteArray())
    }
}
