package com.dreamfly.hookit.control

import android.app.Service
import android.content.Intent
import android.os.*
import com.dreamfly.hookit.adapter.dexkit.DexScanner
import com.dreamfly.hookit.core.*
import com.dreamfly.hookit.platform.HostFingerprint
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File

/** Non-exported service in :scanner. Native scanning never runs in a target process. */
class ScanService : Service() {
    private val busy = AtomicBoolean()
    private val worker = Executors.newSingleThreadExecutor()
    private val messenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { message ->
            val reply = message.replyTo ?: return@Handler true
            if (message.what != 2) return@Handler true
            if (!busy.compareAndSet(false, true)) {
                // Answer at once instead of letting the client wait for its two-minute timeout.
                runCatching { reply.send(Message.obtain(null, 2).apply { data = Bundle().apply { putString("error", "扫描服务正忙，请稍后重试") } }) }
                return@Handler true
            }
            val request = message.data.getString("profile")
            val dumpToken = message.data.getString("dumpToken")
            worker.execute {
                val response = Bundle()
                var dumpDirectory: File? = null
                fun progress(stage: String, done: Int = 0, total: Int = 0) {
                    try { reply.send(Message.obtain(null, 3).apply { data = Bundle().apply {
                        putString("stage", stage); putInt("done", done); putInt("total", total)
                    } }) } catch (_: RemoteException) { }
                }
                try {
                        val profile = ProfileCodec.decode(requireNotNull(request) { "扫描请求缺少应用配置" })
                        require(profile.rules.isNotEmpty()) { "请先添加规则" }
                        if (profile.forcePresets) {
                            progress("直接使用预设方法，已跳过扫描")
                            response.putString("profile", ProfileCodec.encode(AdaptationPolicy.forced(profile)))
                        } else {
                        progress("验证宿主签名与 APK")
                        val before = HostFingerprint.collect(this, profile.packageName)
                        val dumped = if (dumpToken == null) emptyList() else {
                            require(dumpToken.matches(Regex("[0-9a-f-]{36}")))
                            dumpDirectory = File(cacheDir, "dex-dump/$dumpToken")
                            requireNotNull(dumpDirectory.listFiles()?.filter { it.extension == "dex" && it.isFile }
                                ?.takeIf { it.isNotEmpty() }) { "Dump 文件已失效，请重新适配" }
                        }
                        PresetCatalog.validate(profile.copy(enabled = false, fingerprint = before))
                        val preset = PresetCatalog.find(profile.packageName)
                        val samePresetVersion = preset != null && before.versionCode == preset.versionCode
                        val direct = profile.rules.associate { rule ->
                            val descriptor = if (rule.presetId == null) {
                                AdaptationPolicy.configuredDescriptor(rule)
                            } else if (rule.action == HookAction.PRESET_AUX) {
                                // Runtime-only features never resolve a host method.
                                null
                            } else {
                                PresetRuntimeTargets.descriptor(rule, preset) ?: if (dumped.isEmpty() || samePresetVersion)
                                    // Same-version exact contracts were reviewed against an unpacked
                                    // build of this very version: an incomplete dump must not force
                                    // them to fail as "renamed methods".
                                    AdaptationPolicy.direct(rule, preset, before.versionCode, profile.forcePresets) else null
                            }
                            rule.id to descriptor
                        }
                        val incompleteCustom = profile.rules.filter {
                            it.enabled && it.presetId == null && direct[it.id] == null
                        }
                        require(incompleteCustom.isEmpty()) {
                            "自定义规则需要完整的方法签名：${incompleteCustom.joinToString { it.name }}"
                        }
                        // Only preset recipes may use DexKit. Custom rules are explicit descriptors.
                        val pending = profile.rules.filter {
                            it.presetId != null && it.action != HookAction.PRESET_AUX && direct[it.id] == null
                        }
                        val diagnostics = mutableMapOf<String, String>()
                        val scanned = if (pending.none { it.enabled }) emptyMap() else {
                            DexScanner.locateRules(
                                if (dumped.isEmpty()) HostFingerprint.sources(this, profile.packageName).map { it.file.absolutePath }
                                else dumped.map { it.absolutePath },
                                pending,
                                crossVersion = preset != null && (dumped.isNotEmpty() || !samePresetVersion || profile.forcePresets),
                                scratchDir = File(cacheDir, "dex-scan"),
                                includeInstalledApk = dumped.isEmpty(),
                                diagnostic = { rule, detail -> diagnostics[rule.id] = detail },
                                progress = ::progress,
                                failure = { rule, error ->
                                    val previous = response.getString("diagnostic").orEmpty()
                                    if (previous.length < 4000) response.putString("diagnostic",
                                        (previous + "规则 ${rule.name} (${rule.id}) 定位异常\n${error.stackTraceToString()}\n").take(4000))
                                },
                            ).associateBy { it.id }
                        }
                        // An existing descriptor is never a new scan result. In particular, it must
                        // not turn a failed dump of a packed app into a successful adaptation.
                        val rules = profile.rules.map { rule -> rule.copy(descriptor = direct[rule.id] ?: scanned[rule.id]?.descriptor) }
                        // Do not rescan a shell image after loading real business classes. It only
                        // contains the loader's own classes and produces ten identical false negatives.
                        val issue = scanIssue(rules, diagnostics, dumped.isNotEmpty())
                        if (issue?.failed == true) {
                            response.putString("error", issue.detail)
                        } else {
                            issue?.let { response.putString("warning", it.detail) }
                            progress("检查扫描结果")
                            check(before == HostFingerprint.collect(this, profile.packageName)) { "扫描期间应用发生变化，请重试" }
                            response.putString("profile", ProfileCodec.encode(profile.copy(fingerprint = before, rules = rules)))
                        }
                        }
                } catch (e: Exception) {
                    response.putString("error", (e.message ?: "扫描失败").take(200))
                    response.putString("diagnostic", e.stackTraceToString().take(4000))
                }
                catch (e: LinkageError) {
                    response.putString("error", "DexKit native 库不可用，请检查 ABI")
                    response.putString("diagnostic", e.stackTraceToString().take(4000))
                }
                finally { dumpDirectory?.deleteRecursively(); busy.set(false) }
                try { reply.send(Message.obtain(null, 2).apply { data = response }) } catch (_: RemoteException) { }
            }
            true
        })
    }
    override fun onBind(intent: Intent): IBinder = messenger.binder
    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
        // Interrupt cannot stop DexKit while JNI is running. This dedicated process owns
        // no UI or hooks; recycle it on unbind so cancelled native work cannot block a retry.
        if (busy.get() && android.app.Application.getProcessName() == "$packageName:scanner") android.os.Process.killProcess(android.os.Process.myPid())
    }
}

internal data class ScanIssue(val failed: Boolean, val detail: String)

internal fun scanIssue(rules: List<AppRule>, diagnostics: Map<String, String>, runtimeDump: Boolean = false): ScanIssue? {
    val enabledMethods = rules.filter { it.enabled && it.presetId != null && it.action != HookAction.PRESET_AUX }
    val missing = enabledMethods.filter { it.descriptor == null }
    if (missing.isEmpty()) return null
    val failed = missing.size == enabledMethods.size
    val detail = "${missing.size} 项未适配：" + missing.joinToString("；") {
        "${it.name}（${diagnostics[it.id] ?: "未找到匹配方法"}）"
    }
    val sourceWarning = if (runtimeDump && missing.isNotEmpty())
        "\n部分业务 DEX 未提取完整。请打开相关页面后重试，或在高级设置中启用内存映射扫描。" else ""
    return ScanIssue(failed, if (failed) "未定位到任何已启用的预设方法，已保留原适配配置。\n$detail$sourceWarning"
        else detail + sourceWarning)
}
