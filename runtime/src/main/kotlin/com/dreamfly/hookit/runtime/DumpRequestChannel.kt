package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.SnapshotSource

/** Scheduler-owned request channel. Failed connections are retried without retaining listeners. */
internal class DumpRequestChannel(
    private val sourceProvider: () -> SnapshotSource?,
    private val onChanged: () -> Unit,
    private val onFailure: (Exception) -> Unit,
) : AutoCloseable {
    private var source: SnapshotSource? = null
    private var observation: RuntimeConfigWatch? = null

    fun read(): String? = try {
        val current = source
        if (current != null) current.read() else {
            val candidate = sourceProvider()
            if (candidate == null) null else {
                val watch = RuntimeConfigWatch(candidate) { onChanged() }
                val initial = watch.start()
                source = candidate
                observation = watch
                initial
            }
        }
    } catch (error: Exception) {
        try { close() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
        onFailure(error)
        null
    }

    override fun close() {
        val previous = observation
        observation = null
        source = null
        previous?.close()
    }
}
