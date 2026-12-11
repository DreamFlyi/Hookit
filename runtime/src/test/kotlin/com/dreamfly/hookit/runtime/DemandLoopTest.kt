package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class DemandLoopTest {
    private class Queue {
        data class Task(val delay: Long, val run: () -> Unit, var cancelled: Boolean = false)
        val tasks = mutableListOf<Task>()
        fun schedule(delay: Long, action: () -> Unit): () -> Unit {
            val task = Task(delay, action)
            tasks += task
            return { task.cancelled = true }
        }
        fun next(): Task = tasks.first { !it.cancelled }.also { tasks.remove(it) }
        fun pending() = tasks.count { !it.cancelled }
    }

    @Test fun idleStartsAndFinishesWithoutAnyScheduledWork() {
        val queue = Queue()
        var calls = 0
        val loop = DemandLoop(queue::schedule) { calls++; null }
        assertEquals(0, queue.pending())
        loop.wake()
        queue.next().run()
        assertEquals(1, calls)
        assertEquals(0, queue.pending())
    }

    @Test fun duplicateNotificationsCancelOldCallbacksAndCoalesce() {
        val queue = Queue()
        var calls = 0
        val loop = DemandLoop(queue::schedule) { calls++; null }
        loop.wake(5000)
        val stale = queue.tasks.single()
        repeat(20) { loop.wake() }
        assertEquals(1, queue.pending())
        stale.run() // Executor may have dequeued the task before cancellation.
        assertEquals(0, calls)
        queue.next().run()
        assertEquals(1, calls)
        assertEquals(0, queue.pending())
    }

    @Test fun notificationDuringWorkIsNotLostOrMultiplied() {
        val queue = Queue()
        var calls = 0
        lateinit var loop: DemandLoop
        loop = DemandLoop(queue::schedule) {
            if (++calls == 1) repeat(10) { loop.wake() }
            null
        }
        loop.wake()
        queue.next().run()
        assertEquals(1, queue.pending())
        assertEquals(0L, queue.tasks.last().delay)
        queue.next().run()
        assertEquals(2, calls)
        assertEquals(0, queue.pending())
    }

    @Test fun retriesStopAsSoonAsWorkReturnsIdle() {
        val queue = Queue()
        var calls = 0
        val loop = DemandLoop(queue::schedule) { if (++calls < 3) 1000L else null }
        loop.wake()
        queue.next().run()
        assertEquals(1000L, queue.tasks.last().delay)
        queue.next().run()
        queue.next().run()
        assertEquals(3, calls)
        assertEquals(0, queue.pending())
    }

    @Test fun exceptionDoesNotStrandConcurrentWakeOrStartAnIdleLoop() {
        val queue = Queue()
        var calls = 0
        lateinit var loop: DemandLoop
        loop = DemandLoop(queue::schedule) {
            if (++calls == 1) { loop.wake(); error("provider disconnected") }
            null
        }
        loop.wake()
        assertTrue(runCatching { queue.next().run() }.isFailure)
        queue.next().run()
        assertEquals(2, calls)
        assertEquals(0, queue.pending())
        loop.wake()
        queue.next().run()
        assertEquals(3, calls)
    }

    @Test fun closingInvalidatesQueuedCallbacksAndFutureNotifications() {
        val queue = Queue()
        var calls = 0
        val loop = DemandLoop(queue::schedule) { calls++; 10_000L }
        loop.wake()
        val stale = queue.tasks.single()
        loop.close()
        stale.run()
        loop.wake()
        assertEquals(0, calls)
        assertEquals(0, queue.pending())
    }

    @Test fun closingDuringWorkPreventsFallbackAndCoalescedWake() {
        val queue = Queue()
        lateinit var loop: DemandLoop
        loop = DemandLoop(queue::schedule) {
            loop.wake()
            loop.close()
            10_000L
        }
        loop.wake()
        queue.next().run()
        assertEquals(0, queue.pending())
    }
}
