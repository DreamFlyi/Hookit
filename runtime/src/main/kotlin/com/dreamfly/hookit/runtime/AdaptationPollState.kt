package com.dreamfly.hookit.runtime

import java.util.concurrent.atomic.AtomicLong

/** A terminal response may retire only the request it read, not a concurrent retry from the UI. */
internal class AdaptationPollState {
    private val requested = AtomicLong()
    @Volatile private var completed = 0L

    fun request() { requested.incrementAndGet() }
    fun pending(): Long? = requested.get().takeIf { it > completed }
    // Called by the single polling worker, never by the UI action executor.
    fun complete(generation: Long) { completed = maxOf(completed, generation) }
}
