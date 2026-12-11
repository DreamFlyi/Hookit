package com.dreamfly.hookit.runtime

/** A single validation read; following reads retain the editor's complete original value. */
internal class ClipboardSaveReadScope<T : Any, V : Any> {
    private class Read<T, V>(val target: T, val preview: V, var consumed: Boolean = false)
    private val current = ThreadLocal<Read<T, V>>()

    fun replacement(target: T): V? {
        val read = current.get() ?: return null
        if (read.target !== target || read.consumed) return null
        read.consumed = true
        return read.preview
    }

    fun <R> within(target: T, preview: V, block: () -> R): R {
        val previous = current.get()
        current.set(Read(target, preview))
        return try { block() } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }
}

internal object ClipboardSavePreview {
    fun create(text: String, limit: Int): String? =
        if (text.length <= 7000 || text.length > limit || text.isBlank()) null
        else text.trim().take(7000)
}
