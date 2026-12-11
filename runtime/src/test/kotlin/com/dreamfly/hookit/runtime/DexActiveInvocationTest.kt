package com.dreamfly.hookit.runtime

import dev.hookit.fixtures.AbstractFixture
import dev.hookit.fixtures.BlockingFixture
import dev.hookit.fixtures.PlainFixture
import dev.hookit.fixtures.ReferenceOnlyFixture
import dev.hookit.fixtures.RestoreFixture
import dev.hookit.fixtures.RestoreLog
import dev.hookit.fixtures.ThrowingFixture
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Active invocation must *run* the constructor: a packing shell restores a method from inside its own
 * entry stub, so a hook that aborts the call before the body is what leaves smali full of `nop`.
 */
class DexActiveInvocationTest {
    @Before fun reset() = DexActiveInvocation.resetForTest()
    @After fun clear() = DexActiveInvocation.resetForTest()

    @Test fun constructorBodyRunsSoTheShellStubCanRestore() {
        RestoreLog.reset()
        DexActiveInvocation().use { session ->
            assertEquals(DexActiveInvocation.Result.INVOKED, session.invoke(RestoreFixture::class.java, budgetMs = 5_000))
            assertEquals(DexActiveInvocation.Result.SKIPPED, session.invoke(RestoreFixture::class.java, budgetMs = 5_000))
        }
        assertEquals(1, RestoreLog.executions)
    }

    @Test fun aReferenceOnlyConstructorIsSkippedInsteadOfPassingNull() {
        // Passing null into a host constructor is what produced the
        // "invoke virtual method Object.getClass() on a null object reference" NPE inside hosts.
        RestoreLog.reset()
        DexActiveInvocation().use { assertEquals(DexActiveInvocation.Result.SKIPPED, it.invoke(ReferenceOnlyFixture::class.java, budgetMs = 5_000)) }
        assertEquals(0, RestoreLog.executions)
    }

    @Test fun aThrowingConstructorIsReportedAsFailure() {
        DexActiveInvocation().use {
            assertEquals(DexActiveInvocation.Result.FAILED, it.invoke(ThrowingFixture::class.java, budgetMs = 5_000))
            assertEquals(1, it.failures)
            assertEquals(0, it.invoked)
        }
    }

    @Test fun frameworkAbstractAndPrimitiveTypesAreNeverInvoked() {
        DexActiveInvocation().use {
            for (type in listOf(String::class.java, AbstractFixture::class.java, Int::class.javaPrimitiveType!!,
                dev.hookit.fixtures.PrimitiveFixture::class.java, dev.hookit.fixtures.WorkerFixture::class.java,
                dev.hookit.fixtures.StaticFixture::class.java, dev.hookit.fixtures.NativeFixture::class.java)) {
                assertEquals(type.name, DexActiveInvocation.Result.SKIPPED, it.invoke(type, budgetMs = 5_000))
            }
        }
        assertTrue(DexActiveInvocation.excluded("com.dreamfly.hookit.runtime.Hardening"))
        assertTrue(DexActiveInvocation.excluded("android.app.Dialog"))
        assertFalse(DexActiveInvocation.excluded("cn.com.langeasy.LangEasyLexis.bean.Privileges"))
    }

    @Test fun timeoutStopsExecutionWithoutCreatingReplacementWorkers() {
        var workers = 0
        DexActiveInvocation { workers++ }.use {
            assertEquals(DexActiveInvocation.Result.TIMED_OUT, it.invoke(BlockingFixture::class.java, budgetMs = 50))
            assertTrue(it.stopped)
            assertTrue(it.timedOut)
            assertEquals(DexActiveInvocation.Result.STOPPED, it.invoke(PlainFixture::class.java))
            assertEquals(1, workers)
        }
        DexActiveInvocation().use {
            assertEquals(DexActiveInvocation.Result.STOPPED, it.invoke(PlainFixture::class.java))
        }
    }

