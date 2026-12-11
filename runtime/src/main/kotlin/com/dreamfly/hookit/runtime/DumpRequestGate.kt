package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.DumpRequestSignal

/** Duplicate notifications coalesce into spaced claims for the lifetime of one request. */
internal class DumpRequestGate {
    private val maxAttempts = 120
    private var token: String? = null
    private var attempts = 0
    private var eligibleAt = 0L
    fun delay(signal: DumpRequestSignal, now: Long, secondary: Boolean): Long? {
        if (token != signal.token) {
            token = signal.token
            attempts = 0
            eligibleAt = now + if (secondary) 5_000 else 0
        }
        if (attempts >= maxAttempts) return null
        return (eligibleAt - now).coerceAtLeast(0)
    }
    fun attempted(now: Long) { attempts++; eligibleAt = now + 1_000 }
    fun accepted() { attempts = maxAttempts }
}
