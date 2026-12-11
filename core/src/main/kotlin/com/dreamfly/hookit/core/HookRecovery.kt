package com.dreamfly.hookit.core

/** An adapter may fail before or after proceeding. Never repeat a host side effect. */
object HookRecovery {
    fun invoke(original: () -> Any?, failed: () -> Unit, adapt: (() -> Any?) -> Any?): Any? {
        var called = false
        var result: Any? = null
        var hostFailure: Throwable? = null
        val once: () -> Any? = {
            if (!called) {
                called = true
                try { result = original() } catch (t: Throwable) { hostFailure = t }
            }
            hostFailure?.let { throw it }
            result
        }
        fun recover(error: Throwable): Any? {
            if (hostFailure !== error) runCatching(failed)
            return once()
        }
        return try { adapt(once) }
        catch (e: Exception) { recover(e) }
        catch (e: LinkageError) { recover(e) }
    }
}