    @Test fun classLoadingAlsoHasATimeout() {
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "dev.fixture.SlowLoad") Thread.sleep(30_000)
                return super.loadClass(name, resolve)
            }
        }
        DexActiveInvocation().use {
            assertEquals(DexActiveInvocation.Result.TIMED_OUT, it.invoke("dev.fixture.SlowLoad", loader, budgetMs = 50))
            assertTrue(it.stopped)
        }
    }

    @Test fun missingClassesDoNotDisableValidCandidates() {
        DexActiveInvocation().use {
            repeat(3) { index ->
                assertEquals(DexActiveInvocation.Result.SKIPPED, it.invoke("dev.fixture.Missing$index", javaClass.classLoader!!, budgetMs = 5_000))
            }
            assertEquals(DexActiveInvocation.Result.INVOKED, it.invoke(PlainFixture::class.java, budgetMs = 5_000))
            assertEquals(0, it.failures)
        }
    }

    @Test fun namesAreDeduplicatedPerLoaderWithoutSuppressingPreparedInvocations() {
        RestoreLog.reset()
        val loader = RestoreFixture::class.java.classLoader!!
        DexActiveInvocation().use {
            val name = RestoreFixture::class.java.name
            assertEquals(DexActiveInvocation.Result.PREPARED, it.prepare(name, loader, budgetMs = 5_000))
            assertEquals(DexActiveInvocation.Result.SKIPPED, it.prepare(name, loader, budgetMs = 5_000))
            assertEquals(DexActiveInvocation.Result.INVOKED, it.invoke(name, loader, budgetMs = 5_000))
            assertEquals(DexActiveInvocation.Result.SKIPPED, it.invoke(name, loader, budgetMs = 5_000))
            assertEquals(1, it.prepared)
            assertEquals(1, it.invoked)
            assertEquals(2, it.skipped)
        }
        assertEquals(1, RestoreLog.executions)
    }

    @Test fun aDelegatingLoaderCannotPrepareOrConstructItsParentsClass() {
        RestoreLog.reset()
        val name = RestoreFixture::class.java.name
        val definingLoader = RestoreFixture::class.java.classLoader!!
        val child = object : ClassLoader(definingLoader) {}
        DexActiveInvocation().use {
            assertEquals(DexActiveInvocation.Result.SKIPPED, it.prepare(name, child, 5_000))
            assertEquals(DexActiveInvocation.Result.SKIPPED, it.invoke(name, child, 5_000))
            assertEquals(0, it.prepared)
            assertEquals(0, RestoreLog.executions)
            assertEquals(DexActiveInvocation.Result.INVOKED, it.invoke(name, definingLoader, 5_000))
        }
        assertEquals(1, RestoreLog.executions)
    }

    @Test fun malformedNamesAreSkippedBeforeCreatingAWorker() {
        var workers = 0
        val loader = javaClass.classLoader!!
        val malformed = listOf("", ".", "dev..fixture", ".dev", "dev.", "[Ldev.Fixture;", "dev/Fixture", "dev.\nFixture")
        DexActiveInvocation { workers++ }.use { session ->
            for (name in malformed) {
                assertEquals(DexActiveInvocation.Result.SKIPPED, session.prepare(name, loader))
                assertEquals(DexActiveInvocation.Result.SKIPPED, session.invoke(name, loader))
            }
            assertEquals(0, workers)
            assertEquals(2 * malformed.size, session.skipped)
            assertEquals(0, session.failures)
        }
    }

    @Test fun anAlreadyInterruptedCallerCreatesNoWorkerAndRetainsItsInterrupt() {
        var workers = 0
        DexActiveInvocation { workers++ }.use { session ->
            Thread.currentThread().interrupt()
            try {
                session.invoke(PlainFixture::class.java, 5_000)
                fail("Expected cancellation before worker submission")
            } catch (_: InterruptedException) {
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
            assertTrue(session.stopped)
            assertFalse(session.quarantined)
            assertEquals(0, workers)
        }
    }

    @Test fun cancellationObservedDuringResolutionStopsBeforeInspectingTheResult() {
        val cancelled = AtomicBoolean()
        val target = RestoreFixture::class.java.name
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == target) cancelled.set(true)
                return super.loadClass(name, resolve)
            }
        }
        RestoreLog.reset()
        DexActiveInvocation(cancelled).use {
            assertEquals(DexActiveInvocation.Result.STOPPED, it.prepare(target, loader, 5_000))
            assertEquals(0, it.prepared)
            assertEquals(0, it.skipped)
            assertEquals(0, RestoreLog.executions)
        }
    }

    @Test fun budgetSpentStartingTheWorkerCannotBeUsedToStartAConstructor() {
        RestoreLog.reset()
        DexActiveInvocation { Thread.sleep(50) }.use {
            assertEquals(DexActiveInvocation.Result.TIMED_OUT, it.invoke(RestoreFixture::class.java, budgetMs = 1))
            assertTrue(it.timedOut)
            assertEquals(0, it.invoked)
        }
        assertEquals(0, RestoreLog.executions)
    }

    @Test fun metadataPreparationAndStaticStateExclusionDoNotInitializeTheHost() {
        dev.hookit.fixtures.InitLog.executions = 0
        DexActiveInvocation().use {
            assertEquals(DexActiveInvocation.Result.PREPARED,
                it.prepare("dev.hookit.fixtures.StaticInitFixture", javaClass.classLoader!!, budgetMs = 5_000))
            assertEquals(DexActiveInvocation.Result.SKIPPED,
                it.invoke(dev.hookit.fixtures.StaticInitFixture::class.java, budgetMs = 5_000))
        }
        assertEquals(0, dev.hookit.fixtures.InitLog.executions)
    }

    @Test fun cancellationCannotLeaveAnUnboundedSeriesOfWorkersBehind() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "dev.fixture.CancelLoad") {
                    entered.countDown()
                    Thread.sleep(30_000)
                }
                return super.loadClass(name, resolve)
            }
        }
        val session = DexActiveInvocation()
        val caller = Thread {
            try { session.invoke("dev.fixture.CancelLoad", loader, budgetMs = 30_000) }
            catch (_: InterruptedException) { cancelled.set(Thread.currentThread().isInterrupted) }
        }
        try {
            caller.start()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            caller.interrupt()
            caller.join(5_000)
            assertFalse(caller.isAlive)
            assertTrue(cancelled.get())
            assertTrue(session.quarantined)
            DexActiveInvocation().use {
                assertEquals(DexActiveInvocation.Result.STOPPED, it.invoke(PlainFixture::class.java))
            }
        } finally { caller.interrupt(); session.close(); caller.join(5_000) }
    }

    @Test fun closingAnExecutingSessionWakesTheWaiterAndQuarantinesTheProcess() {
        withBlockedResolution { session, caller ->
            session.close()
            caller.join(5_000)
            assertFalse("close must complete the pending Future", caller.isAlive)
            assertTrue(session.quarantined)
            DexActiveInvocation().use {
                assertEquals(DexActiveInvocation.Result.STOPPED, it.invoke(PlainFixture::class.java))
            }
        }
    }

    @Test fun separateSessionsCannotExecuteHostCodeConcurrently() {
        withBlockedResolution { _, _ ->
            DexActiveInvocation().use {
                assertEquals(DexActiveInvocation.Result.STOPPED, it.invoke(PlainFixture::class.java, 5_000))
                assertTrue(it.stopped)
                assertFalse(it.quarantined)
            }
        }
    }

    private fun withBlockedResolution(block: (DexActiveInvocation, Thread) -> Unit) {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "dev.fixture.UninterruptibleLoad") {
                    entered.countDown()
                    while (true) {
                        try { release.await(); break } catch (_: InterruptedException) { }
                    }
                }
                return super.loadClass(name, resolve)
            }
        }
        val session = DexActiveInvocation()
        val caller = Thread { session.invoke("dev.fixture.UninterruptibleLoad", loader, budgetMs = 30_000) }
        try {
            caller.start()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            block(session, caller)
        } finally {
            release.countDown()
            session.close()
            caller.join(5_000)
        }
    }

}
