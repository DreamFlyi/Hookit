package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.SnapshotSource
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DumpRequestChannelTest {
    private class Source : SnapshotSource {
        var subscriptions = 0
        var closes = 0
        var value = "request"
        var failure = false
        var callback: (() -> Unit)? = null
        var notifyOnObserve = false
        override fun observe(onChanged: () -> Unit): AutoCloseable {
            subscriptions++
            callback = onChanged
            if (notifyOnObserve) onChanged()
            return AutoCloseable { closes++ }
        }
        override fun read(): String {
            check(subscriptions > closes) { "read before observation" }
            if (failure) throw IOException("disconnected")
            return value
        }
    }

    @Test fun failedLookupIsRetriedAndInitialReadAlreadyHasAnObserver() {
        val source = Source()
        val errors = mutableListOf<Exception>()
        var attempts = 0
        DumpRequestChannel({ if (++attempts == 1) throw IOException("not ready") else source }, {}, { errors += it }).use { channel ->
            assertNull(channel.read())
            assertEquals("request", channel.read())
            assertEquals("request", channel.read())
            assertEquals(2, attempts)
            assertEquals(1, source.subscriptions)
            assertEquals(1, errors.size)
        }
        assertEquals(1, source.closes)
    }

    @Test fun failedInitialOrLaterReadReleasesTheOldObserverBeforeReconnect() {
        for (initialFailure in listOf(true, false)) {
            val old = Source()
            val replacement = Source().apply { value = "replacement" }
            var selected = old
            var changes = 0
            val errors = mutableListOf<Exception>()
            DumpRequestChannel({ selected }, { changes++ }, { errors += it }).use { channel ->
                if (!initialFailure) assertEquals("request", channel.read())
                old.failure = true
                assertNull(channel.read())
                assertEquals(1, old.closes)
                old.callback?.invoke() // A source may have copied the callback before unregistration.
                assertEquals(0, changes)
                selected = replacement
                assertEquals("replacement", channel.read())
                assertEquals(1, replacement.subscriptions)
                assertEquals(1, errors.size)
            }
            assertEquals(1, replacement.closes)
        }
    }

    @Test fun synchronousObservationNotificationCannotInstallASecondListener() {
        val source = Source().apply { notifyOnObserve = true }
        val tasks = java.util.ArrayDeque<() -> Unit>()
        lateinit var loop: DemandLoop
        val channel = DumpRequestChannel({ source }, { loop.wake() }, { throw AssertionError(it) })
        loop = DemandLoop({ _, task -> tasks.addLast(task); {} }) { channel.read(); null }
        try {
            loop.wake()
            tasks.removeFirst().invoke()
            assertEquals(1, tasks.size)
            tasks.removeFirst().invoke()
            assertEquals(1, source.subscriptions)
            assertTrue(tasks.isEmpty())
        } finally { loop.close(); channel.close() }
    }
}
