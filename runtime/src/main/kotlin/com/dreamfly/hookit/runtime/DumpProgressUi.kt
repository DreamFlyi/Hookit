package com.dreamfly.hookit.runtime

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import com.dreamfly.hookit.core.AliasNames
import com.dreamfly.hookit.platform.DiagnosticLog
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live DEX transfer feedback inside the host window. Uses the resumed Activity window, so no
 * overlay permission, no module resources and no notification channel are required.
 *
 * The host process may have no Activity for a long time (splash, splash-less login, foreground
 * service, secondary process). The previous revision relied on Activity lifecycle callbacks and
 * a single one-shot retry, so a request that started before the first `onActivityResumed` never
 * became visible. Window discovery now uses bounded retries plus Activity lifecycle callbacks;
 * an already visible window is updated only when progress changes.
 */
internal object DumpProgressUi {
    private val sources =
        listOf("Activity的生命周期回调", "ActivityThread.mActivities", "ActivityThread.mLaunchingActivities", "当前焦点窗口", "框架 onResume 回调")

    private data class State(val token: String, val text: String, val done: Int, val total: Int,
        val files: Int, val bytes: Long, val terminal: Boolean, val cancel: (() -> Unit)?, val extra: (() -> Unit)?,
        val title: String = "Dex Extract", val primaryLabel: String = "继续扫描",
        val secondary: (() -> Unit)? = null, val ready: Boolean = false,
        val adaptation: Boolean = false, val success: Boolean = false,
        val dismissLabel: String? = null, val suppress: (() -> Unit)? = null)

    private val main = Handler(Looper.getMainLooper())
    private val actions = Executors.newSingleThreadExecutor { Thread(it, AliasNames.thread("Hookit-dump-ui")).apply { isDaemon = true } }
    private val lifecycleRegistered = AtomicBoolean()

    private var activity = WeakReference<Activity>(null)
    @Volatile private var state: State? = null
    private var dismissed: String? = null
    private var dialog: HostTaskDialog? = null

    private var polling = false
    private var attempts = 0
    private var failures = 0
    private var reported = false
    private var lastSource: String? = null
    private val poll = Runnable { tick() }

    fun register(context: Context) {
        val app = (context.applicationContext ?: context) as? Application
        if (app == null) {
            DiagnosticLog.write("Dump", "无法获取 Application，改用轮询方式查找 Activity", "WARN")
        } else if (lifecycleRegistered.compareAndSet(false, true)) {
            runCatching { app.registerActivityLifecycleCallbacks(Callbacks) }
                .onFailure {
                    lifecycleRegistered.set(false)
                    DiagnosticLog.write("Dump", "注册 Activity 生命周期失败：${it.javaClass.simpleName}", "WARN")
                }
        }
        main.post { startPolling() }
    }

