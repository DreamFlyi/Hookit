package com.dreamfly.hookit.runtime

import java.lang.ref.WeakReference

/** Poll unresolved rules and newly discovered loaders without intercepting class loading. */
internal class HookRefreshState {
    // The discovery registry is weak as well. A strong history here otherwise pins a discarded
    // plugin/shell loader and every class it defined for the lifetime of the host process.
    private val seen = mutableListOf<WeakReference<ClassLoader>>()
    private var unresolved = false
    @Synchronized fun needsRefresh(loaders: List<ClassLoader>): Boolean =
        unresolved || loaders.any { loader -> seen.none { it.get() === loader } }

    @Synchronized fun record(loaders: List<ClassLoader>, unresolved: Boolean) {
        seen.removeAll { it.get() == null }
        loaders.forEach { loader -> if (seen.none { it.get() === loader }) seen += WeakReference(loader) }
        this.unresolved = unresolved
    }

    @Synchronized fun reset() {
        seen.clear()
        unresolved = false
    }
}
