package com.dreamfly.hookit.control

import com.dreamfly.hookit.core.DumpPolicy
import com.dreamfly.hookit.core.Fingerprint
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DumpSessionsTest {
    private fun withSession(test: (DumpSessions.Session) -> Unit) {
        val directory = Files.createTempDirectory("hookit-session").toFile()
        val session = DumpSessions.Session("token", "com.example.host", 10001,
            Fingerprint("com.example.host", 0, 1, emptyList(), emptyList()), 0, emptyList(),
            directory, 100, false, DumpPolicy(), {})
        DumpSessions.current = session
        try { test(session) } finally {
            DumpSessions.current = null
            directory.deleteRecursively()
        }
    }

    @Test fun claimsRequireTheRequestTokenAndTheTargetProcess() = withSession { session ->
        var bindings = 0
        for ((token, process) in listOf(null to session.pkg, "stale" to session.pkg,
                session.token to "com.example.other", session.token to "${session.pkg}suffix")) {
            assertFalse(DumpSessions.claim(session, token, process, 42, { 0 }) { bindings++ })
        }
        assertEquals(0, bindings)
        assertTrue(DumpSessions.claim(session, session.token, "${session.pkg}:worker", 42, { 0 }) { bindings++ })
        assertEquals(42, session.hostPid)
        assertEquals(1, bindings)
    }

    @Test fun concurrentProcessesCannotBothClaimTheSameSession() = withSession { session ->
        val workers = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val bindings = AtomicInteger()
        try {
            val results = (42..43).map { pid -> workers.submit<Boolean> {
                assertTrue(start.await(5, TimeUnit.SECONDS))
                DumpSessions.claim(session, session.token, session.pkg, pid, { 0 }) { bindings.incrementAndGet() }
            } }
            start.countDown()
            assertEquals(1, results.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(1, bindings.get())
        } finally { workers.shutdownNow() }
    }

    @Test fun aWaitingClaimRechecksCancellationAndTheDeadlineAfterTakingTheLock() {
        for (cancel in listOf(true, false)) withSession { session ->
            val worker = Executors.newSingleThreadExecutor()
            val entered = CountDownLatch(1)
            val now = AtomicLong()
            val bindings = AtomicInteger()
            try {
                val result = synchronized(session) {
                    val pending = worker.submit<Boolean> {
                        entered.countDown()
                        DumpSessions.claim(session, session.token, session.pkg, 42, now::get) { bindings.incrementAndGet() }
                    }
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    if (cancel) session.cancelled = true else now.set(session.deadline)
                    pending
                }
                assertFalse(result.get(5, TimeUnit.SECONDS))
                assertEquals(0, bindings.get())
                assertEquals(0, session.hostPid)
            } finally { worker.shutdownNow() }
        }
    }

    @Test fun replacementHostDeathOrExpiryDuringBindingCannotReturnAnAcceptedClaim() {
        for (reason in 0..2) withSession { session ->
            val now = AtomicLong()
            assertFalse(DumpSessions.claim(session, session.token, session.pkg, 42, now::get) {
                when (reason) {
                    0 -> DumpSessions.current = null
                    1 -> session.problem = "host died"
                    else -> now.set(session.deadline)
                }
            })
            assertEquals(0, session.hostPid)
        }
    }
}
