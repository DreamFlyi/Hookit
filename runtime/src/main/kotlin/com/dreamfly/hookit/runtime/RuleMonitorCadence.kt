package com.dreamfly.hookit.runtime

/** Stable or unresolved rules back off; actual installation progress restarts the short interval. */
internal class RuleMonitorCadence {
    private var delay = 5_000L
    fun reset() { delay = 5_000 }
    fun next(progress: Boolean): Long {
        if (progress) reset()
        val result = delay
        delay = (delay * 2).coerceAtMost(30_000)
        return result
    }
}
