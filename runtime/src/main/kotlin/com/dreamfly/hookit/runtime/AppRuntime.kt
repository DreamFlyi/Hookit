package com.dreamfly.hookit.runtime

import android.content.Context
import com.dreamfly.hookit.core.*
import com.dreamfly.hookit.platform.DiagnosticLog
import com.dreamfly.hookit.platform.HostFingerprint
import com.dreamfly.hookit.platform.ReceiptProtocol
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
/** Each process has an independent instance; no DexKit dependency or scan executes here. */
object AppRuntime {
    private val started = RuntimeStartupGate()
    val engaged get() = subscription != null
    private val invalid = AtomicBoolean()
    private val worker = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, AliasNames.thread("Hookit-rules")).apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true; setKeepAliveTime(30, TimeUnit.SECONDS); allowCoreThreadTimeOut(true) }
    private var monitorFuture: ScheduledFuture<*>? = null
    private var installFuture: ScheduledFuture<*>? = null
    private var nativeRefreshFuture: ScheduledFuture<*>? = null
    private var nativeFallbackScanCount = 0
    private var nativeNextFallbackScanAt = 0L
    private val nativeFallbackDelaysMs = longArrayOf(5_000L, 10_000L, 15_000L, 30_000L)
    private val monitorCadence = RuleMonitorCadence()
    private var nextReceiptAt = 0L
    private var receiptRevision = -1L
    private var receiptState = ""
    private val engines = java.util.concurrent.CopyOnWriteArrayList<AppRuleEngine>()
    private val leases = mutableListOf<HookLease>()
    @Volatile private var subscription: AutoCloseable? = null
    private var hits = AtomicLong()
    private val failure = AtomicBoolean()
    private val hardeningFailure = AtomicBoolean()
    private val session = UUID.randomUUID().toString()
    @Volatile private var last: String? = null
    @Volatile private var profile: AppProfile? = null
    @Volatile private var state = "VALIDATING"
    private var installed = mutableSetOf<java.lang.reflect.Method>()
    private var helpersInstalled = false
    private var extensionMonitor: ExtensionMonitor? = null
    @Volatile private var advancedExtensions: AdvancedExtensionRuntime? = null
    private val presetInstances = java.util.concurrent.CopyOnWriteArrayList<PresetHooks>()
    private val refreshState = HookRefreshState()
    private val processName by lazy(LazyThreadSafetyMode.NONE) { HostProcess.name() }
    @Volatile private var readyToInstall = false
    @Volatile private var installNotBefore = 0L
    @Volatile private var presets: PresetHooks? = null
    @Volatile private var stealth = StealthPolicy.OFF
    @Volatile private var globalStealthOverride: AppStealth? = null
    @Volatile private var globalHiddenPackages: Set<String> = emptySet()
    @Volatile private var hardening: List<HookLease> = emptyList()
    private var hardeningFeatures: Set<StealthFeature>? = null
    @Volatile private var hardeningRemovalFailed = false
    private var nativeModuleApk: String? = null

    fun start(app: Context, loader: ClassLoader, backend: HookBackend, source: SnapshotSource,
        effective: AppProfile? = null, moduleApk: String? = null, hiddenPackages: Set<String> = emptySet(),
        initialProfile: AppProfile? = effective) {
        HostLoaders.add(loader)
        if (!started.begin {
            nativeModuleApk = moduleApk
            globalStealthOverride = effective?.stealth
            globalHiddenPackages = hiddenPackages
            // HostBootstrap has already decoded this snapshot. Apply only selected
            // environment hooks before returning to the host lifecycle, removing
            // the extra worker-queue window before a NativeActivity can sample.
            // No app rule/extension is installed or marked ready by this step.
            try {
                val initialPolicy = processStealthPolicy(app.packageName, processName, initialProfile,
                    globalStealthOverride, globalHiddenPackages)
                if (initialPolicy.hardening) applyStealthPolicy(app, backend, initialPolicy)
            } catch (error: Exception) { hardeningFailure.set(true); runCatching { hardeningFailed(error) } }
            catch (error: LinkageError) { hardeningFailure.set(true); runCatching { hardeningFailed(error) } }
            // Preparation failures must still reach the fresh configuration watch.
        }) return
        fun initialize(attempt: Int) {
            var retry = false
            try {
                val watch = RuntimeConfigWatch(source) { isActive ->
                    invalid.set(true); engines.forEach { it.disable() }; presetInstances.forEach { it.disable() }
                    advancedExtensions?.close()
                    worker.execute {
                        // An initial read can fail after a notification queued this work. The
                        // retry owns a new observation, so the failed one must not activate rules.
                        if (!isActive()) return@execute
                        try {
                            val next = source.read()
                            if (next == last && !invalid.get()) return@execute
                            invalidate()
                            last = next
                            activate(app, loader, backend, next, source)
                        }
                        catch (error: Exception) { configurationFailed(app, backend, "规则引擎初始化失败", error) }
                        catch (error: LinkageError) { configurationFailed(app, backend, "规则引擎初始化失败", error) }
                        finally { restartMonitor(app, loader, backend) }
                    }
                }
                last = watch.start()
                subscription = watch
                activate(app, loader, backend, last, source)
            } catch (error: Exception) {
                retry = subscription == null && attempt < 2
                configurationFailed(app, backend, "配置观察启动失败", error)
            } catch (error: LinkageError) {
                retry = subscription == null && attempt < 2
                configurationFailed(app, backend, "配置观察启动失败", error)
            }
            finally {
                restartMonitor(app, loader, backend)
                // A transient Binder/read failure before observation otherwise leaves started=true
                // forever. Retrying the watch is safe: a failed initial read unregisters its listener.
                if (retry) worker.schedule({ initialize(attempt + 1) }, 1, TimeUnit.SECONDS)
                else if (subscription == null) started.retry()
            }
        }
        // Fingerprint verification, rule installation and configuration observation stay
        // asynchronous. The fresh watch value supersedes the startup-only policy above.
        worker.execute { initialize(0) }
    }
    private fun activate(
        app: Context,
        loader: ClassLoader,
        backend: HookBackend,
        initial: String?,
        source: SnapshotSource,
    ) {
        val resolved = initial?.let { AdaptationPolicy.forced(ProfileCodec.decode(it)) }
        require(resolved == null || resolved.packageName == app.packageName)
        if (source.read() != initial) { invalidate(); return }
        if (profile?.revision != resolved?.revision) hits = AtomicLong()
        profile = resolved
        applyStealthPolicy(app, backend,
            processStealthPolicy(app.packageName, processName, resolved, globalStealthOverride, globalHiddenPackages))
        // Failed removals stay reachable. Do not layer new app rules over stale extension or
        // hardening hooks. Successfully installed hardening hooks are expected to remain active.
        if (leases.isNotEmpty() || hardeningRemovalFailed) {
            state = "RESTART_REQUIRED"
            if (resolved?.diagnostics == true && !stealth.quiet) {
                ReceiptProtocol.send(app, resolved.revision, session, state, hits.get())
            }
            return
        }
        if (resolved == null) {
            state = "WAITING_FOR_PROFILE"
            return
        }
        if (!resolved.enabled || !resolved.hasEnabledFeatures || !resolved.processAllowed(processName)) {
            state = "DISABLED"
            readyToInstall = false
            return
        }
        if (!resolved.forcePresets && resolved.fingerprint == null) {
            stale("配置缺少应用指纹")
            return
        }
        // Metadata validation throws when the installed version/signer differs; that is also a
        // stale profile and must reach the host adaptation prompt instead of the generic FAILED path.
        val verified = resolved.forcePresets || runCatching {
            val fingerprint = requireNotNull(resolved.fingerprint)
            (!stealth.noFileTrace && HostFingerprint.hasVerifiedCache(app, fingerprint)) ||
                HostFingerprint.matchesForRuntime(app, fingerprint, persistCache = !stealth.noFileTrace)
        }.getOrDefault(false)
        if (!verified) {
            stale("已安装应用与配置指纹不一致")
            return
        }
        if (source.read() != initial) { invalidate(); return }
        invalid.set(false)
        // A current fingerprint can still accompany a partially adapted preset. Wake the host
        // prompt without installing unresolved rules or changing the verification result.
        if (!resolved.forcePresets && resolved.rules.any {
                it.enabled && it.presetId != null && it.action != HookAction.PRESET_AUX && it.targetDescriptor == null
            }) RuntimeDump.requestAdaptation()
        installNotBefore = android.os.SystemClock.elapsedRealtime() + resolved.delayMs
        readyToInstall = true
        if (resolved.delayMs == 0) install(app, loader, backend, resolved, 0)
        else scheduleInstall(app, loader, backend, resolved, 0, resolved.delayMs.toLong())
    }

    private fun applyStealthPolicy(app: Context, backend: HookBackend, policy: StealthPolicy) {
        stealth = policy
        AliasNames.enable(threads = policy.hiddenThreads, library = policy.noFileTrace)
        DiagnosticLog.bind(app, policy)
        installHardening(app, backend)
    }

    private fun configurationFailed(app: Context, backend: HookBackend, label: String, error: Throwable) {
        invalidate("FAILED")
        profile = null
        applyStealthPolicy(app, backend, StealthPolicy.OFF)
        logInitializationFailure(label, error)
    }

    /** Every enabled feature depends on the fingerprint: presets, custom rules and extensions alike. */
    private fun stale(reason: String) {
        state = "STALE"; readyToInstall = false
        if (!stealth.quiet) DiagnosticLog.write("Runtime", "$reason，规则与扩展已暂停，已请求宿主内适配", "WARN")
        if (profile?.let { it.rules.any { rule -> rule.enabled } || it.activeExtensions.isNotEmpty() } == true)
            RuntimeDump.requestAdaptation()
    }

    /** Reconcile policy changes instead of leaving disabled features installed until process exit. */
    @Synchronized private fun installHardening(app: Context, backend: HookBackend) {
        val selected = stealth.features.intersect(StealthFeature.javaHookFeatures)
        if (hardeningFeatures != selected) hardeningFailure.set(false)
        // Reconcile native selection independently: optional features are intentionally
        // absent from proactiveDefaults and must still update when Java hooks stay unchanged.
        NativeHardening.reconcile(app, nativeModuleApk, stealth, ::hardeningFailed)
        // Independent of rule/fingerprint readiness: global-only or stealth-only
        // processes still need to consume deferred native load notifications.
        if (stealth.nativeMask != 0 && NativeMemory.available && nativeRefreshFuture == null) {
            nativeFallbackScanCount = 0
            nativeNextFallbackScanAt = 0L
            scheduleNativeRefresh()
        } else if (stealth.nativeMask == 0 || !NativeMemory.available) {
            nativeRefreshFuture?.cancel(false)
            nativeRefreshFuture = null
            nativeFallbackScanCount = 0
            nativeNextFallbackScanAt = 0L
        }
        Hardening.updatePolicy(stealth, app.packageName)
        if (hardeningFeatures == selected) return
        hardening = hardening.filter { lease ->
            runCatching { lease.remove() }.onFailure(::hardeningFailed).isFailure
        }
        if (hardening.isNotEmpty()) {
            // Keep failed registrations reachable for a later retry. Registering replacements
            // now would stack a second set over hooks that are still active.
            hardeningFailure.set(true)
            hardeningRemovalFailed = true
            hardeningFeatures = null
            return
        }
        hardeningRemovalFailed = false
        hardeningFeatures = null
        var installationFailed = false
        try {
            hardening = Hardening.install(backend, stealth, app.classLoader, hostPackage = app.packageName) { target, error ->
                hardeningFailure.set(true)
                installationFailed = true
                if (!stealth.quiet) RuntimeLog.write("隐蔽性 Hook 安装失败：$target (${error.javaClass.simpleName}: ${error.message})")
            }
            if (!installationFailed) hardeningFeatures = selected
        } catch (error: Exception) { hardeningFailure.set(true); hardeningFailed(error) }
        catch (error: LinkageError) { hardeningFailure.set(true); hardeningFailed(error) }
    }

    private fun scheduleNativeRefresh() {
        nativeRefreshFuture = worker.schedule({
            nativeRefreshFuture = null
            if (stealth.nativeMask == 0 || !NativeMemory.available) return@schedule
            val notificationsAvailable = runCatching { NativeMemory.nativeModuleNotificationsAvailable() }
                .getOrDefault(false)
            val now = android.os.SystemClock.elapsedRealtime()
            if (notificationsAvailable || now >= nativeNextFallbackScanAt) {
                NativeHardening.refreshPending()
                if (notificationsAvailable) {
                    nativeFallbackScanCount = 0
                    nativeNextFallbackScanAt = now
                } else {
                    val delay = nativeFallbackDelaysMs[nativeFallbackScanCount]
                    nativeFallbackScanCount = (nativeFallbackScanCount + 1)
                        .coerceAtMost(nativeFallbackDelaysMs.lastIndex)
                    nativeNextFallbackScanAt = now + delay
                }
            }
            if (stealth.nativeMask != 0 && NativeMemory.available) scheduleNativeRefresh()
        }, 1_000L, TimeUnit.MILLISECONDS)
    }

    private fun logInitializationFailure(label: String, error: Throwable) {
        if (!stealth.quiet) DiagnosticLog.write("Runtime", "$label：${error.javaClass.simpleName}: ${error.message}", "ERROR")
    }
    private fun hardeningFailed(error: Throwable) {
        if (!stealth.quiet) RuntimeLog.write("隐蔽性 Hook 初始化失败：${error.javaClass.simpleName}: ${error.message}")
    }

    private fun canMonitor(): Boolean = profile?.let {
        readyToInstall && !invalid.get() && it.enabled && it.hasEnabledFeatures &&
            it.processAllowed(processName)
    } == true

    /** Configuration is delivered by RuntimeConfigWatch; no timer for disabled/unconfigured hosts. */
    private fun restartMonitor(app: Context, loader: ClassLoader, backend: HookBackend) {
        monitorFuture?.cancel(false)
        monitorFuture = null
        monitorCadence.reset()
        if (canMonitor()) scheduleMonitor(app, loader, backend, 2_000)
    }

    private fun scheduleMonitor(app: Context, loader: ClassLoader, backend: HookBackend, delay: Long) {
        monitorFuture = worker.schedule({
            monitorFuture = null
            if (!canMonitor()) return@schedule
            var progressed = false
            try {
                val config = profile ?: return@schedule
                if (config.rules.any { it.enabled } && android.os.SystemClock.elapsedRealtime() >= installNotBefore) {
                    val candidates = HostLoaders.snapshot(app, loader)
                    if (refreshState.needsRefresh(candidates)) {
                        val previous = installed.size
                        install(app, loader, backend, config, config.retryCount, candidates)
                        progressed = installed.size > previous
                    }
                }
                if (config.extensionSettings.records.enabled) extensionMonitor?.drain()?.forEach { (feature, line) ->
                    if (!invalid.get() && !stealth.quiet) DiagnosticLog.write(feature.logCategory, line, extension = feature, profileRevision = config.revision)
                }
                advancedExtensions?.recorder?.drain()?.forEach { (feature, line) ->
                    if (!invalid.get() && !stealth.quiet) DiagnosticLog.write(feature.logCategory, line, extension = feature,
                        maxChars = config.extensionSettings.records.maxChars, profileRevision = config.revision)
                }
                if (failure.get() || hardeningFailure.get() || NativeHardening.failed) state = "RULE_FAILURE"
                // A 30-second heartbeat keeps the manager's 60-second receipt freshness window.
                val now = android.os.SystemClock.elapsedRealtime()
                if (config.diagnostics && !stealth.quiet &&
                    (now >= nextReceiptAt || receiptRevision != config.revision || receiptState != state)) {
                    ReceiptProtocol.send(app, config.revision, session, state, hits.get())
                    nextReceiptAt = now + 30_000
                    receiptRevision = config.revision; receiptState = state
                }
            } catch (_: Exception) { invalidate("FAILED") }
            catch (_: LinkageError) { invalidate("FAILED") }
            if (canMonitor()) scheduleMonitor(app, loader, backend,
                if (profile?.let { it.activeExtensions.isNotEmpty() && it.extensionSettings.records.enabled } == true) 1000
                else monitorCadence.next(progressed))
        }, delay, TimeUnit.MILLISECONDS)
    }
    private fun scheduleInstall(app: Context, loader: ClassLoader, backend: HookBackend,
        config: AppProfile, attempt: Int, delay: Long) {
        installFuture?.cancel(false)
        installFuture = worker.schedule({
            installFuture = null
            install(app, loader, backend, config, attempt)
        }, delay, TimeUnit.MILLISECONDS)
    }

    @Synchronized private fun install(app: Context, loader: ClassLoader, backend: HookBackend, config: AppProfile, attempt: Int,
        knownLoaders: List<ClassLoader>? = null) {
        if (!readyToInstall || invalid.get() || profile !== config) return
        if (config.activeExtensions.isNotEmpty() && extensionMonitor == null) {
            val advanced = AdvancedExtensionRuntime(app, config, { !invalid.get() },
                { !stealth.quiet && !DiagnosticLog.quiet }) { feature, label ->
                failure.set(true)
                if (!stealth.quiet) DiagnosticLog.write(feature.logCategory, "扩展注册/执行失败：$label", "WARN", extension = feature)
            }
            advancedExtensions = advanced
            val behaviorHandles = try {
                advanced.install(backend, loader)
            } catch (error: RetainedHookInstallFailure) {
                leases += error.retained
                readyToInstall = false
                failure.set(true)
                state = "RESTART_REQUIRED"
                if (!stealth.quiet) DiagnosticLog.write("Runtime",
                    "高级扩展 Hook 无法卸载，规则已暂停，请重启宿主。", "ERROR")
                return
            }
            leases += behaviorHandles
            helpersInstalled = behaviorHandles.isNotEmpty()
            val monitor = ExtensionMonitor(config.activeExtensions, config.extensionAlgorithms, advanced.recorder, config.extensionSettings.content) {
                !invalid.get() && !stealth.quiet && !DiagnosticLog.quiet && config.extensionSettings.records.enabled
            }
            extensionMonitor = monitor
            val rejected = mutableMapOf<CustomExtension, MutableSet<String>>()
            val handles = monitor.install(backend) { feature, label -> rejected.getOrPut(feature) { linkedSetOf() }.add(label) }
            leases += handles
            helpersInstalled = helpersInstalled || handles.isNotEmpty()
            for ((feature, methods) in rejected) {
                failure.set(true)
                if (!stealth.quiet) DiagnosticLog.write(feature.logCategory,
                    "部分监听方法注册失败：" + methods.joinToString(), "WARN", extension = feature)
            }
        }
        if (config.rules.none { it.enabled }) {
            state = if (helpersInstalled) "INSTALL_REQUESTED" else "FAILED"
            if (!helpersInstalled && !stealth.quiet) DiagnosticLog.write("Runtime", "高级扩展或辅助 Hook 均未注册成功", "ERROR")
            return
        }
        val candidates = knownLoaders ?: HostLoaders.snapshot(app, loader)
        val shared = presets ?: PresetHooks(config, loader) { failure.set(true) }.also { created ->
            presets = created
            presetInstances += created
            try {
                val helpers = created.installHelpers(backend)
                leases += helpers
                helpersInstalled = helpersInstalled || helpers.isNotEmpty()
            }
            catch (_: Exception) { failure.set(true) }
            catch (_: LinkageError) { failure.set(true) }
        }
        var waiting = false
        try {
            val helpers = shared.installSocialHelpers(backend, candidates)
            leases += helpers.leases
            helpersInstalled = helpersInstalled || helpers.leases.isNotEmpty()
            waiting = helpers.waiting
        } catch (_: Exception) { failure.set(true) }
        catch (_: LinkageError) { failure.set(true) }
        for ((descriptor, rules) in config.rules.filter { it.enabled && it.action != HookAction.PRESET_AUX }.groupBy { it.targetDescriptor }) {
            if (descriptor == null) continue
            var resolved = false
            for (candidate in candidates) {
                try {
                    val crossVersion = PresetCatalog.find(config.packageName)?.versionCode != config.fingerprint?.versionCode
                    val method = MethodResolver.resolve(rules.first(), candidate, crossVersion)
                    if (method in installed) { resolved = true; continue }
                    val localPresets = PresetHooks(config, method.declaringClass.classLoader ?: candidate, sharedHelpers = shared) { failure.set(true) }
                    val engine = AppRuleEngine(rules, log = { rule, text ->
                        RuntimeLog.write(text, ruleId = rule.id.takeIf { rule.presetId == null })
                    },
                        logEnabled = { !com.dreamfly.hookit.platform.DiagnosticLog.quiet }) { failure.set(true) }
                    // An old callback can outlive removal or complete across a configuration change.
                    val revisionHits = hits
                    val lease = backend.installContext(method) { instance, args, original ->
                        if (invalid.get() || profile !== config) return@installContext original()
                        revisionHits.incrementAndGet()
                        engine.invoke(args, preset = { rule, callArgs, proceed ->
                            localPresets.invoke(rule, instance, callArgs, proceed)
                        }, original = original)
                    }
                    presetInstances += localPresets
                    engines += engine
                    leases += lease; installed += method
                    resolved = true
                    if (invalid.get()) engine.disable()
                } catch (_: ClassNotFoundException) { }
                catch (_: NoClassDefFoundError) { }
                catch (_: NoSuchMethodException) { }
                catch (_: Exception) { failure.set(true) }
                catch (_: LinkageError) { failure.set(true) }
            }
            if (!resolved) waiting = true
        }
        if (config.rules.any { it.enabled && it.descriptor == null && it.action != HookAction.PRESET_AUX }) failure.set(true)
        refreshState.record(candidates, waiting)
        state = if (installed.isEmpty() && !helpersInstalled) "FAILED" else "INSTALL_REQUESTED"
        if (waiting && attempt < config.retryCount) scheduleInstall(app, loader, backend, config, attempt + 1, 1_000)
        // The adaptive monitor discovers new loaders and retries missing targets at up to 30 seconds.
        // It never executes inside a host class-loading callback or its lock.
    }

    @Synchronized private fun invalidate(nextState: String = "RESTART_REQUIRED") {
        monitorFuture?.cancel(false); monitorFuture = null
        installFuture?.cancel(false); installFuture = null
        invalid.set(true); engines.forEach { it.disable() }
        readyToInstall = false
        presetInstances.forEach { it.disable() }
        advancedExtensions?.close()
        advancedExtensions = null
        extensionMonitor?.disable()
        extensionMonitor = null
        removeDisabledHooks(leases)
        engines.clear()
        presetInstances.clear()
        presets = null
        installed.clear()
        helpersInstalled = false
        failure.set(false)
        refreshState.reset()
        state = if (leases.isEmpty()) nextState else "RESTART_REQUIRED"
        if (leases.isNotEmpty() && !stealth.quiet) {
            DiagnosticLog.write("Runtime", "仍有 ${leases.size} 个旧 Hook 未能卸载，规则已暂停。请重启宿主。", "WARN")
        }
    }
}

internal fun processStealthPolicy(packageName: String, processName: String, profile: AppProfile?,
    global: AppStealth?, hiddenPackages: Set<String>): StealthPolicy {
    val allowed = if (profile == null) processName == packageName || processName.startsWith("$packageName:")
        else profile.packageName == packageName && profile.processAllowed(processName)
    if (!allowed) return StealthPolicy.OFF
    val settings = global ?: profile?.takeIf { it.enabled }?.stealth ?: return StealthPolicy.OFF
    return StealthPolicy.of(settings, hiddenPackages)
}

/** The caller has disabled these callbacks. Keep failed handles so a later shutdown can retry. */
internal fun removeDisabledHooks(leases: MutableList<HookLease>) {
    leases.removeAll { lease -> runCatching { lease.remove() }.isSuccess }
}
