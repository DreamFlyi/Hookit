package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Method

/** Exercises Java ownership/error boundaries with doubles; it does not load or test native hooks. */
class NativeHardeningTest {
    private class Backend : HookBackend {
        val hooks = linkedMapOf<Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()
        var attempts = 0
        var failAt = -1
        var registrationFailure: Throwable = UnsupportedOperationException("registration")
        var failRemovals = false
        var removalAttempts = 0
        override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease = error("context required")
        override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
            if (attempts++ == failAt) throw registrationFailure
            check(hooks.put(method, interceptor) == null) { "duplicate registration" }
            return HookLease {
                removalAttempts++
                if (failRemovals) throw IllegalStateException("removal")
                check(hooks.remove(method) != null) { "duplicate removal" }
            }
        }
    }

    private val backend = Backend()
    @Before fun reset() { NativeHardening.unhookLoads() }
    @After fun cleanUp() {
        backend.failRemovals = false
        NativeHardening.unhookLoads()
    }

    @Test fun throwingFailureReportersPreserveAllSuccessfulRegistrationHandles() {
        backend.failAt = 1
        var reports = 0
        NativeHardening.hookLoads(backend) { _, _ -> reports++; error("reporter") }
        assertEquals(1, reports)
        assertEquals(1, backend.hooks.size)
        NativeHardening.unhookLoads()
        assertEquals(1, backend.removalAttempts)
        assertTrue(backend.hooks.isEmpty())
    }

    @Test fun aFatalRegistrationFailureStillLeavesPriorHandlesOwnedForTeardown() {
        backend.failAt = 1
        val expected = AssertionError("fatal registration")
        backend.registrationFailure = expected
        assertSame(expected, assertThrows(AssertionError::class.java) {
            NativeHardening.hookLoads(backend) { _, _ -> fail("fatal errors are propagated") }
        })
        assertEquals(1, backend.hooks.size)
        NativeHardening.unhookLoads()
        assertTrue(backend.hooks.isEmpty())
    }

    @Test fun aReentrantFailureReporterCanTearDownTheCompletedGroup() {
        backend.failAt = 1
        NativeHardening.hookLoads(backend) { _, _ -> NativeHardening.unhookLoads() }
        assertTrue(backend.hooks.isEmpty())
        assertEquals(1, backend.removalAttempts)
        NativeHardening.unhookLoads()
        assertEquals(1, backend.removalAttempts)
    }

    @Test fun failedRemovalsRemainOwnedAndRetryWithoutRegisteringDuplicateHooks() {
        NativeHardening.hookLoads(backend) { _, error -> throw error }
        assertEquals(2, backend.hooks.size)
        backend.failRemovals = true
        NativeHardening.unhookLoads()
        assertEquals(2, backend.hooks.size)
        NativeHardening.hookLoads(backend) { _, error -> throw error }
        assertEquals(2, backend.attempts)
        backend.failRemovals = false
        NativeHardening.unhookLoads()
        assertTrue(backend.hooks.isEmpty())
        assertEquals(4, backend.removalAttempts)
        NativeHardening.unhookLoads()
        assertEquals(4, backend.removalAttempts)
        NativeHardening.hookLoads(backend) { _, error -> throw error }
        assertEquals(4, backend.attempts)
    }

    @Test fun loadCallbacksPreserveHostValuesNullsAndExceptionsWithoutInvokingTwice() {
        NativeHardening.hookLoads(backend) { _, error -> throw error }
        assertEquals(2, backend.hooks.size)
        for (callback in backend.hooks.values) {
            val expected = Any()
            var calls = 0
            assertSame(expected, callback(null, emptyArray()) { calls++; expected })
            assertEquals(1, calls)
            assertNull(callback(null, emptyArray()) { calls++; null })
            val error = NoClassDefFoundError("host loader")
            assertSame(error, assertThrows(NoClassDefFoundError::class.java) {
                callback(null, emptyArray()) { calls++; throw error }
            })
            assertEquals(3, calls)
        }
    }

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
