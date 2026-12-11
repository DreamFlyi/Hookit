package com.dreamfly.hookit.runtime

/** Schedules nothing while idle. A wake during work is coalesced into one follow-up, never lost. */
internal class DemandLoop(
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val work: () -> Long?,
) : AutoCloseable {
    private var cancel: (() -> Unit)? = null
    private var generation = 0L
    private var running = false
    private var wakePending = false
    private var closed = false

    @Synchronized fun wake(delayMs: Long = 0) {
        if (closed) return
        if (running) { wakePending = true; return }
        cancel?.invoke()
        enqueue(delayMs)
    }

    private fun enqueue(delayMs: Long) {
        val id = ++generation
        cancel = schedule(delayMs) { tick(id) }
    }

    private fun tick(id: Long) {
        synchronized(this) {
            if (closed || id != generation) return
            cancel = null
            running = true
        }
        var next: Long? = null
        try { next = work() }
        finally {
            synchronized(this) {
                running = false
                if (closed) wakePending = false
                else if (wakePending) { wakePending = false; enqueue(0) }
                else next?.let(::enqueue)
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        generation++
        wakePending = false
        cancel?.invoke()
        cancel = null
    }
}
