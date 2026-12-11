package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class HookRefreshStateTest {
    @Test fun keepsRetryingMissingMethodsEvenWhenTheLoaderIdentityDoesNotChange() {
        val state = HookRefreshState()
        val loader = object : ClassLoader() {}
        val loaders = listOf(loader)
        assertTrue(state.needsRefresh(loaders))
        repeat(5) {
            state.record(loaders, unresolved = true)
            assertTrue(state.needsRefresh(loaders))
        }
        // An unpacker can add a new Dex to an existing loader after startup retries finish.
        state.record(loaders, unresolved = false)
        assertFalse(state.needsRefresh(loaders))
    }

    @Test fun newLoadersTriggerRefreshWithoutCallingHostEqualsHashCodeOrLoadClass() {
        class HostileLoader : ClassLoader() {
            override fun equals(other: Any?): Boolean = error("host equals must not run")
            override fun hashCode(): Int = error("host hashCode must not run")
            override fun loadClass(name: String): Class<*> = error("discovery must not load a class")
        }
        val first = HostileLoader()
        val next = HostileLoader()
        val state = HookRefreshState()
        state.record(listOf(first), unresolved = false)
        assertFalse(state.needsRefresh(listOf(first)))
        assertTrue(state.needsRefresh(listOf(first, next)))
        state.record(listOf(first, next), unresolved = false)
        assertFalse(state.needsRefresh(listOf(next, first, next)))
    }
}
