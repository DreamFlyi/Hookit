package com.dreamfly.hookit.runtime

/** Serialize only startup preparation, never ongoing rule installation. A losing
 * lifecycle/fallback caller cannot return in the middle of another's preparation. */
internal class RuntimeStartupGate {
    private var started = false

    @Synchronized fun begin(prepare: () -> Unit): Boolean {
        if (started) return false
        started = true
        try { prepare() } catch (error: Throwable) {
            started = false
            throw error
        }
        return true
    }

    @Synchronized fun retry() { started = false }
}
