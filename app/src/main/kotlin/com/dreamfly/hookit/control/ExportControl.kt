package com.dreamfly.hookit.control

import java.io.IOException

/** Cancels provider opens and active streams even when blocking I/O ignores thread interruption. */
internal class ExportControl(private val cancelledMessage: String = "DEX 导出已取消",
    private val dispatch: (() -> Unit) -> Unit = { it() }) {
    private val callbacks = LinkedHashMap<Any, () -> Unit>()
    @Volatile private var cancelled = false

    fun checkActive() {
        if (cancelled || Thread.currentThread().isInterrupted) throw IOException(cancelledMessage)
    }

    fun onCancel(action: () -> Unit): AutoCloseable {
        val key = Any()
        val runNow = synchronized(this) {
            if (cancelled) true else { callbacks[key] = action; false }
        }
        if (runNow) runCatching(action)
        return AutoCloseable { synchronized(this) { callbacks.remove(key) }; Unit }
    }

    fun cancel() {
        val actions = synchronized(this) {
            if (cancelled) return
            cancelled = true
            callbacks.values.toList().also { callbacks.clear() }
        }
        // Provider cancellation may itself block; each resource gets an independent close task.
        actions.forEach { action -> dispatch { runCatching(action) } }
    }
}
