package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.AliasNames
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Session-owned, opt-in restoration. Class loading and reflection share the invocation deadline.
 * Only public no-argument constructors of plain objects are eligible; arguments are never invented.
 * A timeout quarantines execution for this process: Java interruption cannot stop native code or
 * a constructor that ignores interrupts, so replacing a stuck worker is unsafe.
 */
internal class DexActiveInvocation(
    private val cancellationRequested: AtomicBoolean = AtomicBoolean(),
    onWorker: (Thread) -> Unit = {},
) : AutoCloseable {
    enum class Result { INVOKED, PREPARED, SKIPPED, FAILED, TIMED_OUT, STOPPED }

    private val closed = AtomicBoolean()
    private val lifecycle = Any()
    private var workerRunning = false
    private var pending: Future<Result>? = null
    private val seen = Collections.newSetFromMap(IdentityHashMap<Class<*>, Boolean>())
    private val preparedNames = IdentityHashMap<ClassLoader, MutableSet<String>>()
    private val invokedNames = IdentityHashMap<ClassLoader, MutableSet<String>>()
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, AliasNames.thread("Hookit-dump-invoke")).apply {
            isDaemon = true
            onWorker(this)
        }
    }
    var invoked = 0; private set
    var prepared = 0; private set
    var skipped = 0; private set
    var failures = 0; private set
    var timedOut = false; private set
    val quarantined get() = processQuarantined.get()
    val failureLimitReached get() = failures >= MAX_FAILURES
    val stopped get() = closed.get() || cancellationRequested.get() || quarantined || failureLimitReached

    fun invoke(name: String, loader: ClassLoader, budgetMs: Long = CLASS_BUDGET_MS): Result =
        named(name, loader, budgetMs, execute = true)

    fun prepare(name: String, loader: ClassLoader, budgetMs: Long = CLASS_BUDGET_MS): Result =
        named(name, loader, budgetMs, execute = false)

    @Synchronized private fun named(name: String, loader: ClassLoader, budgetMs: Long, execute: Boolean): Result {
        if (stopped || budgetMs <= 0) return Result.STOPPED
        val names = if (execute) invokedNames else preparedNames
        if (!validClassName(name) || excluded(name) || !names.getOrPut(loader) { HashSet() }.add(name)) {
            skipped++
            return Result.SKIPPED
        }
        return attempt(budgetMs, execute) {
            // Delegation can return a parent class with the same binary name as a candidate.
            Class.forName(name, false, loader).takeIf { it.classLoader === loader }
        }
    }

    internal fun invoke(type: Class<*>, budgetMs: Long = CLASS_BUDGET_MS): Result = attempt(budgetMs, execute = true) { type }

    @Synchronized private fun attempt(budgetMs: Long, execute: Boolean, resolve: () -> Class<*>?): Result {
        if (stopped || budgetMs <= 0) return Result.STOPPED
        if (Thread.currentThread().isInterrupted) {
            close()
            throw InterruptedException("主动调用已取消")
        }
        val start = System.nanoTime()
        val budgetNanos = TimeUnit.MILLISECONDS.toNanos(budgetMs)
        fun remaining() = budgetNanos - (System.nanoTime() - start)
        fun stopReason(): Result? = when {
            stopped || Thread.currentThread().isInterrupted -> Result.STOPPED
            remaining() <= 0 -> Result.TIMED_OUT
            else -> null
        }
        val future = synchronized(lifecycle) {
            if (stopped) return Result.STOPPED
            executor.submit<Result> {
                synchronized(lifecycle) {
                    if (stopped || !processRunning.compareAndSet(null, this)) return@submit Result.STOPPED
                    workerRunning = true
                }
                try { runCandidate(execute, resolve, ::stopReason) } finally {
                    synchronized(lifecycle) {
                        workerRunning = false
                        processRunning.compareAndSet(this, null)
                    }
                }
            }.also { pending = it }
        }
        val result = try {
            future.get(remaining().coerceAtLeast(0L), TimeUnit.NANOSECONDS)
        } catch (_: CancellationException) {
            Result.STOPPED
        } catch (_: TimeoutException) {
            Result.TIMED_OUT
        } catch (error: InterruptedException) {
            // Cancellation cannot prove that an in-flight native/class-loader call has stopped.
            close()
            Thread.currentThread().interrupt()
            throw error
        } catch (error: ExecutionException) {
            val cause = (error.cause as? InvocationTargetException)?.targetException ?: error.cause
            if (cause is VirtualMachineError || cause is ThreadDeath) {
                close()
                throw cause
            }
            Result.FAILED
        } finally {
            synchronized(lifecycle) { if (pending === future) pending = null }
        }
        when (result) {
            Result.INVOKED -> invoked++
            Result.PREPARED -> prepared++
            Result.SKIPPED -> skipped++
            Result.FAILED -> { failures++; if (failureLimitReached) close() }
            Result.STOPPED -> close()
            Result.TIMED_OUT -> {
                timedOut = true
                processQuarantined.set(true)
                close()
            }
        }
        return result
    }

    private fun runCandidate(execute: Boolean, resolve: () -> Class<*>?, stopReason: () -> Result?): Result {
        // Missing optional dependencies are common when enumerating host DEX classes.
        // Resolution failures must not exhaust the budget for actual constructor failures.
        val constructor = try {
            stopReason()?.let { return it }
            val type = resolve()
            stopReason()?.let { return it }
            if (type == null) return Result.SKIPPED
            if (!execute) {
                type.declaredMethods
                type.declaredConstructors
                return Result.PREPARED
            }
            if (!seen.add(type) || !eligible(type)) return Result.SKIPPED
            type.getConstructor()
        } catch (_: ClassNotFoundException) { return Result.SKIPPED }
          catch (_: LinkageError) { return Result.SKIPPED }
          catch (_: ReflectiveOperationException) { return Result.SKIPPED }
          catch (_: SecurityException) { return Result.SKIPPED }
        stopReason()?.let { return it }
        constructor.newInstance()
        return Result.INVOKED
    }

    private fun eligible(type: Class<*>): Boolean {
        if (type.classLoader == null || excluded(type.name) || type.isSynthetic || type.isAnonymousClass ||
            type.isLocalClass || type.isInterface || type.isAnnotation || type.isEnum ||
            type.isArray || type.isPrimitive || Modifier.isAbstract(type.modifiers) ||
            !Modifier.isPublic(type.modifiers) || type.superclass != Any::class.java) return false
        if (type.interfaces.any { it.name !in MARKER_INTERFACES }) return false
        if (type.declaredMethods.any { Modifier.isNative(it.modifiers) || Modifier.isStatic(it.modifiers) || it.name == "finalize" }) return false
        if (type.declaredFields.any { Modifier.isStatic(it.modifiers) || it.type.name.startsWith("android.") }) return false
        return type.declaredConstructors.any { Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.parameterCount == 0 }
    }

    override fun close() {
        synchronized(lifecycle) {
            if (!closed.compareAndSet(false, true)) return
            if (workerRunning) processQuarantined.set(true)
            // Cancelling only the executor leaves Future.get waiting until its full deadline.
            pending?.cancel(true)
            executor.shutdownNow()
        }
    }

    companion object {
        private const val CLASS_BUDGET_MS = 300L
        private const val MAX_FAILURES = 3
        private val processQuarantined = AtomicBoolean()
        private val processRunning = AtomicReference<DexActiveInvocation?>()
        private val MARKER_INTERFACES = setOf("java.io.Serializable", "java.lang.Cloneable")
        private val SYSTEM_PREFIXES = listOf("android.", "androidx.", "java.", "javax.", "dalvik.",
            "kotlin.", "kotlinx.", "libcore.", "sun.", "com.android.", "com.google.",
            "org.apache.", "org.json.", "org.jetbrains.", "org.xmlpull.", "com.ijm.",
            "com.stub.", "com.secneo.", "com.bangcle.", "com.qihoo.", "s.h.e.l.l.",
            "com.dreamfly.hookit.", "com.highcapable.yukihookapi.", "io.github.libxposed.")

        fun excluded(name: String) = SYSTEM_PREFIXES.any(name::startsWith)
        private fun validClassName(name: String): Boolean =
            name.isNotBlank() && !name.startsWith('.') && !name.endsWith('.') && ".." !in name &&
                name.none { it == '/' || it == '[' || it == ';' || it.isISOControl() }
        internal fun resetForTest() { processQuarantined.set(false); processRunning.set(null) }
    }
}
