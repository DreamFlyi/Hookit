package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppStealth
import com.dreamfly.hookit.core.StealthFeature
import com.dreamfly.hookit.core.StealthPolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RuntimeStartupGateTest {
    @Test fun preparationCompletesBeforeInitializationIsEnqueuedAndRetriesStayExplicit() {
        val gate = RuntimeStartupGate()
        val events = mutableListOf<String>()
        if (gate.begin { events += "policy" }) events += "enqueue"
        assertFalse(gate.begin { fail("duplicate preparation") })
        assertEquals(listOf("policy", "enqueue"), events)
        gate.retry()
        assertTrue(gate.begin { events += "retry" })
    }

    @Test fun preparationFailureDoesNotPermanentlyOwnStartup() {
        val gate = RuntimeStartupGate()
        val expected = LinkageError("preparation")
        assertSame(expected, assertThrows(LinkageError::class.java) { gate.begin { throw expected } })
        assertTrue(gate.begin {})
    }

    @Test fun aConcurrentFallbackCannotReturnBeforeTheOwnerFinishesPreparation() {
        val gate = RuntimeStartupGate()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val competitor = CountDownLatch(1)
        val threads = Executors.newFixedThreadPool(2)
        try {
            val owner = threads.submit<Boolean> { gate.begin { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val fallback = threads.submit<Boolean> { competitor.countDown(); gate.begin { fail("only one owner") } }
            assertTrue(competitor.await(5, TimeUnit.SECONDS))
            assertFalse(fallback.isDone)
            release.countDown()
            assertTrue(owner.get(5, TimeUnit.SECONDS))
            assertFalse(fallback.get(5, TimeUnit.SECONDS))
        } finally { release.countDown(); threads.shutdownNow() }
    }

    @Test fun startupPolicyKeepsGlobalOnlySubprocessesAndPerAppExclusions() {
        val global = AppStealth(setOf(StealthFeature.NATIVE_PROC_MAPS))
        val local = AppStealth(setOf(StealthFeature.HIDE_HOOK_PACKAGES))
        val hidden = setOf("com.example.hidden")
        val pkg = "com.example.host"
        assertEquals(StealthPolicy.of(global, hidden), processStealthPolicy(pkg, "$pkg:remote", null, global, hidden))
        val profile = AppProfile(pkg, enabled = true, stealth = local)
        assertEquals(StealthPolicy.OFF, processStealthPolicy(pkg, "$pkg:remote", profile, global, hidden))
        assertEquals(StealthPolicy.of(local, hidden), processStealthPolicy(pkg, pkg, profile, null, hidden))
        assertEquals(StealthPolicy.of(global, hidden), processStealthPolicy(pkg, pkg, profile, global, hidden))
        assertEquals(StealthPolicy.OFF, processStealthPolicy(pkg, "${pkg}other", null, global, hidden))
        assertEquals(StealthPolicy.OFF, processStealthPolicy(pkg, pkg, profile.copy(enabled = false), null, hidden))
        assertEquals(StealthPolicy.OFF, processStealthPolicy(pkg, pkg, null, null, hidden))
    }
}
