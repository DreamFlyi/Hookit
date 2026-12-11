package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.SnapshotSource

/** Registers the configuration observer before reading the first value. */
internal class RuntimeConfigWatch(
    private val source: SnapshotSource,
    private val onChanged: (isActive: () -> Boolean) -> Unit,
) : AutoCloseable {
    private class Observation {
        @Volatile var active = true
        var subscription: AutoCloseable? = null
    }

    private var observation: Observation? = null

    fun start(): String? {
        val current = synchronized(this) {
            check(observation == null) { "configuration watch already started" }
            Observation().also { observation = it }
        }
        return try {
            val subscription = source.observe {
                synchronized(this) {
                    // A source can already have copied its callback before it is unregistered.
                    if (current.active) onChanged { current.active }
                }
            }
            val retained = synchronized(this) {
                if (current.active) {
                    current.subscription = subscription
                    true
                } else false
            }
            if (!retained) subscription.close()
            source.read()
        } catch (error: Throwable) {
            // A failed initial read must not leave an unreachable listener registered.
            runCatching { close(current) }
            throw error
        }
    }

    override fun close() {
        val current = synchronized(this) { observation } ?: return
        close(current)
    }

    private fun close(current: Observation) {
        val subscription = synchronized(this) {
            current.active = false
            if (observation === current) observation = null
            current.subscription.also { current.subscription = null }
        }
        subscription?.close()
    }
}
