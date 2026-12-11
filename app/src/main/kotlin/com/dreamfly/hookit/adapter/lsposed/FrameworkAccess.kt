package com.dreamfly.hookit.adapter.lsposed

import android.content.SharedPreferences
import com.dreamfly.hookit.core.*
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit

data class FrameworkStatus(
    val connected: Boolean,
    val description: String,
    val canSync: Boolean,
    val frameworkName: String = "",
    val frameworkVersion: String = "",
    val apiVersion: Int = 0,
    val scope: Set<String> = emptySet(),
    val checking: Boolean = false,
)

/** Management process only. No Yuki module Application is initialized here. */
object FrameworkAccess {
    @Volatile private var service: XposedService? = null
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<(FrameworkStatus) -> Unit>()
    private val events = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    @Volatile private var current = FrameworkStatus(false, "等待框架连接", false, checking = true)
    private val initializationRequested = AtomicBoolean(false)
    fun observe(listener: (FrameworkStatus) -> Unit): AutoCloseable {
        listeners.add(listener)
        listener(current)
        if (initializationRequested.compareAndSet(false, true)) {
            events.execute {
                runCatching { initialize() }.onFailure {
                    initializationRequested.set(false)
                    current = FrameworkStatus(false, "框架服务注册失败", false)
                    listeners.forEach { observer -> runCatching { observer(current) } }
                }
            }
        }
        return AutoCloseable { listeners.remove(listener) }
    }
    private fun publish() {
        events.execute {
            current = readStatus()
            listeners.forEach { runCatching { it(current) } }
        }
    }
    private var registered = false
    @Synchronized fun initialize() {
        if (registered) return
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(value: XposedService) = synchronized(this@FrameworkAccess) {
                service = value
                publish()
            }
            override fun onServiceDied(value: XposedService) = synchronized(this@FrameworkAccess) {
                // The old Binder's death may arrive while its replacement is binding. Keep the
                // identity check and clear atomic so it cannot discard the replacement service.
                if (service === value) {
                    service = null
                    publish()
                }
            }
        })
        registered = true
        // A missing framework never binds. Give the initial asynchronous connection a bounded
        // grace period, while a real bind, registration failure or Binder death resolves immediately.
        events.schedule({ if (current.checking) publish() }, 3, TimeUnit.SECONDS)
    }
    fun status(): FrameworkStatus = current
    /** Refresh scope information when the management UI becomes visible. */
    fun refresh() {
        if (service == null) return
        publish()
    }
    private fun readStatus(): FrameworkStatus = try {
        val s = service
        if (s == null) FrameworkStatus(false, "尚未连接框架；请在 LSPosed 启用 Hookit", false)
        else FrameworkStatus(
            connected = true,
            description = "${s.frameworkName} ${s.frameworkVersion} · API ${s.apiVersion}",
            canSync = s.apiVersion >= 102 && s.frameworkProperties and XposedService.PROP_CAP_REMOTE != 0L,
            frameworkName = s.frameworkName,
            frameworkVersion = s.frameworkVersion,
            apiVersion = s.apiVersion,
            scope = s.scope.toSet(),
        )
    } catch (_: Exception) { FrameworkStatus(false, "框架连接已中断", false) }

    fun sync(profile: AppProfile) {
        check(status().canSync) { "框架未连接或不支持 API 102 远程配置" }
        val s = checkNotNull(service)
        check(profile.packageName in s.scope) { "请在 LSPosed 中把此应用加入 Hookit 作用域" }
        val prefs = s.getRemotePreferences(ProfileCodec.group(profile.packageName))
        val encoded = ProfileCodec.encode(profile)
        check(prefs.edit().putString(Contract.SNAPSHOT_KEY, encoded).commit()) { "配置同步失败" }
        check(prefs.getString(Contract.SNAPSHOT_KEY, null) == encoded) { "配置同步未确认" }
    }
    @Synchronized fun publishDumpRequest(packageName: String, signal: DumpRequestSignal) {
        check(status().canSync) { "框架未连接，无法通知宿主 Dump 请求" }
        val s = checkNotNull(service)
        check(packageName in s.scope) { "请在 LSPosed 中启用目标应用作用域" }
        val prefs = s.getRemotePreferences(ProfileCodec.group(packageName))
        check(prefs.edit().putString(Contract.DUMP_REQUEST_KEY, signal.encode()).commit()) { "Dump 请求通知失败" }
    }

    @Synchronized fun clearDumpRequest(packageName: String, token: String) {
        val prefs = service?.getRemotePreferences(ProfileCodec.group(packageName)) ?: return
        if (prefs.getString(Contract.DUMP_REQUEST_KEY, null)?.substringBefore(':') == token) {
            check(prefs.edit().remove(Contract.DUMP_REQUEST_KEY).commit()) { "清理 Dump 通知失败" }
        }
    }

    fun syncGlobalStealth(settings: GlobalStealthSettings) {
        check(status().canSync) { "框架未连接或不支持 API 102 远程配置" }
        val prefs = checkNotNull(service).getRemotePreferences(Contract.GLOBAL_STEALTH_GROUP)
        val encoded = GlobalStealthCodec.encode(settings)
        check(prefs.edit().putString(Contract.GLOBAL_STEALTH_KEY, encoded).commit()) { "隐蔽性配置同步失败" }
        check(prefs.getString(Contract.GLOBAL_STEALTH_KEY, null) == encoded) { "隐蔽性配置同步未确认" }
    }
    fun requestScope(packages: Collection<String>, callback: (approved: List<String>?, error: String?) -> Unit) {
        val current = service ?: run { callback(null, "框架服务不可用"); return }
        val completed = AtomicBoolean(false)
        fun complete(approved: List<String>?, error: String?) {
            if (completed.compareAndSet(false, true)) callback(approved, error)
        }
        try {
            // Scope is a Binder read. Fetch it once and handle a disconnected service through the
            // same completion path as a rejected request, rather than escaping the worker/UI call.
            val existing = current.scope.toSet()
            val requested = packages.distinct()
            val pending = requested.filterNot { it in existing }
            if (pending.isEmpty()) { complete(requested, null); return }
            current.requestScope(pending, object : XposedService.OnScopeEventListener {
                override fun onScopeRequestApproved(approved: List<String>) =
                    complete(requested.filter { it in existing || it in approved }, null)
                override fun onScopeRequestFailed(message: String) = complete(null, message)
            })
        } catch (error: Exception) { complete(null, error.message ?: "框架作用域请求失败") }
    }
}

