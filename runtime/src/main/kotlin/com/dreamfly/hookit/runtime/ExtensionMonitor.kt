package com.dreamfly.hookit.runtime

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.SigningInfo
import android.content.res.AssetManager
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Process
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.webkit.WebView
import android.widget.PopupWindow
import android.widget.Toast
import com.dreamfly.hookit.core.CustomExtension
import com.dreamfly.hookit.core.ExtensionAlgorithms
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Modifier
import java.net.URL
import java.security.MessageDigest
import java.security.Signature
import javax.crypto.Cipher
import javax.crypto.Mac
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Aggregates selected API calls since the last drain without storing arguments, results, or payloads. */
internal class ExtensionMonitor(selected: Set<CustomExtension>,
    private val filters: Map<CustomExtension, Set<String>> = emptyMap(),
    private val recorder: ExtensionContentRecorder? = null,
    private val content: com.dreamfly.hookit.core.ExtensionContentOptions = com.dreamfly.hookit.core.ExtensionContentOptions(),
    private val enabled: () -> Boolean) {
    data class Report(val feature: CustomExtension, val text: String)

    private class Target(val feature: CustomExtension, val owner: Class<*>, val name: String,
        vararg val aliases: String, val accepts: ((Array<Any?>) -> Boolean)? = null,
        val before: Boolean = false) {
        val label = "${owner.simpleName}.$name"
        fun matches(methodName: String) = methodName == name || methodName in aliases
    }

    private class Counter(var calls: Long = 0, var failures: Long = 0, var nanos: Long = 0)
    private val targets = catalog.filter { it.feature in selected && content.allows(it.owner.name, it.name) }
    private var counters = mutableMapOf<Target, MutableMap<String, Counter>>()
    @Volatile private var active = true

    fun install(backend: HookBackend, onFailure: (CustomExtension, String) -> Unit): List<HookLease> {
        val leases = mutableListOf<HookLease>()
        for ((owner, group) in targets.groupBy { it.owner }) {
            val methods = try { owner.declaredMethods.asList() }
            catch (_: LinkageError) { emptyList() }
            catch (_: SecurityException) { emptyList() }
            for (target in group) {
                val caller = ThreadLocal<Any>()
                val overloads = methods.filter { target.matches(it.name) && Modifier.isPublic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers) && !it.isSynthetic }
                if (overloads.isEmpty()) onFailure(target.feature, target.label)
                for (method in overloads) {
                    try {
                        leases += backend.installContext(method) { receiver, args, original ->
                            observe(target, method, caller, receiver, args, original)
                        }
                    } catch (_: Exception) { onFailure(target.feature, target.label) }
                    catch (_: LinkageError) { onFailure(target.feature, target.label) }
                }
            }
        }
        return leases
    }

    private fun observe(target: Target, method: java.lang.reflect.Method, caller: ThreadLocal<Any>, receiver: Any?, args: Array<Any?>,
        original: () -> Any?): Any? {
        if (!active || !enabled() || ExtensionGuard.active) return original()
        val label = try {
            if (target.accepts?.invoke(args) == false) null else bucket(target.feature, receiver)
        } catch (_: Exception) { null }
        catch (_: LinkageError) { null }
        if (label == null || filters[target.feature]?.contains(label) == false) return original()
        val identity = receiver ?: target
        val previous = caller.get()
        // Suppress delegation between overloads on the same receiver, including static Base64 APIs.
        if (identity === previous) return original()
        caller.set(identity)
        val start = System.nanoTime()
        var succeeded = false
        try {
            if (target.before) record(target, label, true, 0)
            return (if (recorder != null) recorder.capture(target.feature, method, receiver, args, original) else
                original()).also { succeeded = true }
        } finally {
            val elapsed = (System.nanoTime() - start).coerceAtLeast(0)
            try {
                if (!target.before && active && enabled()) record(target, label, succeeded, elapsed)
            } catch (_: Exception) {
                // An instrumentation failure must preserve the result or exception from the host.
            } catch (_: LinkageError) {
            } finally {
                if (previous == null) caller.remove() else caller.set(previous)
            }
        }
    }

    @Synchronized private fun record(target: Target, label: String, succeeded: Boolean, nanos: Long) {
        if (!active) return
        // An in-flight callback can pass the fast check just before disable() clears the counters.
        if (!active) return
        val counter = counters.getOrPut(target) { mutableMapOf() }.getOrPut(label) { Counter() }
        if (counter.calls == Long.MAX_VALUE) return
        counter.calls++
        if (!succeeded) counter.failures++
        counter.nanos += minOf(nanos, Long.MAX_VALUE - counter.nanos)
    }

    fun drain(): List<Report> {
        val completed = synchronized(this) {
            if (counters.isEmpty()) return emptyList()
            counters.also { counters = mutableMapOf() }
        }
        // Stable catalog order; formatting runs on the monitor worker after releasing the lock.
        return buildList {
            for ((feature, observed) in targets.filter { it in completed }.groupBy { it.feature }) {
                val page = StringBuilder()
                for (target in observed) {
                    val section = buildString {
                        append(target.label)
                        for ((label, count) in completed.getValue(target).toSortedMap()) {
                            if (label.isNotEmpty()) append("\n$label")
                            if (target.before) append("  请求 ${count.calls} 次")
                            else append("  调用 ${count.calls} 次，异常 ${count.failures} 次，平均 ${count.nanos / count.calls} ns")
                        }
                    }
                    // DiagnosticLog caps each event at 4000 characters. Flush whole method summaries.
                    if (page.length + section.length + 1 > 3600 && page.isNotEmpty()) {
                        add(Report(feature, page.toString()))
                        page.setLength(0)
                    }
                    if (page.isNotEmpty()) page.append('\n')
                    page.append(section)
                }
                if (page.isNotEmpty()) add(Report(feature, page.toString()))
            }
        }
    }

    @Synchronized fun disable() {
        active = false
        counters.clear()
    }

    private companion object {
        private val catalog = buildList {
            fun methods(feature: CustomExtension, owner: Class<*>, vararg names: String) {
                names.forEach { add(Target(feature, owner, it)) }
            }
            fun guarded(feature: CustomExtension, owner: Class<*>, vararg names: String,
                accepts: (Array<Any?>) -> Boolean) {
                names.forEach { add(Target(feature, owner, it, accepts = accepts)) }
            }
            methods(CustomExtension.ALGORITHMS, MessageDigest::class.java, "digest", "update", "reset")
            methods(CustomExtension.MAC, Mac::class.java, "doFinal", "init", "update", "reset")
            methods(CustomExtension.CIPHER, Cipher::class.java, "doFinal", "init", "update", "updateAAD", "wrap", "unwrap")
            methods(CustomExtension.SIGNATURE, Signature::class.java, "initSign", "initVerify", "update", "sign", "verify")
            add(Target(CustomExtension.BASE64, Base64::class.java, "encode", "encodeToString"))
            methods(CustomExtension.BASE64, Base64::class.java, "decode")
            add(Target(CustomExtension.BASE64, java.util.Base64.Encoder::class.java, "encode", "encodeToString"))
            methods(CustomExtension.BASE64, java.util.Base64.Decoder::class.java, "decode")
            methods(CustomExtension.DIALOG, Dialog::class.java, "show", "hide", "cancel", "dismiss")
            methods(CustomExtension.POPUP, PopupWindow::class.java, "showAsDropDown", "showAtLocation", "dismiss")
            methods(CustomExtension.TOAST, Toast::class.java, "makeText", "show", "cancel")
            methods(CustomExtension.CLICK, View::class.java, "performClick", "performLongClick", "callOnClick")
            methods(CustomExtension.CLIPBOARD, ClipboardManager::class.java,
                "hasPrimaryClip", "getPrimaryClip", "setPrimaryClip", "clearPrimaryClip")
            methods(CustomExtension.SENSORS, SensorManager::class.java, "registerListener", "unregisterListener")
            methods(CustomExtension.NETWORK, URL::class.java, "openConnection")
            methods(CustomExtension.WEBVIEW_NAVIGATION, WebView::class.java,
                "loadUrl", "postUrl", "loadData", "loadDataWithBaseURL", "reload", "goBack", "goForward")
            methods(CustomExtension.WEBVIEW_SCRIPT, WebView::class.java,
                "evaluateJavascript", "addJavascriptInterface", "removeJavascriptInterface")
            methods(CustomExtension.JSON, JSONTokener::class.java, "nextValue")
            methods(CustomExtension.JSON, JSONObject::class.java, "get", "opt", "put", "toString")
            methods(CustomExtension.JSON, JSONArray::class.java, "get", "opt", "put", "toString")
            methods(CustomExtension.ACTIVITY_NAVIGATION, Activity::class.java,
                "startActivity", "startActivityForResult", "startActivities")
            methods(CustomExtension.ACTIVITY_NAVIGATION, ContextWrapper::class.java, "startActivity", "startActivities")
            runCatching { Class.forName("android.app.ApplicationPackageManager") }.getOrNull()?.let { owner ->
                methods(CustomExtension.APP_SIGNATURE, owner, "getPackageInfo", "getPackageArchiveInfo")
            }
            methods(CustomExtension.APP_FILES, ContextWrapper::class.java, "openFileInput", "openFileOutput", "deleteFile")
            methods(CustomExtension.ACTIVITY_LIFECYCLE, Activity::class.java, "finish", "finishAffinity", "finishAndRemoveTask")
            methods(CustomExtension.APP_SIGNATURE, SigningInfo::class.java, "getApkContentsSigners", "getSigningCertificateHistory")
            methods(CustomExtension.APP_LIFECYCLE, Application::class.java, "onTrimMemory", "onLowMemory")
            methods(CustomExtension.APP_LIFECYCLE, Instrumentation::class.java, "callApplicationOnCreate",
                "callActivityOnCreate", "callActivityOnStart", "callActivityOnResume", "callActivityOnPause",
                "callActivityOnStop", "callActivityOnDestroy")
            methods(CustomExtension.INTENT_DISPATCH, ContextWrapper::class.java,
                "startService", "startForegroundService", "stopService", "bindService", "unbindService",
                "sendBroadcast", "sendOrderedBroadcast", "sendStickyBroadcast")
            guarded(CustomExtension.CONTACT_ACCESS, ContentResolver::class.java,
                "query", "insert", "update", "delete", "bulkInsert") { args ->
                (args.firstOrNull() as? Uri)?.authority == ContactsContract.AUTHORITY
            }
            for (owner in listOf(Settings.Global::class.java, Settings.Secure::class.java)) {
                guarded(CustomExtension.DEVICE_SETTINGS, owner, "getInt", "getString") { args ->
                    val key = args.getOrNull(1) as? String
                    key == Settings.Global.ADB_ENABLED || key == Settings.Global.DEVELOPMENT_SETTINGS_ENABLED
                }
            }
            methods(CustomExtension.NETWORK_STATUS, ConnectivityManager::class.java, "getActiveNetwork", "getNetworkCapabilities")
            guarded(CustomExtension.NETWORK_STATUS, NetworkCapabilities::class.java, "hasTransport") { args ->
                (args.firstOrNull() as? Int) == NetworkCapabilities.TRANSPORT_VPN
            }
            methods(CustomExtension.FILE_OPERATIONS, File::class.java,
                "createNewFile", "mkdir", "mkdirs", "delete", "renameTo")
            methods(CustomExtension.FILE_STREAMS, FileInputStream::class.java, "read")
            methods(CustomExtension.FILE_STREAMS, FileOutputStream::class.java, "write")
            methods(CustomExtension.FILE_STREAMS, AssetManager::class.java, "open", "openFd")
            add(Target(CustomExtension.PROCESS_EXIT, Runtime::class.java, "exit", before = true))
            add(Target(CustomExtension.PROCESS_EXIT, Process::class.java, "killProcess",
                accepts = { args -> (args.firstOrNull() as? Int)?.let { it == Process.myPid() } == true }, before = true))
        }

        private fun bucket(feature: CustomExtension, receiver: Any?): String = when (feature) {
            CustomExtension.ALGORITHMS -> ExtensionAlgorithms.classify(feature, (receiver as? MessageDigest)?.algorithm)
            CustomExtension.MAC -> ExtensionAlgorithms.classify(feature, (receiver as? Mac)?.algorithm)
            CustomExtension.CIPHER -> ExtensionAlgorithms.classify(feature, (receiver as? Cipher)?.algorithm)
            CustomExtension.SIGNATURE -> ExtensionAlgorithms.classify(feature, (receiver as? Signature)?.algorithm)
            CustomExtension.BASE64 -> "Base64"
            else -> ""
        }
    }
}
