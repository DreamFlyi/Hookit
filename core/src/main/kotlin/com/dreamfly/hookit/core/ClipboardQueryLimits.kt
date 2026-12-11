package com.dreamfly.hookit.core

/** SQL LIMIT changes are confined to a clipboard query and restored across nesting and exceptions. */
class ClipboardQueryLimits {
    private val configuredCount = ThreadLocal<Int>()

    fun <T> within(count: Int, query: () -> T): T {
        require(count in 300..10000)
        val previous = configuredCount.get()
        configuredCount.set(count)
        try { return query() }
        finally { if (previous == null) configuredCount.remove() else configuredCount.set(previous) }
    }

    fun adjust(hostLimit: Int): Int {
        val count = configuredCount.get() ?: return hostLimit
        // Q1 first loads sticky rows, then asks for 300 - sticky.size ordinary rows.
        // Preserve that subtraction when replacing the original 300-row budget.
        return (hostLimit.toLong() + count - 300L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}
