package com.dreamfly.hookit.entry

import android.app.Application
import android.content.Context
import com.dreamfly.hookit.adapter.lsposed.HostFramework
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppStealth
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import com.dreamfly.hookit.core.ProfileCodec
import com.dreamfly.hookit.core.StealthPolicy
import com.dreamfly.hookit.runtime.AppRuntime
import com.dreamfly.hookit.runtime.HostLoaders
import com.dreamfly.hookit.runtime.NativeHookDiagnostics
import com.dreamfly.hookit.runtime.RuntimeDump
import com.dreamfly.hookit.runtime.RuntimeLog
import com.dreamfly.hookit.platform.DiagnosticLog

/**
 * 规则安装与 Dex 提取的统一启动点。
 *
 * 壳应用（`s.h.e.l.l` / 爱加密这一类，表现为 `android:name="s.h.e.l.l.S"` 与
 * `appComponentFactory="s.h.e.l.l.A"`）用自己的 Application 和组件工厂接管启动，
 * `Application.attachBaseContext` / `onCreate` 的回调不保证按框架预期到达。回调没来，
 * 提取会话就永远不启动：管理器停在「等待宿主」，宿主里也不会出现进度窗。
 *
 * 所以除了正常回调，还会起一个兜底线程：直接从 `ActivityThread.mInitialApplication`
 * 取 Application，拿到就补一次同样幂等的启动。两次启动都走 [AppRuntime] / [RuntimeDump]
 * 内部的 CAS；两边就绪后的重复回调只补充 ClassLoader，不再读取配置。
 */
