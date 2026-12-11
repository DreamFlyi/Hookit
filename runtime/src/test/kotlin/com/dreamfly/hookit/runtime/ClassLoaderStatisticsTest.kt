package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ClassLoaderStatisticsTest {
    private open class Loader(parent: ClassLoader? = null) : ClassLoader(parent)
    private class Child : Loader()
    private val module = Child()
    private val host = Loader()
    private val view = ClassLoaderStatistics(listOf(module, module))
    private fun args(vararg types: Class<*>, assignable: Boolean = true): Array<Any?> = arrayOf(arrayOf(*types), assignable)

    class DebugApi {
        companion object {
            @JvmStatic fun countInstancesOfClass(type: Class<*>, assignable: Boolean): Long = error("fixture: $type/$assignable")
            @JvmStatic fun countInstancesOfClasses(types: Array<Class<*>>, assignable: Boolean): LongArray = error("fixture: ${types.size}/$assignable")
            @JvmStatic fun getInstancesOfClasses(types: Array<Class<*>>, assignable: Boolean): Array<Array<Any>> = error("fixture: ${types.size}/$assignable")
            @JvmStatic fun unrelated(type: Class<*>, assignable: Boolean): Long = error("fixture: $type/$assignable")
        }
    }

    private class Backend(private val failAt: Int = -1) : HookBackend {
        val hooks = linkedMapOf<Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()
        private var attempts = 0
        override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease = error("context required")
        override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
            if (attempts++ == failAt) throw UnsupportedOperationException("fixture failure")
            hooks[method] = interceptor
            return HookLease { hooks.remove(method) }
        }
        fun hook(name: String) = hooks.entries.single { it.key.name == name }.value
    }

    @Test fun countsUseObjectIdentityAndAssignableSemanticsWithoutClampingSentinels() {
        val counts = longArrayOf(5, 3, 2, 10)
        val output = view.adjust("countInstancesOfClasses", args(ClassLoader::class.java, Loader::class.java,
            Child::class.java, String::class.java), counts) as LongArray
        assertArrayEquals(longArrayOf(4, 2, 1, 10), output)
        assertArrayEquals(longArrayOf(5, 3, 2, 10), counts)
        val exact = view.adjust("countInstancesOfClasses", args(Loader::class.java, Child::class.java, assignable = false), longArrayOf(3, 2)) as LongArray
        assertArrayEquals(longArrayOf(3, 1), exact)
        assertEquals(4L, view.adjust("countInstancesOfClass", arrayOf(ClassLoader::class.java, true), 5L))
        assertEquals(0L, view.adjust("countInstancesOfClass", arrayOf(ClassLoader::class.java, true), 0L))
        assertEquals(-1L, view.adjust("countInstancesOfClass", arrayOf(ClassLoader::class.java, true), -1L))
    }

    @Test fun enumerationAndCountsAgreeWithoutChangingTheSourceArrayTypesOrOrdering() {
        val rows = arrayOf(arrayOf<ClassLoader>(host, module), emptyArray<ClassLoader>())
        val result = view.adjust("getInstancesOfClasses", args(ClassLoader::class.java, String::class.java), rows) as Array<*>
        assertEquals(rows.javaClass, result.javaClass)
        assertEquals(rows[0].javaClass, result[0]!!.javaClass)
        assertArrayEquals(arrayOf(host), result[0] as Array<*>)
        assertSame(rows[1], result[1])
        assertEquals(2, rows[0].size)
        val count = view.adjust("countInstancesOfClasses", args(ClassLoader::class.java, String::class.java), longArrayOf(2, 0)) as LongArray
        assertArrayEquals(longArrayOf(1, 0), count)
    }

    @Test fun ordinaryAndMalformedResultsRemainUntouched() {
        val counts = longArrayOf(4)
        assertSame(counts, view.adjust("countInstancesOfClasses", args(String::class.java), counts))
        assertSame(counts, view.adjust("countInstancesOfClasses", args(Child::class.java, String::class.java), counts))
        val rows = arrayOf(arrayOf<Any>(host, "normal"))
        assertSame(rows, view.adjust("getInstancesOfClasses", args(ClassLoader::class.java), rows))
        assertSame(rows, view.adjust("getInstancesOfClasses", arrayOf(arrayOf("not a class"), true), rows))
    }

    @Test fun sharedHostOrAncestorLoadersAreNotHiddenAndMissingModuleIsANoop() {
        assertEquals(5L, ClassLoaderStatistics.forModule(host, host).adjust("countInstancesOfClass", arrayOf(ClassLoader::class.java, true), 5L))
        val child = Loader(host)
        assertEquals(5L, ClassLoaderStatistics.forModule(host, child).adjust("countInstancesOfClass", arrayOf(ClassLoader::class.java, true), 5L))
        assertTrue(ClassLoaderStatistics.forModule(null, child).install(Backend()).isEmpty())
    }

    @Test fun wrappersAdjustOnlyOnceAndExceptionsDoNotPoisonTheNextQuery() {
        val backend = Backend()
        val leases = view.install(backend, DebugApi::class.java)
        assertEquals(3, leases.size)
        val single = backend.hook("countInstancesOfClass")
        val multiple = backend.hook("countInstancesOfClasses")
        var calls = 0
        assertEquals(4L, single(null, arrayOf(ClassLoader::class.java, true)) {
            (multiple(null, args(ClassLoader::class.java)) { calls++; longArrayOf(5) } as LongArray)[0]
        })
        assertEquals(1, calls)
        val expected = IllegalArgumentException("fixture")
        assertSame(expected, assertThrows(IllegalArgumentException::class.java) {
            single(null, arrayOf(ClassLoader::class.java, true)) { throw expected }
        })
        assertEquals(4L, single(null, arrayOf(ClassLoader::class.java, true)) { 5L })
        leases.forEach { it.remove() }
        assertTrue(backend.hooks.isEmpty())
    }

    @Test fun partialRegistrationKeepsEveryHandleButLeavesEveryCallbackInactive() {
        val backend = Backend(failAt = 1)
        val failures = mutableListOf<Throwable>()
        val leases = view.install(backend, DebugApi::class.java) { _, error -> failures += error }
        assertEquals(1, failures.size)
        assertEquals(1, leases.size)
        val (method, hook) = backend.hooks.entries.single()
        val original: Any = when (method.name) {
            "countInstancesOfClass" -> 5L
            "countInstancesOfClasses" -> longArrayOf(5)
            else -> arrayOf(arrayOf(module))
        }
        assertSame(original, hook(null, args(ClassLoader::class.java)) { original })
        leases.forEach { it.remove() }
        assertTrue(backend.hooks.isEmpty())
    }

    @Test fun aFailedRemovalDisablesTheWholeGroupAndCanBeRetried() {
        val delegate = Backend()
        var failRemoval = true
        val backend = object : HookBackend by delegate {
            override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
                val handle = delegate.installContext(method, interceptor)
                return HookLease {
                    if (failRemoval) throw IllegalStateException("fixture removal failure")
                    handle.remove()
                }
            }
        }
        val leases = view.install(backend, DebugApi::class.java)
        assertThrows(IllegalStateException::class.java) { leases.first().remove() }
        assertEquals(3, delegate.hooks.size)
        val counts = longArrayOf(5)
        assertSame(counts, delegate.hook("countInstancesOfClasses")(null, args(ClassLoader::class.java)) { counts })
        val rows = arrayOf(arrayOf(module))
        assertSame(rows, delegate.hook("getInstancesOfClasses")(null, args(ClassLoader::class.java)) { rows })
        failRemoval = false
        leases.forEach { it.remove() }
        assertTrue(delegate.hooks.isEmpty())
    }

    @Test fun unsupportedApiShapesDoNotRegisterAnyHooks() {
        val backend = Backend()
        assertThrows(IllegalStateException::class.java) { view.install(backend, String::class.java) }
        assertTrue(backend.hooks.isEmpty())
    }

    @Test fun aThrowingFailureReporterCannotLosePartialRegistrationHandles() {
        for (reporterFailure in listOf(IllegalStateException("reporter"), NoClassDefFoundError("reporter"))) {
            val backend = Backend(failAt = 1)
            val leases = view.install(backend, DebugApi::class.java) { _, _ -> throw reporterFailure }
            assertEquals(1, leases.size)
            val original = longArrayOf(5)
            val callback = backend.hooks.values.single()
            assertSame(original, callback(null, args(ClassLoader::class.java)) { original })
            leases.forEach { it.remove() }
            assertTrue(backend.hooks.isEmpty())
        }
    }

    @Test fun nullArgumentsResultsAndEnumerationRowsRemainUntouched() {
        assertNull(view.adjust("countInstancesOfClasses", emptyArray(), null))
        val counts = longArrayOf(5)
        assertSame(counts, view.adjust("countInstancesOfClasses", arrayOf(null, true), counts))
        assertSame(counts, view.adjust("countInstancesOfClasses", arrayOf(arrayOf<Class<*>?>(null), true), counts))
        val rows = arrayOf<Array<Any?>?>(arrayOf(host, null, module), null)
        assertSame(rows, view.adjust("getInstancesOfClasses", args(ClassLoader::class.java, String::class.java), rows))
    }

    @Test fun teardownDuringAnInFlightQueryPreservesItsUnmodifiedHostResult() {
        val backend = Backend()
        val leases = view.install(backend, DebugApi::class.java)
        val callback = backend.hook("countInstancesOfClasses")
        val original = longArrayOf(5)
        var calls = 0
        assertSame(original, callback(null, args(ClassLoader::class.java)) {
            calls++
            leases.forEach { it.remove() }
            original
        })
        assertEquals(1, calls)
        assertTrue(backend.hooks.isEmpty())
    }

    @Test(timeout = 5000) fun concurrentAndRepeatedRemovalUnregistersEachHandleOnlyOnce() {
        val delegate = Backend()
        val removals = AtomicInteger()
        val backend = object : HookBackend by delegate {
            override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
                val lease = delegate.installContext(method, interceptor)
                return HookLease { removals.incrementAndGet(); lease.remove() }
            }
        }
        val leases = view.install(backend, DebugApi::class.java)
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val failure = AtomicReference<Throwable?>()
        val workers = List(2) {
            Thread {
                try {
                    start.await()
                    repeat(50) { leases.first().remove() }
                } catch (error: Throwable) { failure.compareAndSet(null, error) }
                finally { done.countDown() }
            }.apply { isDaemon = true; start() }
        }
        start.countDown()
        assertTrue(done.await(3, TimeUnit.SECONDS))
        workers.forEach { it.join(100) }
        assertNull(failure.get())
        assertEquals(1, removals.get())
        leases.forEach { it.remove() }
        leases.forEach { it.remove() }
        assertEquals(3, removals.get())
        assertTrue(delegate.hooks.isEmpty())
    }
}
