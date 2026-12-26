package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.DexHeader
import com.dreamfly.hookit.core.DumpLimits
import java.io.InputStream
import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.AdaptationPolicy
import com.dreamfly.hookit.core.SocialPresets
import com.dreamfly.hookit.core.QqMusicTargets
import com.dreamfly.hookit.core.MethodSignature
import com.dreamfly.hookit.core.PresetCompatibility
import org.luckypray.dexkit.DexKitBridge
import java.util.zip.ZipFile
import java.io.File
import java.io.IOException

object DexScanner {
    private val nativeReady by lazy { System.loadLibrary("dexkit"); true }
    private val dexEntry = Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")
    fun locateRules(apkPaths: List<String>, rules: List<AppRule>, crossVersion: Boolean = false,
        scratchDir: File? = null,
        includeInstalledApk: Boolean = true,
        diagnostic: (AppRule, String) -> Unit = { _, _ -> },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
        failure: (AppRule, Throwable) -> Unit = { _, _ -> }): List<AppRule> {
        if (rules.isEmpty()) return emptyList()
        fun checkActive() = check(!Thread.currentThread().isInterrupted) { "适配已取消" }
        progress("检查 Dex 扫描来源", 0, 0)
        val inputs = apkPaths.distinct().filter { includeInstalledApk || it.endsWith(".dex") }
        require(inputs.isNotEmpty()) { "本次提取没有业务 DEX，请先打开会员页面并启用内存映射扫描后重试" }
        val codePaths = inputs.filter { path ->
            checkActive()
            val source = File(path)
            if (source.extension == "dex") return@filter scanCompatible(source)
            try {
                ZipFile(source).use { zip -> zip.entries().asSequence().any { entry ->
                    checkActive()
                    !entry.isDirectory && dexEntry.matches(entry.name) &&
                        zip.getInputStream(entry).use { scanCompatible(it, entry.size, ::checkActive) }
                } }
            } catch (error: IOException) {
                throw IOException("无法读取 APK 扫描来源：${source.name}", error)
            }
        }
        require(codePaths.isNotEmpty()) {
            if (includeInstalledApk) "扫描来源中没有 DexKit 支持的 DEX"
            else "本次提取的 DEX 不完整或格式不受支持，请启用内存映射扫描后重试"
        }
        check(nativeReady)
        // Uniqueness covers every input. Old obfuscated spellings never outrank other valid roles.
        val matches = rules.associate { it.id to ScanMatches() }
        val errors = mutableMapOf<String, String>()
        // The QQ mode getters use incoming references too; callers may live in another DEX.
        val (structuralRules, ordinaryRules) = rules.partition { SocialPresets.dynamic(it) || QqMusicTargets.dynamic(it) }
        var done = 0
        val total = codePaths.size * ordinaryRules.size + structuralRules.size
        progress("准备扫描 Dex", 0, total)
        fun locate(bridge: DexKitBridge, selected: List<AppRule>) {
            selected.forEach ruleLoop@ { rule ->
                checkActive()
                val q = rule.query
                val levels = matches.getValue(rule.id)
                if (rule.id in errors) { progress("正在定位：${rule.name}", ++done, total); return@ruleLoop }
                try {
                (QqMusicPresetResolver.locate(bridge, rule) ?: SocialPresetResolver.locate(bridge, rule))?.let { descriptors ->
                    descriptors.forEach { levels.add(it) }
                    progress("正在定位：${rule.name}", ++done, total)
                    return@ruleLoop
                }
                val plan = ScanStrategy.plan(rule, crossVersion)
                if (levels.needs()) {
                    checkActive()
                    val results = bridge.findMethod {
                        plan.namespace?.let { searchPackages(it.removeSuffix(".")) }
                        matcher {
                            if (plan.namespace == null && plan.owner.isNotBlank()) declaredClass(plan.owner)
                            plan.method?.takeIf(String::isNotBlank)?.let { name(it) }
                            returnType(q.returnType)
                            if (plan.parameterNamespaces.isEmpty()) paramTypes(q.parameters) else paramCount(q.parameters.size)
                            if (plan.anchors.isNotEmpty()) usingStrings(*plan.anchors.toTypedArray())
                        }
                    }
                    for (result in results) {
                        checkActive()
                        if (!result.isMethod || java.lang.reflect.Modifier.isAbstract(result.modifiers) ||
                            java.lang.reflect.Modifier.isNative(result.modifiers)) continue
                        val signature = try { MethodSignature.parse(result.descriptor) }
                        catch (_: IllegalArgumentException) { continue }
                        if (!plan.accepts(q, signature) || !PresetCandidateEvidence.accepts(rule, result)) continue
                        levels.add(result.descriptor)
                        if (!levels.needs()) break
                    }
                }
                } catch (error: Exception) {
                    if (error is InterruptedException || Thread.currentThread().isInterrupted) throw error
                    // A broken resolver must not discard successfully resolved independent features.
                    val detail = error.message?.replace(Regex("[\\r\\n\\t]+"), " ")?.trim()?.take(160)
                    errors[rule.id] = "定位失败：${error.javaClass.simpleName}" + detail?.takeIf(String::isNotEmpty)?.let { "（$it）" }.orEmpty()
                    failure(rule, error)
                }
                progress("正在定位：${rule.name}", ++done, total)
            }
        }
        var ordinaryComplete = false
        if (structuralRules.isNotEmpty()) {
            progress("正在准备跨 Dex 结构扫描", done, total)
            SocialDexArchive.use(codePaths, scratchDir, ::checkActive) { path ->
                DexKitBridge.create(path).use { bridge ->
                    checkActive()
                    locate(bridge, structuralRules)
                    if (codePaths.size == 1) {
                        locate(bridge, ordinaryRules)
                        ordinaryComplete = true
                    }
                }
            }
        }
        if (!ordinaryComplete && ordinaryRules.isNotEmpty()) codePaths.forEach { path ->
            checkActive()
            progress("正在读取 ${File(path).name}", done, total)
            // Apply the same image validation to ordinary rules: an APK can mix a readable DEX
            // with compact/truncated images. A normal APK is reused without creating a copy.
            // Keep one bridge per input so native DEX graphs do not accumulate across APKs.
            if (path.endsWith(".dex")) {
                DexKitBridge.create(arrayOf(File(path).readBytes())).use { bridge -> locate(bridge, ordinaryRules) }
            } else SocialDexArchive.use(listOf(path), scratchDir, ::checkActive) { safePath ->
                DexKitBridge.create(safePath).use { bridge -> locate(bridge, ordinaryRules) }
            }
        }
        checkActive()
        return rules.map { rule ->
            val candidates = if (rule.descriptor == null) matches.getValue(rule.id).candidates() else emptyList()
            val descriptor = if (rule.id in errors) null else AdaptationPolicy.selectUnique(candidates)
            if (descriptor == null) diagnostic(rule, errors[rule.id] ?: when {
                candidates.size > 1 -> "匹配到多个方法，已停止该项"
                PresetCompatibility.plan(rule).kind == PresetCompatibility.Kind.EXACT -> "当前扫描来源未匹配预设签名"
                else -> "未找到符合特征的方法"
            })
            rule.copy(descriptor = descriptor)
        }
    }

    /** Preserve incomplete/compact images for export, but never feed them to the native parser. */
    internal fun scanCompatible(file: File): Boolean = runCatching {
        file.inputStream().use { scanCompatible(it, file.length()) }
    }.getOrDefault(false)

    internal fun scanCompatible(input: InputStream, size: Long, checkActive: () -> Unit = {}): Boolean {
        if (size !in DexHeader.SIZE.toLong()..DumpLimits.MAX_DEX) return false
        // Include the standalone DEX 041 container fields in both file and APK checks.
        val header = ByteArray(minOf(size, DexHeader.CONTAINER_HEADER_SIZE.toLong()).toInt())
        var read = 0
        while (read < header.size) {
            checkActive()
            val count = input.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        val probe = DexHeader.probe(header.copyOf(read), DumpLimits.MAX_DEX)
        return probe.format == DexHeader.Format.DEX && probe.strict && probe.size.toLong() == size
    }
}
