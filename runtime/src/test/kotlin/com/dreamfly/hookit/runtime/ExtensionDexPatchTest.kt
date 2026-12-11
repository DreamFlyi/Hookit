package com.dreamfly.hookit.runtime

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class ExtensionDexPatchTest {
    @Test fun knownSizeCopiesExactlyAndRejectsTruncationOrGrowth() {
        val bytes = ByteArray(1024) { it.toByte() }
        assertArrayEquals(bytes, ExtensionDexPatch.readBytes(ByteArrayInputStream(bytes), 2048, bytes.size))
        assertThrows(IOException::class.java) {
            ExtensionDexPatch.readBytes(ByteArrayInputStream(bytes), 2048, bytes.size + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExtensionDexPatch.readBytes(ByteArrayInputStream(bytes), 2048, bytes.size - 1)
        }
    }

    @Test fun providerSizeIsBoundedBeforeWritingPastTheRemainingBudget() {
        val bytes = ByteArray(16384)
        assertArrayEquals(bytes, ExtensionDexPatch.readBytes(ByteArrayInputStream(bytes), bytes.size))
        assertThrows(IllegalArgumentException::class.java) {
            ExtensionDexPatch.readBytes(ByteArrayInputStream(bytes), bytes.size - 1)
        }
    }

    @Test fun brokenStreamsCannotSpinAndCancellationStopsBeforeReading() {
        val stalled = object : InputStream() {
            override fun read(): Int = error("unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertThrows(IOException::class.java) { ExtensionDexPatch.readBytes(stalled, 1024) }
        assertThrows(IOException::class.java) { ExtensionDexPatch.readBytes(stalled, 1024, 112) }
        assertThrows(IllegalStateException::class.java) {
            ExtensionDexPatch.readBytes(stalled, 1024, allowed = { false })
        }
    }
}
