package com.dreamfly.hookit.runtime

/** Limit Binder/UI progress updates without delaying cancellation checks or final results. */
internal class DumpProgressThrottle(private val intervalMs: Long = 150) {
    private var lastAt: Long? = null
    fun allow(now: Long, done: Int, total: Int): Boolean {
        val previous = lastAt
        if (previous != null && now >= previous && now - previous < intervalMs && !(total > 0 && done >= total)) return false
        lastAt = now
        return true
    }
}
