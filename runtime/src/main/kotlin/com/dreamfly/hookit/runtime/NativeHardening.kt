package com.dreamfly.hookit.runtime

import android.content.Context
import com.dreamfly.hookit.core.HardeningMarks
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import com.dreamfly.hookit.core.StealthPolicy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Optional framework-native hooks; never load a library for an unselected/excluded host. */
internal object NativeHardening {
    private data class Selection(val mask: Int, val noFileTrace: Boolean,
        val moduleApk: String?, val hiddenPackages: Set<String>)
    private var selection: Selection? = null
    private class LoadHooks {
        val active = AtomicBoolean(false)
        val leases = ArrayList<HookLease>()
    }
    private var loadHooks: LoadHooks? = null
    private val refreshing = AtomicBoolean(false)
    @Volatile var failed = false
        private set

    /** Libraries loaded later (dex kits, detector SDKs) need their import slots redirected too. */
    @Synchronized fun hookLoads(backend: HookBackend, onFailure: (String, Throwable) -> Unit) {
        if (loadHooks != null) return
        val group = LoadHooks().also { loadHooks = it }
        val failures = ArrayList<Pair<String, Throwable>>()
        try {
            for (name in listOf("loadLibrary0", "load0")) {
                try {
                    val method = Runtime::class.java.getDeclaredMethod(name, Class::class.java, String::class.java)
                    group.leases += backend.installContext(method) { _, _, original ->
                        val result = original()
                        if (group.active.get()) refresh()
                        result
                    }
                } catch (error: Exception) { failures += "java.lang.Runtime.$name" to error }
                catch (error: LinkageError) { failures += "java.lang.Runtime.$name" to error }
            }
            group.active.set(true)
        } finally {
            // Own all handles before reporting errors; reporters may synchronously request teardown.
            if (group.leases.isEmpty()) loadHooks = null
        }
        failures.forEach { (target, error) -> runCatching { onFailure(target, error) } }
    }

    @Synchronized fun unhookLoads() {
        val group = loadHooks ?: return
        group.active.set(false)
        val iterator = group.leases.iterator()
        while (iterator.hasNext()) {
            val lease = iterator.next()
            // Preserve disabled handles after a failed removal so teardown can retry them.
            if (runCatching { lease.remove() }.isSuccess) iterator.remove()
        }
        if (group.leases.isEmpty()) loadHooks = null
    }

    private val lastStats = AtomicReference<String?>(null)

    /** Cheap re-scan of loaded modules; the native side only rewrites slots that changed. */
    fun refresh() {
        if (!NativeMemory.available || !refreshing.compareAndSet(false, true)) return
        try {
            runCatching { NativeMemory.refreshNativeHooks() }
            reportStats()
        } finally { refreshing.set(false) }
    }

    /** The counters show whether observer reads were actually rewritten; a zero or a rising
     * failure count explains a detector result better than any guess. */
    fun reportStats() {
        if (!NativeMemory.available) return
        val stats = runCatching { NativeMemory.hardeningStats() }.getOrNull() ?: return
        if (stats == lastStats.getAndSet(stats)) return
        // Diagnostics must not replace a successful Runtime.loadLibrary result with an exception.
        runCatching { com.dreamfly.hookit.platform.DiagnosticLog.write("Runtime", "底层对抗统计：$stats") }
    }

    @Synchronized fun reconcile(app: Context, moduleApk: String?, policy: StealthPolicy,
        onFailure: (Throwable) -> Unit) {
        try {
            val hidden = (HardeningMarks.hiddenByDefault + policy.hiddenPackages)
                .filterTo(LinkedHashSet()) { it != app.packageName }
            val next = Selection(policy.nativeMask, policy.noFileTrace, moduleApk, hidden)
            if (selection == next) return
            if (next.mask == 0) {
                if (NativeMemory.available) {
                    check(NativeMemory.configureHardening(0, emptyArray(), "", emptyArray()) == 0) { "无法停用 Native 对抗" }
                }
                selection = next
                failed = false
                return
            }
            check(!moduleApk.isNullOrBlank()) { "未提供模块 APK，无法加载 Native 对抗" }
            NativeMemory.load(moduleApk, if (policy.noFileTrace) null else app.cacheDir, policy)
            check(NativeMemory.available) { "原生库加载失败：${NativeMemory.failure.orEmpty()}" }
            // Built-in risky apps are hidden like the user's extras; the host itself never is.
            val applied = NativeMemory.configureHardening(next.mask, HardeningMarks.paths.toTypedArray(), moduleApk,
                hidden.toTypedArray())
            check(applied >= 0) { "Native Hook 初始化失败（$applied），${NativeMemory.nativeHookDiagnostics(false)}" }
            check(applied == next.mask) {
                "部分 Native Hook 未安装，已生效掩码=$applied，请求掩码=${next.mask}"
            }
            selection = next
            failed = false
            reportStats()
        } catch (error: Exception) { selection = null; failed = true; runCatching { onFailure(error) } }
        catch (error: LinkageError) { selection = null; failed = true; runCatching { onFailure(error) } }
    }

    /** Preserve the full kernel view for DEX capture, including nested calls and exceptional exits. */
    fun <T> unfiltered(block: () -> T): T {
        if (!NativeMemory.available) return block()
        return withBypass(NativeMemory::setHardeningBypass, block)
    }

    internal inline fun <T> withBypass(setBypass: (Boolean) -> Boolean, block: () -> T): T {
        val previous = setBypass(true)
        var failure: Throwable? = null
        return try { block() } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try { setBypass(previous) } catch (error: Throwable) {
                val original = failure
                if (original == null) throw error
                // Preserve the capture failure, including when cleanup throws the same object.
                if (original !== error) original.addSuppressed(error)
            }
        }
    }
}
