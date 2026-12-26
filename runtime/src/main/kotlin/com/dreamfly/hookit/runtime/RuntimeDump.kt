package com.dreamfly.hookit.runtime

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppStealth
import com.dreamfly.hookit.core.AliasNames
import com.dreamfly.hookit.core.DumpPolicy
import com.dreamfly.hookit.core.StealthPolicy
import com.dreamfly.hookit.core.SnapshotSource
import com.dreamfly.hookit.core.DumpRequestSignal
import com.dreamfly.hookit.platform.DiagnosticLog
import com.dreamfly.hookit.platform.DumpProtocol
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One bounded extraction session per host process, independent of rule enablement.
 *
 * Captures current ART images once, then optionally prepares/invokes a finite candidate list
 * and takes one final capture. Deep scans consume a fixed mapping snapshot without settling waits.
 */
object RuntimeDump {
    private val started = AtomicBoolean()
    private val adaptationPoll = AdaptationPollState()
    private val adaptationSession = java.util.UUID.randomUUID().toString()
    @Volatile private var wakeAdaptation: (() -> Unit)? = null
    fun requestAdaptation() { adaptationPoll.request(); wakeAdaptation?.invoke() }

    private fun pollAdaptation(context: Context, prepareUi: () -> Unit): Boolean {
        val generation = adaptationPoll.pending() ?: return false
        val data = context.contentResolver.call(DumpProtocol.URI, "adaptation", context.packageName,
            Bundle().apply { putString("session", adaptationSession) }) ?: return false
        val token = data.getString("token")
        if (token == null) {
            if (!data.getBoolean("waiting")) {
                adaptationPoll.complete(generation)
                DumpProgressUi.dismissAdaptation()
            }
            return data.getBoolean("waiting")
        }
        prepareUi()
        // A displayed terminal result needs no further provider polling. Restart after an action
        // completes so a concurrent poll cannot consume the retry before the provider handles it.
        if (data.getBoolean("terminal") || data.getBoolean("ready")) adaptationPoll.complete(generation)
        DumpProgressUi.adaptation(data) { action ->
            try {
                val response = context.contentResolver.call(DumpProtocol.URI, "adaptation", context.packageName, Bundle().apply {
                    putString("token", token); putString("action", action); putString("session", adaptationSession)
                })
                if (response == null) throw IllegalStateException("适配服务暂不可用，请重试")
                if (HostAdaptationActions.acceptedDismissal(action, true, response.getString("token"),
                        response.getBoolean("dismissed"), response.getBoolean("waiting")))
                    DumpProgressUi.dismiss(token)
            } finally { requestAdaptation() }
        }
        return !data.getBoolean("terminal") && !data.getBoolean("ready")
    }
    private val scheduler = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, AliasNames.thread("Hookit-dump-poll")).apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true; setKeepAliveTime(30, TimeUnit.SECONDS); allowCoreThreadTimeOut(true) }
    @Volatile private var active: Thread? = null
    private var completed: String? = null
    private val terminator = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, AliasNames.thread("Hookit-extract-timeout")).apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true; setKeepAliveTime(30, TimeUnit.SECONDS); allowCoreThreadTimeOut(true) }
    private class Cancellation(val token: String) {
        val cancelled = AtomicBoolean()
        @Volatile var thread: Thread? = null
        fun cancel() { cancelled.set(true); thread?.interrupt() }
    }
    @Volatile private var cancellation: Cancellation? = null
    private val liveness = object : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
            if (code != DumpProtocol.CANCEL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            val token = data.readString()
            cancellation?.takeIf { it.token == token }?.cancel()
            return true
        }
    }
    private val processWarned = AtomicBoolean()
    @Volatile private var policy: DumpPolicy = DumpPolicy()
    @Volatile private var stealth: StealthPolicy = StealthPolicy.OFF

    /** True once this process owns a request loop; lets the bootstrap fallback stop retrying. */
    val engaged get() = started.get()

    fun start(context: Context, initial: ClassLoader, moduleApk: String, profile: AppProfile? = null, requests: SnapshotSource? = null,
        requestsProvider: (() -> SnapshotSource?)? = null) {
        HostLoaders.add(initial)
        // `Application.getProcessName` only exists on API 28+. Falling back to /proc keeps the
        // extraction path alive on older hosts instead of silently returning for every process.
        val processName = HostProcess.nameOr(context.packageName)
        if (!(processName == context.packageName || processName.startsWith("${context.packageName}:"))) {
            // Shell hosts can rename their process. Returning silently left the manager waiting
            // forever while the host looked alive, so record the mismatch for the next attempt.
            if (processWarned.compareAndSet(false, true))
                DiagnosticLog.write("Dump", "跳过非宿主进程：process=$processName package=${context.packageName}", "WARN")
            return
        }
        if (requests == null && requestsProvider == null) {
            // The framework handle can lag behind the first lifecycle callback. onHostReady fires
            // twice (attachBaseContext + onCreate); leave `started` clear so the retry can attach.
            DiagnosticLog.write("Dump", "远程配置通道尚未就绪，等待下一次生命周期回调", "WARN")
            return
        }
        // Lifecycle and fallback callbacks may race while the first observer is still starting.
        // Only the failed initializer may clear this guard; another caller must never steal it.
        if (!started.compareAndSet(false, true)) return
        policy = (profile?.dump ?: DumpPolicy()).clamped()
        stealth = StealthPolicy.of(profile?.stealth ?: AppStealth())
        AliasNames.enable(threads = stealth.hiddenThreads, library = stealth.noFileTrace)
        DiagnosticLog.bind(context, stealth)
        val uiReady = AtomicBoolean()
        fun prepareUi() {
            if (!uiReady.compareAndSet(false, true)) return
            DumpProgressUi.register(context)
        }
        val claims = DumpRequestGate()
        var adaptationGeneration: Long? = null
        var adaptationDeadline = 0L
        lateinit var loop: DemandLoop
        val channel = DumpRequestChannel({ requests ?: requestsProvider?.invoke() }, { loop.wake() }) { error ->
            DiagnosticLog.write("Dump", "Dump 请求通道暂不可用，稍后重试：${error.javaClass.simpleName}", "WARN")
        }
        loop = DemandLoop({ delay, task ->
            val future = scheduler.schedule({ task() }, delay, TimeUnit.MILLISECONDS)
            val cancel: () -> Unit = { future.cancel(false) }
            cancel
        }) work@{
            if (active?.isAlive == true) return@work null // The extraction's finally block wakes us.
            // Connection, observation and reads have one owner: this scheduler. Subscribing on
            // the lifecycle thread raced synchronous preference callbacks and leaked observers.
            // A failed provider lookup/read must retain the retry timer until it reconnects.
            val signal = DumpRequestSignal.decode(channel.read(), System.currentTimeMillis())
            var next: Long? = REQUEST_POLL_MS
            if (processName == context.packageName) {
                val generation = adaptationPoll.pending()
                if (generation != null) {
                    if (generation != adaptationGeneration) {
                        adaptationGeneration = generation
                        adaptationDeadline = SystemClock.elapsedRealtime() + DumpProtocol.TIMEOUT_MS + 180_000
                    }
                    if (SystemClock.elapsedRealtime() >= adaptationDeadline) adaptationPoll.complete(generation)
                    else {
                        // Only a requested adaptation may temporarily query; no idle query timer.
                        next = 2_000
                        try {
                            if (!pollAdaptation(context, ::prepareUi)) next =
                                if (adaptationPoll.pending() != null) 1_500 else REQUEST_POLL_MS
                        } catch (error: Exception) {
                            next = 1_500
                            DiagnosticLog.write("Dump", "读取适配状态失败：${error.javaClass.simpleName}", "WARN")
                        }
                    }
                }
            }
            // A host process that is already running depends on the preference listener to learn
            // about a new request. If that callback is dropped (frozen process, framework
            // rebinding) the manager would wait forever, so re-read on a slow cadence while a
            // request channel exists. Reads are local and the loop stays idle without one.
            if (signal == null) return@work next
            if (signal.token == completed) return@work next
            val delay = claims.delay(signal, SystemClock.elapsedRealtime(), processName != context.packageName)
                ?: return@work next
            if (delay > 0) return@work minOf(next ?: delay, delay)
            claims.attempted(SystemClock.elapsedRealtime())
            val control = Cancellation(signal.token)
            cancellation = control
            try {
                val request = context.contentResolver.call(DumpProtocol.URI, "request", context.packageName,
                    Bundle().apply {
                        putBinder("liveness", liveness); putString("process", processName); putString("token", signal.token)
                    })
                if (request?.getString("token") == signal.token) {
                    claims.accepted()
                    completed = signal.token
                    prepareUi()
                    val thread = Thread({
                        try {
                            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                            check(!control.cancelled.get()) { "提取已取消" }
                            NativeMemory.load(moduleApk, if (stealth.noFileTrace) null else context.cacheDir, stealth)
                            dump(context, initial, request, signal.token, control)
                        } catch (error: Throwable) {
                            if (error is VirtualMachineError || error is ThreadDeath) throw error
                            val detail = error.message ?: error.javaClass.simpleName
                            DiagnosticLog.write("Dump", "会话启动失败：$detail", "ERROR")
                            runCatching { context.contentResolver.call(DumpProtocol.URI, "failure", signal.token,
                                Bundle().apply { putString("error", detail) }) }
                            DumpProgressUi.finish(signal.token, "提取结束：$detail", 0, 0)
                        } finally {
                            control.thread = null
                            active = null
                            loop.wake()
                        }
                    }, AliasNames.thread("Hookit-dump")).apply { isDaemon = true }
                    control.thread = thread
                    active = thread
                    thread.start()
                    return@work null
                }
            } catch (error: Exception) {
                if (completed == signal.token) {
                    active = null
                    runCatching { context.contentResolver.call(DumpProtocol.URI, "failure", signal.token,
                        Bundle().apply { putString("error", "无法启动提取：${error.javaClass.simpleName}") }) }
                }
                DiagnosticLog.write("Dump", "请求 Dump 会话失败：${error.javaClass.simpleName}", "WARN")
            } catch (error: LinkageError) {
                if (completed == signal.token) {
                    active = null
                    runCatching { context.contentResolver.call(DumpProtocol.URI, "failure", signal.token,
                        Bundle().apply { putString("error", "运行时环境异常：${error.javaClass.simpleName}") }) }
                }
                DiagnosticLog.write("Dump", "运行时环境异常：${error.javaClass.simpleName}", "ERROR")
            }
            val retry = claims.delay(signal, SystemClock.elapsedRealtime(), processName != context.packageName)
            if (retry == null) next else minOf(next ?: retry, retry)
        }
        if (processName == context.packageName) {
            wakeAdaptation = { loop.wake() }
            if (adaptationPoll.pending() != null) loop.wake()
        }
        loop.wake()
    }

    private fun dump(context: Context, initial: ClassLoader, request: Bundle, token: String, control: Cancellation) {
        val strategy = if (request.containsKey("passes")) DumpPolicy(request.getInt("passes"), request.getBoolean("heapScan"),
            request.getBoolean("objectScan"), request.getBoolean("forceRefill"), request.getBoolean("stopWhenStable")).clamped() else policy
        val invocation = DexActiveInvocation(control.cancelled)
        val deadline = minOf(request.getLong("deadline"), SystemClock.elapsedRealtime() + DumpProtocol.EXTRACT_TIMEOUT_MS)
        val cleanup = terminator.schedule({ control.cancel() },
            (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1), TimeUnit.MILLISECONDS)
        val coordinator = request.getBinder("coordinator")
        val death = android.os.IBinder.DeathRecipient { control.cancel() }
        var linked = false
        fun checkActive() {
            check(!control.cancelled.get() && SystemClock.elapsedRealtime() < deadline && !Thread.currentThread().isInterrupted) {
                "提取超时或已取消"
            }
        }
        val transfer = DumpTransfer(context, token, ::checkActive, request.getInt("received"), deadline)
        var reader: MemoryReader? = null
        var sourceCount = 0
        var cookieCount = 0
        var warning: String? = null
        val captureWarnings = LinkedHashSet<String>()
        var rootPass = 0
        val progressThrottle = DumpProgressThrottle()
        fun report(text: String, done: Int = 0, total: Int = 0) {
            checkActive()
            if (!progressThrottle.allow(SystemClock.elapsedRealtime(), done, total)) return
            val stats = context.contentResolver.call(DumpProtocol.URI, "progress", token, Bundle().apply {
                putString("text", text); putInt("done", done); putInt("total", total)
            }) ?: error("提取会话已结束")
            DumpProgressUi.update(token, text, done, total, stats.getInt("files"), stats.getLong("bytes"),
                { context.contentResolver.call(DumpProtocol.URI, "cancel", token, null) })
        }
        fun capture(snapshot: DexDiscovery.Snapshot, deep: Boolean) {
            checkActive()
            sourceCount = maxOf(sourceCount, snapshot.sources.size)
            cookieCount = maxOf(cookieCount, snapshot.cookies.size)
            try {
                val memory = reader ?: DexMemory.open(stealth).also { reader = it }
                // Fresh address set per capture: active loading can change bytes at the same address.
                // DumpTransfer retains content hashes across captures to avoid uploading identical images.
                val cursor = DexMemory.ScanCursor()
                val scan = DexMemory.Scanner(memory, ::checkActive, { report("提取运行时 Dex · " + it) }, cursor = cursor)
                val unresolved = scan.scanCookies(snapshot.cookies, transfer::upload)
                if (strategy.objectScan && unresolved.isNotEmpty()) {
                    report("追踪未解析的 mCookie 包装对象")
                    scan.scanObjectGraph(unresolved, emptyList(), transfer::upload)
                }
                if (deep && !stealth.minimalProc) {
                    val regions = try { DexMemory.regions() } catch (error: java.io.IOException) {
                        captureWarnings += "已保留 mCookie 提取结果，补充扫描无法读取映射：${error.message}"
                        emptyList()
                    }
                    report("扫描当前内存映射")
                    while (!cursor.mappingsComplete) {
                        checkActive(); scan.resetBudget(); scan.scanMappings(regions, transfer::upload)
                    }
                    report("扫描当前堆内存")
                    while (!cursor.heapComplete) {
                        checkActive(); scan.resetBudget(); scan.scanHeap(regions, transfer::upload)
                    }
                }
            } catch (error: DexMemoryAccessDenied) {
                if (stealth.minimalProc) throw error
                check(request.getBoolean("rootGranted")) { "JNI 与宿主内存读取受限；请申请 ROOT 权限后重试。" + error.message }
                report("正在通过 ROOT 提取 Dex")
                val response = context.contentResolver.call(DumpProtocol.URI, "root-dump", token, Bundle().apply {
                    putLongArray("cookies", snapshot.cookies)
                    putInt("width", if (android.os.Process.is64Bit()) 8 else 4)
                    putInt("pass", ++rootPass); putBoolean("heapScan", deep)
                })
                check(response?.getBoolean("accepted") == true) { "ROOT 提取未接受请求" }
                transfer.awaitUpload()
                checkActive()
            } finally {
                // Keep DexFile owners and their loaders reachable through all native reads.
                java.lang.ref.Reference.reachabilityFence(snapshot)
            }
        }
        try {
            if (coordinator != null) { coordinator.linkToDeath(death, 0); linked = true }
            checkActive()
            val discovery = DexDiscovery.Session()
            // The manager already applies profile defaults when constructing this request.
            val activeLoading = request.getInt("mode") == 2
            report("通过 mCookie 提取当前已加载的 DEX")
            capture(discovery.snapshot(context, initial, stealth, false, ::checkActive),
                deep = strategy.heapScan && !activeLoading)
            if (activeLoading) {
                // One finite candidate list; no settling delay, stability rounds or rescanning timer.
                val invocationDeadline = minOf(deadline - FINAL_SCAN_RESERVE_MS, SystemClock.elapsedRealtime() + ACTIVE_BUDGET_MS)
                val prepareDeadline = minOf(invocationDeadline, SystemClock.elapsedRealtime() + PREPARE_BUDGET_MS)
                val owners = request.getStringArrayList("owners").orEmpty().filter(String::isNotBlank).distinct().take(256)
                val loaders = HostLoaders.snapshot(context, initial).filterIsInstance<dalvik.system.BaseDexClassLoader>()
                prepare@ for (loader in loaders) for (name in owners) {
                    checkActive()
                    if (invocation.stopped || SystemClock.elapsedRealtime() >= prepareDeadline) break@prepare
                    report("定向解析目标类：" + name)
                    invocation.prepare(name, loader, minOf(300L, prepareDeadline - SystemClock.elapsedRealtime()))
                }
                val queue = DexRefillQueue<DexDiscovery.Target>()
                queue.offer(loaders.flatMap { loader -> owners.map { DexDiscovery.Target(it, loader) } })
                val canCollect = !invocation.stopped && SystemClock.elapsedRealtime() < invocationDeadline
                if (canCollect) {
                    val memory = reader
                    val checkNames: () -> Unit = {
                        checkActive()
                        if (SystemClock.elapsedRealtime() >= invocationDeadline)
                            throw java.io.IOException("安全解析类名达到主动阶段时间预算")
                    }
                    val names = memory?.let { DexClassNames(it, checkNames) }
                    val readNames: ((DexDiscovery.Source) -> List<String>)? = if (memory == null || names == null) null else { source ->
                        if (SystemClock.elapsedRealtime() >= invocationDeadline) emptyList() else {
                            val found = LinkedHashSet<String>()
                            try {
                                DexMemory.Scanner(memory, checkNames, {}).scanCookies(source.cookies) { _, address, size ->
                                    found.addAll(names.read(address, size))
                                }
                            } catch (error: java.io.IOException) {
                                captureWarnings += "部分 DEX 类名未能安全解析，已保留被动结果：${error.message}"
                            }
                            found.toList()
                        }
                    }
                    queue.offer(discovery.snapshot(context, initial, stealth, true, ::checkActive, readNames).classes)
                    refill(queue, invocation, invocationDeadline, ::checkActive) { report(it) }
                }
                warning = when {
                    invocation.quarantined -> "主动执行已超时或中断，本进程不再执行新的构造调用；已保留被动结果"
                    invocation.failureLimitReached -> "主动调用多次异常，已停止发起新调用"
                    invocation.stopped -> "主动调用已停止，已保留已完成结果"
                    !canCollect || queue.hasPending() -> "主动调用达到时间预算，已保留已完成结果"
                    else -> null
                }
                report("补取主动加载后的 Dex")
                capture(discovery.snapshot(context, initial, stealth, false, ::checkActive), deep = strategy.heapScan)
            }
            val stats = transfer.status()
            val files = stats.getInt("files")
            val notes = ArrayList<String>()
            warning?.let(notes::add)
            notes.addAll(captureWarnings)
            if (activeLoading)
                notes.add("定向预解析成功 ${invocation.prepared} 次，构造完成 ${invocation.invoked} 次，跳过 ${invocation.skipped} 次，异常 ${invocation.failures} 次")
            if (transfer.skipped > 0) notes.add(transfer.skipped.toString() + " 个变化中或无效镜像已跳过")
            if (transfer.duplicates > 0) notes.add(transfer.duplicates.toString() + " 次重复传输已省略")
            val detail = if (files > 0) notes.joinToString("；") else
                (listOf("未发现可读 DEX（" + sourceCount + " 个 DexFile，" + cookieCount + " 个 cookie）。请进入目标功能页面，或启用深度扫描后重试；CompactDex 无法直接导出。") + notes).joinToString("；")
            checkActive()
            val receipt = checkNotNull(context.contentResolver.call(DumpProtocol.URI, "complete", token,
                Bundle().apply { putString("text", detail) })) { "管理器未确认本次提取，可能已取消或超时" }
            val received = receipt.getInt("files")
            DiagnosticLog.write("Dump", "管理器已接收 ${received} 个 DEX。$detail", if (received > 0) "INFO" else "WARN")
            DumpProgressUi.finish(token, if (received > 0) listOf("管理器已接收 ${received} 个 DEX", detail)
                .filter(String::isNotBlank).joinToString("\n") else detail, received, receipt.getLong("bytes"), success = received > 0)
        } catch (error: Throwable) {
            if (error is VirtualMachineError) throw error
            val detail = when {
                SystemClock.elapsedRealtime() >= deadline -> "提取已超时"
                control.cancelled.get() || error is InterruptedException -> "提取已取消"
                else -> error.message ?: error.javaClass.simpleName
            }
            val partial = transfer.lastStatus
            DiagnosticLog.write("Dump", "提取失败：" + detail, "ERROR")
            runCatching { context.contentResolver.call(DumpProtocol.URI, "failure", token, Bundle().apply { putString("error", detail) }) }
            DumpProgressUi.finish(token, "提取结束：" + detail, partial?.getInt("files") ?: 0, partial?.getLong("bytes") ?: 0L)
            if (error is ThreadDeath) throw error
        } finally {
            invocation.close()
            runCatching { reader?.close() }
            if (linked) runCatching { coordinator?.unlinkToDeath(death, 0) }
            cleanup.cancel(false)
        }
    }

    /**
     * Runs one constructor per class so an extract shell restores that class's CodeItem.
     *
     * All discovered candidates share one session budget; class loading is timed inside the worker.
     */
    private fun refill(queue: DexRefillQueue<DexDiscovery.Target>,
        invocation: DexActiveInvocation, deadline: Long,
        checkActive: () -> Unit, report: (String) -> Unit) {
        var attempts = 0
        while (!invocation.stopped && attempts < REFILL_SLICE && SystemClock.elapsedRealtime() < deadline) {
            checkActive()
            val target = queue.poll() ?: break
            attempts++
            invocation.invoke(target.name, target.loader, minOf(300L, deadline - SystemClock.elapsedRealtime()))
            if (attempts % 64 == 0) report("主动调用：已处理 $attempts 个候选，构造完成 ${invocation.invoked} 次")
        }
        DiagnosticLog.write("Dump", "主动调用：构造完成 ${invocation.invoked} 次，处理 $attempts 个候选" +
            if (invocation.stopped) "（已停止主动执行）" else "")
    }

    /**
     * Reflective field read.
     *
     * [value] is nullable on purpose: a host object graph is full of nulls, and a Kotlin `Any`
     * parameter does not carry a null check — `value.javaClass` on a null argument throws the
     * "invoke virtual method Object.getClass() on a null object reference" NPE instead of returning.
     */
    internal fun field(value: Any?, name: String): Any? {
        var type: Class<*>? = value?.javaClass ?: return null
        while (type != null) {
            try { return type.getDeclaredField(name).apply { isAccessible = true }.get(value) }
            catch (_: NoSuchFieldException) { type = type.superclass }
        }
        return null
    }

    /** Resolves the Activity that owns a window token, used by the progress window fallback. */
    internal fun activity(token: android.os.IBinder): android.app.Activity? = runCatching {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null) ?: return@runCatching null
        val records = field(thread, "mActivities") as? Map<*, *> ?: return@runCatching null
        records.values.filterNotNull().firstOrNull { field(it, "token") === token }
            ?.let { field(it, "activity") as? android.app.Activity }
    }.getOrNull()

    private const val REFILL_SLICE = 65_536
    private const val ACTIVE_BUDGET_MS = 25_000L
    private const val FINAL_SCAN_RESERVE_MS = 15_000L
    /** Slow fallback re-read of the request key, only used when a request channel exists. */
    private const val REQUEST_POLL_MS = 10_000L
    /** Shared ceiling for explicit class preparation. */
    private const val PREPARE_BUDGET_MS = 6000L
}
