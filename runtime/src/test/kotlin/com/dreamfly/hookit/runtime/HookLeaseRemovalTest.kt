package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HookLease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HookLeaseRemovalTest {
    @Test fun failedHandleIsRetriedWithoutRemovingSuccessfulHandlesTwice() {
        val calls = mutableListOf<String>()
        var reject = true
        val refused = HookLease {
            calls += "busy"
            check(!reject)
        }
        val handles = mutableListOf(HookLease { calls += "first" }, refused, HookLease { calls += "last" })

        removeDisabledHooks(handles)
        assertEquals(listOf("first", "busy", "last"), calls)
        assertEquals(listOf(refused), handles)

        reject = false
        removeDisabledHooks(handles)
        assertTrue(handles.isEmpty())
        assertEquals(listOf("first", "busy", "last", "busy"), calls)
    }
}
