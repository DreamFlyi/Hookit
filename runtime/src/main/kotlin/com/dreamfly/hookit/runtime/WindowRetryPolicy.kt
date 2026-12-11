package com.dreamfly.hookit.runtime

/** Bounded window-discovery retries. Visible windows are refreshed only by state/lifecycle events. */
internal object WindowRetryPolicy {
    fun delay(attempt: Int, showing: Boolean): Long? {
        if (showing || attempt !in 0..7) return null
        return minOf(400L shl attempt, 5_000L)
    }
}