internal object HostBootstrap {
    private val fallbackStarted = java.util.concurrent.atomic.AtomicBoolean()
    private val attachInProgress = java.util.concurrent.atomic.AtomicBoolean()
    private val attachAgain = java.util.concurrent.atomic.AtomicBoolean()
    private val channelWarned = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var pendingApp: Context? = null
    @Volatile private var pendingLoader: ClassLoader? = null
    @Volatile private var pendingModuleApk: String? = null
    @Volatile private var activityThreadMethod: java.lang.reflect.Method? = null
    @Volatile private var initialApplicationField: java.lang.reflect.Field? = null
    private val backend = object : HookBackend {
        override fun install(method: java.lang.reflect.Method,
            interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease =
            installContext(method) { _, args, original -> interceptor(args, original) }

        override fun installContext(method: java.lang.reflect.Method,
            interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease =
            HostFramework.installContext(method, interceptor)

        override fun blockConstructor(constructor: java.lang.reflect.Constructor<*>, thread: Thread): HookLease =
            HostFramework.blockConstructor(constructor, thread)
    }

    fun attach(app: Context, loader: ClassLoader, moduleApk: String) {
        if (app.packageName == Contract.MANAGER_PACKAGE || app.packageName == "android") return
        // Packers can replace the loader between attachBaseContext and onCreate. Retain that
        // discovery even after both runtimes have registered their process-wide observers.
        HostLoaders.add(loader)
        pendingApp = app
        pendingLoader = loader
        pendingModuleApk = moduleApk
        if (AppRuntime.engaged && RuntimeDump.engaged) return
        // attachBaseContext, onCreate, and the fallback worker may arrive together. Only one
        // caller should decode remote preferences and initialize the process runtimes at a time.
        // Preserve one coalesced retry so a framework-ready signal cannot be lost at this boundary.
        if (!attachInProgress.compareAndSet(false, true)) {
            attachAgain.set(true)
            return
        }
        try {
            if (AppRuntime.engaged && RuntimeDump.engaged) return
            if (app.packageName == Contract.DEMO_PACKAGE) {
                runCatching { NativeHookDiagnostics.bindDemo(loader, moduleApk) }
                    .onFailure { RuntimeLog.write("演示宿主 Native Hook 自检入口绑定失败：${it.message}") }
            }
            val source = runCatching { HostFramework.source(app.packageName) }.getOrNull()
            // The extraction session needs the per-app Dump and stealth policy. Decoding the stored
            // profile here is a checksummed string read, and a failure simply means "use defaults".
            val profile = runCatching { source?.read()?.let(ProfileCodec::decode) }.getOrNull()
                ?.takeIf { it.packageName == app.packageName }
            val global = runCatching { HostFramework.globalStealth() }.getOrNull()
            val effective = profile?.let { it.copy(stealth = global?.appStealth(app.packageName) ?: it.stealth) }
            val runtimeConfig = effective ?: global?.appStealth(app.packageName)?.let {
                AppProfile(app.packageName, stealth = it)
            }
            // Rule installation and the extraction session are independent: a throw from either
            // bootstrap used to abort the whole lifecycle callback, leaving the host looking like
            // it never started (rules dead, "等待宿主" forever, no scan dialog). Isolate them.
            // AppRuntime retains this argument as a process-wide global override. Without a global
            // policy it must decode each fresh per-app profile, rather than freezing its startup
            // stealth settings and ignoring subsequent updates from the configuration observer.
            val globalRuntimeConfig = runtimeConfig.takeIf { global != null }
            DiagnosticLog.bind(app, StealthPolicy.of(runtimeConfig?.stealth ?: global?.appStealth(app.packageName) ?: AppStealth()))
            runCatching { source?.let { AppRuntime.start(app, loader, backend, it, globalRuntimeConfig, moduleApk,
                global?.hiddenPackages.orEmpty(), initialProfile = profile) } }
                .onFailure { RuntimeLog.write("规则引擎启动失败：${it.javaClass.simpleName}: ${it.message}") }
            runCatching {
                val requests = HostFramework.dumpRequests(app.packageName)
                if (requests == null && channelWarned.compareAndSet(false, true))
                    RuntimeLog.write("远程配置通道尚未就绪，Dump 请求将在通道可用后读取", "WARN")
                RuntimeDump.start(app, loader, moduleApk, runtimeConfig, requests) {
                    HostFramework.dumpRequests(app.packageName)
                }
            }.onFailure { RuntimeLog.write("Dump 会话启动失败：${it.javaClass.simpleName}: ${it.message}") }
        } finally {
            attachInProgress.set(false)
            if (attachAgain.getAndSet(false)) {
                val retryApp = pendingApp
                val retryLoader = pendingLoader
                val retryModuleApk = pendingModuleApk
                if (retryApp != null && retryLoader != null && retryModuleApk != null &&
                    !(AppRuntime.engaged && RuntimeDump.engaged)) {
                    attach(retryApp, retryLoader, retryModuleApk)
                }
            }
        }
    }

    /** Bounded fallback for hosts whose Application lifecycle never reaches the module callback. */
    fun fallback(moduleApk: String) {
        pendingModuleApk = moduleApk
        if (!fallbackStarted.compareAndSet(false, true)) return
        val thread = Thread({
            var attached = false
            val deadline = android.os.SystemClock.elapsedRealtime() + 90_000L
            var delayMs = 1_000L
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                if (AppRuntime.engaged && RuntimeDump.engaged) return@Thread
                val app = currentApplication()
                if (app != null) {
                    val loader = app.classLoader
                    if (loader == null) {
                        // A shell Application can expose a null ClassLoader until its real app is bound.
                        // Never exit here: the next iteration may see the bound loader.
                        if (!attached) {
                            attached = true
                            RuntimeLog.write("宿主 Application 已就绪但 ClassLoader 为空，继续等待：${app.javaClass.name}")
                        }
                    } else {
                        if (!attached) {
                            attached = true
                            RuntimeLog.write("通过 ApplicationThread 兜底启动宿主运行时：${app.javaClass.name}")
                        }
                        runCatching { attach(app, loader, moduleApk) }
                        // A Dump loop can start before the profile channel is readable. Keep the
                        // fallback until both runtimes own their startup; otherwise a transient
                        // source() failure can leave rules uninitialized for this process forever.
                        if (AppRuntime.engaged && RuntimeDump.engaged) return@Thread
                    }
                }
                val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                if (remaining <= 0L) break
                try {
                    Thread.sleep(minOf(delayMs, remaining))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@Thread
                }
                delayMs = (delayMs * 2).coerceAtMost(12_000L)
            }
            RuntimeLog.write("90 秒内未取得宿主 Application 或远程配置通道，DEX 提取可能无法启动")
        }, "Hookit-bootstrap")
        thread.isDaemon = true
        thread.start()
    }

    /** The framework handle can arrive after lifecycle registration, so retry immediately then. */
    fun frameworkReady() {
        val moduleApk = pendingModuleApk ?: return
        val app = currentApplication() ?: return
        app.classLoader?.let { attach(app, it, moduleApk) }
    }

    private fun currentApplication(): Application? = runCatching {
        // Cache successful framework member lookups, but retry failures: hidden-API access can
        // become available after the hook framework finishes attaching to an early shell process.
        val method = activityThreadMethod ?: Class.forName("android.app.ActivityThread")
            .getDeclaredMethod("currentActivityThread").also { activityThreadMethod = it }
        val thread = method.invoke(null) ?: return@runCatching null
        val field = initialApplicationField ?: field(thread.javaClass, "mInitialApplication")
            ?.also { initialApplicationField = it } ?: return@runCatching null
        field.get(thread) as? Application
    }.getOrNull()

    private fun field(initial: Class<*>, name: String): java.lang.reflect.Field? {
        var type: Class<*>? = initial
        while (type != null) {
            try {
                return type.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            }
        }
        return null
    }
}
