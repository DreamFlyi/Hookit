package com.dreamfly.hookit.core

/** A wake-up hint, never an authorization. The provider still checks UID, token and its own deadline. */
data class DumpRequestSignal(val token: String, val expiresAt: Long) {
    fun encode(): String = "$token:$expiresAt"

    companion object {
        private val TOKEN = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        fun decode(value: String?, now: Long): DumpRequestSignal? {
            if (value == null || value.length > 64) return null
            val fields = value.split(':')
            if (fields.size != 2 || !TOKEN.matches(fields[0])) return null
            val expires = fields[1].toLongOrNull() ?: return null
            // Wall time makes signals from before a reboot expire too; provider uses monotonic time.
            if (now < 0 || expires <= now || expires - now > 10 * 60_000L) return null
            return DumpRequestSignal(fields[0], expires)
        }
    }
}
