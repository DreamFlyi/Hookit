package com.dreamfly.hookit.runtime

import android.app.Activity
import android.app.Dialog
import android.content.*
import android.content.pm.PackageInfo
import android.content.pm.SigningInfo
import android.database.MatrixCursor
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.ContactsContract
import android.provider.Settings
import android.webkit.WebView
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import com.dreamfly.hookit.core.*
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.NetworkInterface

internal class RetainedHookInstallFailure(cause: Throwable, val retained: List<HookLease>) :
    RuntimeException("扩展 Hook 安装失败，部分旧 Hook 未能卸载", cause)

/** Behavior hooks are independent of recording: turning logs off must not turn controls off. */
internal class AdvancedExtensionRuntime(private val app: Context, private val config: AppProfile,
    private val enabled: () -> Boolean, private val logEnabled: () -> Boolean,
    private val failure: (CustomExtension, String) -> Unit) {
    private val selected = config.activeExtensions
    private val settings = config.extensionSettings
    val recorder = ExtensionContentRecorder(settings) { active && enabled() && logEnabled() }
    private val clipboardMatcher = ExtensionClipboardMatcher(settings)
    private val handles = mutableListOf<HookLease>()
    private val warned = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var active = true
    private var patch: HookLease? = null
    private class Result(val value: Any?)

    fun install(backend: HookBackend, loader: ClassLoader): List<HookLease> = try {
        installInternal(backend, loader)
    } catch (error: Throwable) {
        close()
        removeDisabledHooks(handles)
        if (handles.isNotEmpty()) throw RetainedHookInstallFailure(error, handles.toList())
        throw error
    }

    private fun installInternal(backend: HookBackend, loader: ClassLoader): List<HookLease> {
        fun add(feature: CustomExtension, owner: Class<*>, names: Set<String>,
            before: ((Any?, Array<Any?>) -> Result?)? = null,
            after: ((Any?, Array<Any?>, Any?) -> Any?)? = null) {
            if (feature !in selected) return
            val methods = protect(feature, owner.name) { owner.declaredMethods.filter { it.name in names && !Modifier.isAbstract(it.modifiers) } }.orEmpty()
            if (methods.isEmpty()) failure(feature, owner.name + ": " + names.joinToString())
            for (method in methods) protect(feature, method.toGenericString()) {
                handles += backend.installContext(method) { receiver, args, original ->
                    if (!active || !enabled() || ExtensionGuard.active) original()
                    else {
                        val decision = protect(feature, method.name) { ExtensionGuard.run { before?.invoke(receiver, args) } }
                        if (decision != null) decision.value
                        else {
                            val value = original() // Never inside an instrumentation try/catch; exactly once.
                            if (after == null || !active || !enabled()) value
                            else try { ExtensionGuard.run { after(receiver, args, value) } }
                            catch (error: Exception) { warn(feature, method.name, error); value }
                            catch (error: LinkageError) { warn(feature, method.name, error); value }
                        }
                    }
                }
            }
        }

        add(CustomExtension.CANCEL_DIALOG, Dialog::class.java,
            setOf("setOnCancelListener", "setOnDismissListener", "setOnShowListener"), before = { _, _ -> Result(null) })
        add(CustomExtension.CANCEL_DIALOG, Dialog::class.java, setOf("show"), after = { receiver, _, result ->
            (receiver as? Dialog)?.apply { setCancelable(true); setCanceledOnTouchOutside(true) }; result
        })
        add(CustomExtension.CANCEL_POPUP, PopupWindow::class.java, setOf("showAsDropDown", "showAtLocation"), before = { receiver, _ ->
            (receiver as? PopupWindow)?.apply { isFocusable = true; isOutsideTouchable = true }; null
        })
        add(CustomExtension.BLOCK_POPUP, Dialog::class.java, setOf("show"), after = { receiver, _, result ->
            (receiver as? Dialog)?.let { dialog -> if (popupMatches(dialog.window?.decorView)) {
                recorder.event(CustomExtension.BLOCK_POPUP) { "拦截 Dialog\n" + ExtensionContentRecorder.viewDescription(dialog.window?.decorView) }
                dialog.dismiss()
            } }; result
        })
        add(CustomExtension.BLOCK_POPUP, PopupWindow::class.java, setOf("showAsDropDown", "showAtLocation"), before = { receiver, _ ->
            if (popupMatches((receiver as? PopupWindow)?.contentView)) {
                recorder.event(CustomExtension.BLOCK_POPUP) { "拦截 PopupWindow\n" + ExtensionContentRecorder.viewDescription(receiver?.let { (it as PopupWindow).contentView }) }
                Result(null)
            } else null
        })
        add(CustomExtension.BLOCK_CLIPBOARD_READ, ClipboardManager::class.java,
            setOf("getPrimaryClip", "getPrimaryClipDescription"), before = { _, _ -> Result(null) })
        add(CustomExtension.BLOCK_CLIPBOARD_READ, ClipboardManager::class.java,
            setOf("hasPrimaryClip", "hasClipboardText"), before = { _, _ -> Result(false) })
        add(CustomExtension.BLOCK_CLIPBOARD_WRITE, ClipboardManager::class.java,
            setOf("setPrimaryClip", "clearPrimaryClip"), before = { _, args ->
                val text = ExtensionContentRecorder.clipText(args.firstOrNull() as? ClipData)
                if (clipboardMatches(text)) {
                    recorder.event(CustomExtension.BLOCK_CLIPBOARD_WRITE) { "阻止剪贴板写入/清空\n$text" }; Result(null)
                } else null
            })
        add(CustomExtension.BLOCK_CONTACTS, ContentResolver::class.java, setOf("query"), before = { _, args ->
            if ((args.firstOrNull() as? android.net.Uri)?.authority == ContactsContract.AUTHORITY) {
                @Suppress("UNCHECKED_CAST") val projection = args.getOrNull(1) as? Array<String>
                Result(MatrixCursor(projection ?: arrayOf("_id", "display_name", "data1")))
            } else null
        })
        val sensorFeature = if (CustomExtension.DISABLE_SPORT_SENSORS in selected) CustomExtension.DISABLE_SPORT_SENSORS else CustomExtension.DISABLE_MOTION_SENSORS
        add(sensorFeature, SensorManager::class.java, setOf("getSensorList", "getDynamicSensorList"), after = { _, _, value ->
            (value as? List<*>)?.filterNot { it is Sensor && disabledSensor(it.type) } ?: value
        })
        add(sensorFeature, SensorManager::class.java, setOf("getDefaultSensor"), after = { _, _, value ->
            if (value is Sensor && disabledSensor(value.type)) null else value
        })
        add(sensorFeature, SensorManager::class.java, setOf("registerListener", "requestTriggerSensor"), before = { _, args ->
            if (args.filterIsInstance<Sensor>().any { disabledSensor(it.type) }) Result(false) else null
        })
        for (owner in listOf(Settings.Global::class.java, Settings.Secure::class.java)) {
            add(CustomExtension.HIDE_ADB, owner, setOf("getInt"), before = { _, args ->
                if (args.getOrNull(1) == Settings.Global.ADB_ENABLED) Result(0) else null
            })
            add(CustomExtension.HIDE_ADB, owner, setOf("getString"), before = { _, args ->
                if (args.getOrNull(1) == Settings.Global.ADB_ENABLED) Result("0") else null
            })
        }
        add(CustomExtension.HIDE_VPN, NetworkCapabilities::class.java, setOf("hasTransport"), before = { _, args ->
            if (args.firstOrNull() == NetworkCapabilities.TRANSPORT_VPN) Result(false) else null
        })
        add(CustomExtension.HIDE_VPN, NetworkCapabilities::class.java, setOf("getTransportTypes"), after = { _, _, result ->
            (result as? IntArray)?.filterNot { it == NetworkCapabilities.TRANSPORT_VPN }?.toIntArray() ?: result
        })
        add(CustomExtension.HIDE_VPN, NetworkInterface::class.java, setOf("getName", "getDisplayName"), after = { _, _, result ->
            val name = result as? String
            if (name != null && (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp") || name.startsWith("wg"))) "wlan0" else result
        })
        add(CustomExtension.BLOCK_ACTIVITY_FINISH, Activity::class.java,
            setOf("finish", "finishAffinity", "finishAndRemoveTask"), before = { _, _ ->
                recorder.notice(CustomExtension.BLOCK_ACTIVITY_FINISH, "已拦截页面结束请求"); Result(null) })
        add(CustomExtension.BLOCK_SYSTEM_EXIT, Runtime::class.java, setOf("exit", "halt"), before = { _, _ ->
            recorder.notice(CustomExtension.BLOCK_SYSTEM_EXIT, "已拦截进程退出请求"); Result(null) })
        add(CustomExtension.BLOCK_PROCESS_KILL, Process::class.java, setOf("killProcess"), before = { _, args ->
            recorder.notice(CustomExtension.BLOCK_PROCESS_KILL, "已拦截 killProcess 请求"); Result(null)
        })
        if (CustomExtension.SPOOF_SIGNATURE in selected) protect(CustomExtension.SPOOF_SIGNATURE, "签名查询") { installSignatures(backend) }
        if (CustomExtension.WEB_DEBUG in selected) {
            add(CustomExtension.WEB_DEBUG, WebView::class.java, setOf("setWebContentsDebuggingEnabled"), before = { _, args -> args[0] = true; null })
            Handler(Looper.getMainLooper()).post { if (active && enabled()) protect(CustomExtension.WEB_DEBUG, "WebView debugging") {
                WebView.setWebContentsDebuggingEnabled(true)
            } }
            handles += HookLease { Handler(Looper.getMainLooper()).post { runCatching { WebView.setWebContentsDebuggingEnabled(false) } } }
        }
        if (CustomExtension.CRASH_RECORD in selected) protect(CustomExtension.CRASH_RECORD, "异常处理器") { installCrashHandler(backend) }
        if (CustomExtension.HOT_FIX in selected) protect(CustomExtension.HOT_FIX, "DEX patch") {
            patch = ExtensionDexPatch.install(loader, settings.patches, open = { entry ->
                val hash = ExtensionPatchStore.hash(entry.path)
                if (hash == null) {
                    val file = java.io.File(entry.path)
                    require(file.isFile && file.length() in 112..16 * 1024 * 1024L) { "补丁路径不是合法大小的普通文件" }
                    file.inputStream()
                } else {
                    val uri = android.net.Uri.Builder().scheme("content").authority("com.dreamfly.hookit.patches")
                        .appendPath(config.packageName).appendPath(hash).build()
                    app.contentResolver.openInputStream(uri) ?: error("无法读取已导入的 DEX 补丁")
                }
            }, allowed = { active && enabled() })
            handles += HookLease { patch?.remove(); patch = null }
        }
        if (CustomExtension.HOOK_TIP in selected) Handler(Looper.getMainLooper()).post {
            if (active && enabled()) runCatching { Toast.makeText(app, "Hookit：高级扩展已启动", Toast.LENGTH_SHORT).show() }
        }
        // Features without an intercepted method still hold a lifecycle lease.
        if (CustomExtension.HOOK_TIP in selected) handles += HookLease { }
        if (CustomExtension.APP_LIFECYCLE in selected) recorder.event(CustomExtension.APP_LIFECYCLE) {
            "Application=${app.applicationContext?.javaClass?.name ?: app.javaClass.name} process=${ApplicationProcessName()}"
        }
        return handles.toList()
    }

    private fun ApplicationProcessName() = android.app.Application.getProcessName()

    private fun popupMatches(root: android.view.View?): Boolean {
        val views = ExtensionContentRecorder.views(root)
        return views.any { view ->
            val text = (view as? TextView)?.text?.toString().orEmpty()
            settings.popupKeywords.any { text.contains(it) } || settings.popupIds.any { id ->
                val name = runCatching { view.resources.getResourceName(view.id) }.getOrNull()
                id == name || id == name?.substringAfter(":id/") || id.toIntOrNull() == view.id ||
                    (id.startsWith("0x") && id.drop(2).toLongOrNull(16)?.toInt() == view.id)
            }
        }
    }
    private fun clipboardMatches(text: String) = clipboardMatcher.matches(text)
    private fun disabledSensor(type: Int): Boolean = ExtensionSensorPolicy.disabled(type, CustomExtension.DISABLE_SPORT_SENSORS in selected)

    @Suppress("DEPRECATION") private fun installSignatures(backend: HookBackend) {
        val replacements = settings.signatures.associate { it.packageName to android.content.pm.Signature(it.hex) }
        fun hook(owner: Class<*>, names: Set<String>, transform: (Any?, Array<Any?>, Any?) -> Any?) {
            for (method in owner.declaredMethods.filter { it.name in names && !Modifier.isAbstract(it.modifiers) }) {
                protect(CustomExtension.SPOOF_SIGNATURE, method.name) {
                    handles += backend.installContext(method) { instance, args, original ->
                        val result = original()
                        if (!active || !enabled() || ExtensionGuard.active) result else
                            protect(CustomExtension.SPOOF_SIGNATURE, method.name) { ExtensionGuard.run { transform(instance, args, result) } } ?: result
                    }
                }
            }
        }
        // SigningInfo returns cloned arrays on some Android releases. Tag the object by identity
        // rather than mutating a temporary array or hidden platform parcel fields.
        val signingOwners = java.util.Collections.synchronizedMap(java.util.WeakHashMap<SigningInfo, String>())
        hook(app.packageManager.javaClass, setOf("getPackageInfo", "getPackageArchiveInfo")) { _, _, result ->
            val info = result as? PackageInfo
            val replacement = info?.packageName?.let(replacements::get)
            if (info != null && replacement != null) {
                // Use Parcel to avoid mutating the PackageManager cache shared with other hooks.
                    val parcel = android.os.Parcel.obtain()
                    try { info.writeToParcel(parcel, 0); parcel.setDataPosition(0)
                        val cloned = PackageInfo.CREATOR.createFromParcel(parcel)
                        cloned.signatures = arrayOf(replacement)
                        cloned.signingInfo?.let { signingOwners[it] = info.packageName }
                        return@hook cloned
                    } finally { parcel.recycle() }
            } else result
        }
        hook(SigningInfo::class.java, setOf("hasMultipleSigners", "hasPastSigningCertificates")) { instance, _, result ->
            if (instance is SigningInfo && signingOwners.containsKey(instance)) false else result
        }
        hook(app.packageManager.javaClass, setOf("hasSigningCertificate")) { _, args, result ->
            val certificate = (args.firstOrNull() as? String)?.let(replacements::get)?.toByteArray()
            val supplied = args.getOrNull(1) as? ByteArray
            if (certificate != null && supplied != null) {
                val expected = when (args.getOrNull(2)) {
                    android.content.pm.PackageManager.CERT_INPUT_RAW_X509 -> certificate
                    android.content.pm.PackageManager.CERT_INPUT_SHA256 -> java.security.MessageDigest.getInstance("SHA-256").digest(certificate)
                    else -> null
                }
                expected?.contentEquals(supplied) ?: result
            } else result
        }
        hook(SigningInfo::class.java, setOf("getApkContentsSigners", "getSigningCertificateHistory")) { instance, _, result ->
            (instance as? SigningInfo)?.let { signingOwners[it] }?.let(replacements::get)?.let { arrayOf(it) } ?: result
        }
    }

    private fun installCrashHandler(backend: HookBackend) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        fun wrap(delegate: Thread.UncaughtExceptionHandler?): Thread.UncaughtExceptionHandler = Thread.UncaughtExceptionHandler { thread, error ->
            if (active && enabled() && logEnabled() && settings.records.enabled) runCatching {
                // A crashing process may not live long enough for Binder; preserve handler semantics.
                com.dreamfly.hookit.platform.DiagnosticLog.write(CustomExtension.CRASH_RECORD.logCategory,
                    "未捕获异常 thread=${thread.name}\n${error.stackTraceToString().take(settings.records.maxChars)}",
                    "ERROR", extension = CustomExtension.CRASH_RECORD, maxChars = settings.records.maxChars, profileRevision = config.revision)
            }
            if (delegate != null) delegate.uncaughtException(thread, error) else {
                // ThreadGroup consults the default handler again; delegating there would recurse
                // when the host intentionally cleared its default handler. Match the JVM fallback.
                System.err.println("Exception in thread \"${thread.name}\"")
                error.printStackTrace(System.err)
            }
        }
        var delegate = previous
        var installed = wrap(previous)
        ExtensionGuard.run { Thread.setDefaultUncaughtExceptionHandler(installed) }
        val method = Thread::class.java.getDeclaredMethod("setDefaultUncaughtExceptionHandler", Thread.UncaughtExceptionHandler::class.java)
        protect(CustomExtension.CRASH_RECORD, method.name) {
            handles += backend.installContext(method) { _, args, original ->
                if (active && enabled() && !ExtensionGuard.active) {
                    delegate = args.firstOrNull() as? Thread.UncaughtExceptionHandler
                    installed = wrap(delegate)
                    args[0] = installed
                }
                original()
            }
        }
        handles += HookLease { if (Thread.getDefaultUncaughtExceptionHandler() === installed)
            ExtensionGuard.run { Thread.setDefaultUncaughtExceptionHandler(delegate) } }
    }

    private fun warn(feature: CustomExtension, label: String, error: Throwable) {
        if (warned.add("${feature.name}:$label")) failure(feature, "$label (${error.javaClass.simpleName})")
    }
    private fun <T> protect(feature: CustomExtension, label: String, block: () -> T): T? = try { block() }
        catch (error: Exception) { warn(feature, label, error); null }
        catch (error: LinkageError) { warn(feature, label, error); null }
    fun close() { active = false; recorder.close() }
}

internal object ExtensionSensorPolicy {
    // Android Sensor.TYPE_* values. Pure policy is testable without Android stub methods.
    fun disabled(type: Int, sport: Boolean): Boolean = type in setOf(1, 4, 10) || sport && type in setOf(9, 11, 18, 19)
}
