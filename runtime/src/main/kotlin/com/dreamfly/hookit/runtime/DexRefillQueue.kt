package com.dreamfly.hookit.runtime

/** Finite session candidate queue: explicit owners first, then newly discovered classes. */
internal class DexRefillQueue<T> {
    private val known = HashSet<T>()
    private val pending = java.util.ArrayDeque<T>()

    @Synchronized fun offer(names: List<T>) {
        for (name in names) {
            if (known.size >= 65536) break
            if (known.add(name)) pending.addLast(name)
        }
    }

    @Synchronized fun poll(): T? = pending.pollFirst()
    @Synchronized fun hasPending(): Boolean = pending.isNotEmpty()
}
