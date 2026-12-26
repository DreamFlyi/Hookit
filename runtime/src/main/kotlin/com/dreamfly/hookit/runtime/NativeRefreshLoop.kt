package com.dreamfly.hookit.runtime

import java.util.concurrent.atomic.AtomicBoolean

/** One existing worker tick; native notifications are preferred, with bounded polling otherwise. */
internal class NativeRefreshLoop(
    private val available: () -> Boolean,
    private val notifications: () -> Boolean,
    private val refresh: (forceScan: Boolean) -> Int,
    private val report: () -> Unit,
    private val onFailure: (Int) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val running = AtomicBoolean()
    private var lastReport: Long? = null
    private var lastFailure: Int? = null

    @Synchronized fun reset() { lastReport = null; lastFailure = null }

    fun tick() {
        if (!available() || !running.compareAndSet(false, true)) return
        try {
            // Recheck every tick: a late framework handshake switches to pending-only reads.
            val status = try { refresh(!notifications()) }
                catch (_: Exception) { -1 }
                catch (_: LinkageError) { -1 }
            val shouldReport = synchronized(this) {
                if (status < 0) {
                    if (lastFailure == status) false else {
                        lastFailure = status
                        runCatching { onFailure(status) }
                        true
                    }
                } else if (status > 0) {
                    lastFailure = null
                    val now = clock()
                    if (lastReport == null || now - requireNotNull(lastReport) >= 30_000) {
                        lastReport = now
                        true
                    } else false
                } else false
            }
            if (shouldReport) runCatching { report() }
        } finally { running.set(false) }
    }
}
