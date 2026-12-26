package com.dreamfly.hookit.runtime

import android.content.Context
import com.dreamfly.hookit.core.HardeningMarks
import com.dreamfly.hookit.core.StealthPolicy
import java.util.concurrent.atomic.AtomicReference

/** Optional framework-native hooks; never load a library for an unselected/excluded host. */
internal object NativeHardening {
    private data class Selection(val mask: Int, val noFileTrace: Boolean,
        val moduleApk: String?, val hiddenPackages: Set<String>)
    private var selection: Selection? = null
    @Volatile var failed = false
        private set
    private val lastStats = AtomicReference<String?>(null)
    private val refreshLoop = NativeRefreshLoop(
        available = { NativeMemory.available },
        notifications = { NativeMemory.nativeModuleNotificationsAvailable() },
        refresh = { force -> NativeMemory.refreshPendingNativeHooks(force) },
        report = { reportStats() },
        onFailure = { status ->
            failed = true
            com.dreamfly.hookit.platform.DiagnosticLog.write("Runtime",
                "Native 加载刷新已停止（$status），请重启宿主后复测", "WARN")
        },
    )

    /** Reuse the worker without adding ART hooks for Runtime.load0/loadLibrary0. */
    fun refreshPending() = refreshLoop.tick()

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
                refreshLoop.reset()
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
            refreshLoop.reset()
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
