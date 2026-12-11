package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.SnapshotSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuntimeConfigWatchTest {
    @Test
    fun observesChangesWhenTheProcessStartsWithoutAProfile() {
        val listeners = mutableListOf<() -> Unit>()
        var value: String? = null
        val source = object : SnapshotSource {
            override fun read() = value
            override fun observe(onChanged: () -> Unit): AutoCloseable {
                listeners += onChanged
                return AutoCloseable { listeners -= onChanged }
            }
        }
        var changes = 0
        val watch = RuntimeConfigWatch(source) { changes++ }

        assertNull(watch.start())
        value = "profile"
        listeners.toList().forEach { it() }

        assertEquals(1, changes)
        watch.close()
        assertEquals(0, listeners.size)
    }
    @Test fun notificationDuringInitialReadIsObserved() {
        var listener: (() -> Unit)? = null
        var changes = 0
        val source = object : SnapshotSource {
            override fun observe(onChanged: () -> Unit): AutoCloseable {
                listener = onChanged
                return AutoCloseable { listener = null }
            }
            override fun read(): String {
                listener!!()
                return "new request"
            }
        }
        val watch = RuntimeConfigWatch(source) { changes++ }
        assertEquals("new request", watch.start())
        assertEquals(1, changes)
        watch.close()
        assertNull(listener)
    }

    @Test fun initialReadFailureUnregistersObserver() {
        var listeners = 0
        val source = object : SnapshotSource {
            override fun observe(onChanged: () -> Unit): AutoCloseable {
                listeners++
                return AutoCloseable { listeners-- }
            }
            override fun read(): String = error("disconnected")
        }
        val watch = RuntimeConfigWatch(source) {}
        org.junit.Assert.assertTrue(runCatching { watch.start() }.isFailure)
        assertEquals(0, listeners)
        watch.close()
        assertEquals(0, listeners)
    }

    @Test fun aTemporaryInitialReadFailureCanRetryWithoutDuplicatingObservers() {
        val listeners = mutableListOf<() -> Unit>()
        var reads = 0
        var changes = 0
        val source = object : SnapshotSource {
            override fun observe(onChanged: () -> Unit): AutoCloseable {
                listeners += onChanged
                return AutoCloseable { listeners -= onChanged }
            }
            override fun read(): String {
                if (++reads < 3) error("temporary disconnect")
                return "profile"
            }
        }
        val watch = RuntimeConfigWatch(source) { changes++ }
        repeat(2) {
            org.junit.Assert.assertTrue(runCatching { watch.start() }.isFailure)
            assertEquals(0, listeners.size)
        }
        assertEquals("profile", watch.start())
        assertEquals(1, listeners.size)
        listeners.single()()
        assertEquals(1, changes)
        watch.close()
        assertEquals(0, listeners.size)
    }

    @Test fun aFailedObservationCannotApplyQueuedWorkOrNotifyAfterRetry() {
        val listeners = mutableListOf<() -> Unit>()
        val capturedListeners = mutableListOf<() -> Unit>()
        val queued = mutableListOf<() -> Unit>()
        var value = "old profile"
        var reads = 0
        val source = object : SnapshotSource {
            override fun observe(onChanged: () -> Unit): AutoCloseable {
                listeners += onChanged
                capturedListeners += onChanged
                return AutoCloseable { listeners -= onChanged }
            }
            override fun read(): String {
                if (++reads == 1) {
                    listeners.single()()
                    error("temporary disconnect")
                }
                return value
            }
        }
        var applied: String? = null
        var invalidations = 0
        val watch = RuntimeConfigWatch(source) { isActive ->
            invalidations++
            queued += { if (isActive()) applied = source.read() }
        }

        org.junit.Assert.assertTrue(runCatching { watch.start() }.isFailure)
        assertEquals(0, listeners.size)
        assertEquals(1, queued.size)
        assertEquals(1, invalidations)

        value = "new profile"
        applied = watch.start()
        assertEquals("new profile", applied)
        assertEquals(1, listeners.size)

        // A copied source callback and a previously queued reconcile both belong to the failed
        // observation, including when this watch object is reused for its next start.
        capturedListeners.first()()
        assertEquals(1, invalidations)
        queued.removeAt(0)()
        assertEquals(2, reads)
        assertEquals("new profile", applied)

        value = "latest profile"
        listeners.single()()
        queued.removeAt(0)()
        assertEquals("latest profile", applied)
        assertEquals(2, invalidations)

        watch.close()
        capturedListeners.last()()
        assertEquals(0, listeners.size)
        assertEquals(0, queued.size)
        assertEquals(2, invalidations)
    }
}