    private object Callbacks : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(value: Activity) { attempts = 0; adopt(value, "Activity的生命周期回调"); startPolling() }
        override fun onActivityPaused(value: Activity) { release(value) }
        override fun onActivityDestroyed(value: Activity) { release(value) }
        override fun onActivityCreated(value: Activity, saved: Bundle?) {}
        override fun onActivityStarted(value: Activity) {}
        override fun onActivityStopped(value: Activity) {}
        override fun onActivitySaveInstanceState(value: Activity, saved: Bundle) {}
    }

    /**
     * The hook framework resumes the real host Activity even when the App lifecycle callbacks
     * were registered too late to see it. Offered as a fifth source; duplicates are ignored.
     */
    fun offer(activity: Activity?) {
        val value = activity ?: return
        main.post { attempts = 0; adopt(value, "框架 onResume 回调"); startPolling() }
    }

    private fun adopt(value: Activity, source: String) {
        val latest = state ?: return
        if (dismissed == latest.token || value.isFinishing || value.isDestroyed) return
        if (activity.get() !== value) {
            release()
            activity = WeakReference(value)
        }
        if (lastSource != source) DiagnosticLog.write("Dump", "已定位宿主 Activity（来源：$source）：${value.javaClass.name}")
        lastSource = source
        render()
    }

    private fun release(value: Activity? = null) {
        if (value != null && activity.get() !== value) return
        runCatching { dialog?.dismiss() }
        dialog = null
        activity.clear()
    }

    fun update(token: String, detail: String, done: Int, total: Int, files: Int, bytes: Long,
        cancel: () -> Unit, extra: (() -> Unit)? = null) = main.post {
        if (state?.token != token) { reset(); release() }
        state = State(token, detail, done, total, files, bytes, false, cancel, extra)
        startPolling()
        render()
    }

    fun finish(token: String, detail: String, files: Int, bytes: Long, success: Boolean = false) = main.post {
        if (state?.token != token) { reset(); release() }
        state = State(token, detail, 0, 0, files, bytes, true, null, null, success = success)
        startPolling()
        render()
    }

    fun dismiss(token: String) = main.post {
        if (state?.token == token) {
            dismissed = token
            state = null
            release()
            reset()
        }
    }

    /** The coordinator can finish an asynchronous suppression save after the action reply. */
    fun dismissAdaptation() = main.post {
        if (state?.adaptation == true) {
            dismissed = state?.token
            state = null
            release()
            reset()
        }
    }

    fun adaptation(data: Bundle, action: (String) -> Unit) = main.post {
        val token = data.getString("token") ?: return@post
        if (state?.token != token) { reset(); release() }
        val terminal = data.getBoolean("terminal")
        val ready = data.getBoolean("ready")
        val success = data.getBoolean("success")
        val allowIgnore = data.getBoolean("allowIgnore")
        val allowSuppress = data.getBoolean("allowSuppress")
        state = State(token, data.getString("text").orEmpty(), data.getInt("done"), data.getInt("total"),
            data.getInt("files"), data.getLong("bytes"), terminal,
            { action(HostAdaptationActions.dismiss(allowIgnore)) },
            if (ready && !success) ({ action("apk") }) else null,
            if (ready && !terminal) "宿主已变更" else "重新适配", "APK 扫描适配",
            if (ready && !success) ({ action("dump") }) else null, ready, adaptation = true, success = success,
            dismissLabel = if (allowIgnore) "忽略" else null,
            suppress = if (allowSuppress) ({ action("never") }) else null)
        startPolling()
        render()
    }

    /** Retry only while the window is missing; lifecycle callbacks can start another bounded try. */
    private fun startPolling() {
        val current = state ?: return
        if (polling || dismissed == current.token) return
        val delay = WindowRetryPolicy.delay(attempts, dialog?.isShowing == true) ?: return
        polling = true
        main.postDelayed(poll, delay)
    }

    private fun tick() {
        polling = false
        val current = state ?: return
        if (dismissed == current.token || dialog?.isShowing == true) return
        attempts++
        probe()
        render()
        startPolling()
    }

    private fun stopPolling() {
        main.removeCallbacks(poll)
        polling = false
    }

    private fun reset() {
        stopPolling()
        attempts = 0
        failures = 0
        reported = false
    }

    /** Called on the main thread only: the Activity lookup uses non-synchronised ART fields. */
    private fun probe() {
        if (current() != null) return
        for (source in sources) {
            val found = when (source) {
                "ActivityThread.mActivities" -> activities("mActivities")
                "ActivityThread.mLaunchingActivities" -> activities("mLaunchingActivities")
                "当前焦点窗口" -> focused()
                else -> null
            }
            if (found != null) { adopt(found, source); return }
        }
    }

    private fun current(): Activity? = activity.get()?.takeUnless {
        it.isFinishing || it.isDestroyed || runCatching { RuntimeDump.field(it, "mResumed") }.getOrNull() == false
    }

    private fun activities(field: String): Activity? = runCatching {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null) ?: return@runCatching null
        val records = RuntimeDump.field(thread, field) as? Map<*, *> ?: return@runCatching null
        records.values.filterNotNull().firstOrNull { RuntimeDump.field(it, "paused") == false }
            ?.let { RuntimeDump.field(it, "activity") as? Activity }
    }.getOrNull()

    private fun focused(): Activity? = runCatching {
        val type = Class.forName("android.view.WindowManagerGlobal")
        val global = type.getDeclaredMethod("getInstance").invoke(null) ?: return@runCatching null
        val views = RuntimeDump.field(global, "mViews") as? List<*> ?: return@runCatching null
        views.filterIsInstance<android.view.View>().firstNotNullOfOrNull { view ->
            if (!view.hasWindowFocus()) null else view.applicationWindowToken?.let(RuntimeDump::activity)
        }
    }.getOrNull()

    private fun hide() {
        dismissed = state?.token
        release()
        reset()
    }

    private fun render() {
        val latest = state ?: return
        if (dismissed == latest.token) { release(); return }
        val host = current() ?: return
        if (!host.window.decorView.isAttachedToWindow) return
        try {
            val visible = dialog?.takeIf { it.isShowing } ?: HostTaskDialog(host, ::hide).also { dialog = it }
            fun action(block: (() -> Unit)?): (() -> Unit)? {
                if (block == null) return null
                return { actions.execute {
                    runCatching(block).onFailure { error -> main.post {
                        reportOnce("操作失败：${error.javaClass.simpleName}")
                        render()
                    } }
                } }
            }
            visible.update(latest.title, latest.text, latest.done, latest.total, latest.files, latest.bytes,
                latest.terminal, latest.ready, latest.success, latest.adaptation, latest.primaryLabel,
                action(latest.extra), action(latest.secondary),
                if (latest.adaptation) action(latest.cancel) else if (latest.terminal || latest.ready) ({
                    action(latest.cancel)?.invoke()
                    hide()
                }) else action(latest.cancel), latest.dismissLabel, action(latest.suppress))
            stopPolling()
        } catch (error: Exception) {
            release()
            failures++
            reportOnce("无法显示 Hookit 任务窗口：${error.javaClass.simpleName}")
        }
    }

    private fun reportOnce(message: String) {
        if (reported) return
        reported = true
        DiagnosticLog.write("Dump", message, "WARN")
    }
}