/** Host process only. The API object never escapes this adapter. */
object HostFramework {
    @Volatile private var apiHandle: XposedInterface? = null
    fun attach(api: XposedInterface) {
        apiHandle = api
    }
    fun installContext(method: java.lang.reflect.Method,
        interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
        HookTargetPolicy.validate(method)
        // YukiHook 1.5 logs registration failures and still returns a group handle. The API102
        // handle is returned only after registration succeeds, so callers can retry failed targets.
        val handle = try {
            checkNotNull(apiHandle) { "框架尚未连接" }.hook(method)
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val arguments = chain.args.toTypedArray()
                    interceptor(chain.thisObject, arguments) { chain.proceed(arguments) }
                }
        } catch (error: HookFailedError) {
            // This is a framework registration error, not a VM-fatal failure. Keep the original
            // cause while presenting it to the runtime's per-target recovery as an exception.
            throw IllegalStateException("框架拒绝 Hook：${method.declaringClass.name}.${method.name}", error)
        }
        return HookLease { handle.unhook() }
    }
    fun blockConstructor(constructor: java.lang.reflect.Constructor<*>, thread: Thread): HookLease {
        val handle = try {
            checkNotNull(apiHandle) { "框架尚未连接" }.hook(constructor)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    if (Thread.currentThread() === thread) throw ConstructorInvocationBlocked()
                    chain.proceed()
                }
        } catch (error: HookFailedError) {
            throw IllegalStateException("框架拒绝构造器 Hook：${constructor.declaringClass.name}", error)
        }
        return HookLease { handle.unhook() }
    }
    fun source(packageName: String): SnapshotSource? = preferenceSource(packageName, Contract.SNAPSHOT_KEY)
    fun dumpRequests(packageName: String): SnapshotSource? = preferenceSource(packageName, Contract.DUMP_REQUEST_KEY)

    private fun preferenceSource(packageName: String, preferenceKey: String): SnapshotSource? {
        val api = apiHandle ?: return null
        if (api.frameworkProperties and XposedInterface.PROP_CAP_REMOTE == 0L) return null
        val prefs = api.getRemotePreferences(ProfileCodec.group(packageName))
        return object : SnapshotSource {
            override fun read() = prefs.getString(preferenceKey, null)
            override fun observe(onChanged: () -> Unit): AutoCloseable {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == null || key == preferenceKey) onChanged() }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                return AutoCloseable { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
        }
    }
    fun globalStealth(): GlobalStealthSettings? = runCatching {
        val api = apiHandle ?: return null
        if (api.frameworkProperties and XposedInterface.PROP_CAP_REMOTE == 0L) return null
        api.getRemotePreferences(Contract.GLOBAL_STEALTH_GROUP)
            .getString(Contract.GLOBAL_STEALTH_KEY, null)?.let(GlobalStealthCodec::decode)
    }.getOrNull()
}
