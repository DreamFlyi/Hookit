package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

/** Exercises Java ownership/error boundaries with doubles; it does not load or test native hooks. */
class NativeHardeningTest {
    @Test fun nestedBypassScopesRestoreTheirOwnPriorState() {
        var current = false
        fun set(next: Boolean): Boolean = current.also { current = next }
        val result = NativeHardening.withBypass(::set) {
            assertTrue(current)
            NativeHardening.withBypass(::set) { assertTrue(current) }
            assertTrue(current)
            "result"
        }
        assertEquals("result", result)
        assertFalse(current)
    }

    @Test fun cleanupFailureIsSuppressedOntoTheUnchangedCaptureFailure() {
        val primary = IllegalArgumentException("capture")
        val cleanup = UnsatisfiedLinkError("cleanup")
        var writes = 0
        val actual = assertThrows(IllegalArgumentException::class.java) {
            NativeHardening.withBypass<Unit>({ if (++writes == 2) throw cleanup; false }) { throw primary }
        }
        assertSame(primary, actual)
        assertArrayEquals(arrayOf<Throwable>(cleanup), actual.suppressed)
        assertEquals(2, writes)
    }

    @Test fun cleanupFailureAfterSuccessIsVisibleAndDoesNotRepeatTheCapture() {
        val expected = UnsatisfiedLinkError("cleanup")
        var writes = 0
        var calls = 0
        assertSame(expected, assertThrows(UnsatisfiedLinkError::class.java) {
            NativeHardening.withBypass({ if (++writes == 2) throw expected; false }) { calls++; "done" }
        })
        assertEquals(1, calls)
    }

    @Test fun aCleanupThrowingTheSameCaptureThrowableDoesNotTriggerSelfSuppression() {
        val expected = IllegalStateException("same throwable")
        var writes = 0
        assertSame(expected, assertThrows(IllegalStateException::class.java) {
            NativeHardening.withBypass<Unit>({ if (++writes == 2) throw expected; false }) { throw expected }
        })
        assertTrue(expected.suppressed.isEmpty())
    }

    @Test fun entryFailureDoesNotRunTheCaptureOrAttemptAnInvalidRestore() {
        val expected = UnsatisfiedLinkError("entry")
        var writes = 0
        var calls = 0
        assertSame(expected, assertThrows(UnsatisfiedLinkError::class.java) {
            NativeHardening.withBypass({ writes++; throw expected }) { calls++ }
        })
        assertEquals(1, writes)
        assertEquals(0, calls)
    }
}
