package com.dreamfly.hookit.core

import java.io.*
import java.util.Base64

enum class HookAction(val title: String) {
    OBSERVE("观察调用"), RETURN_STRING("返回文本"), RETURN_BOOLEAN("返回布尔值"),
    RETURN_INT("返回整数"), RETURN_NULL("返回 null"), SKIP_VOID("跳过执行"),
    RETURN_LONG("返回长整数"), PRESET("内置功能"), MODIFY_RETURN("修改返回值"), BLOCK_EXECUTION("拦截执行"),

    /**
     * Built-in runtime feature that installs its own hooks after the regular rules.
     *
     * It has no adaptable method, so it never participates in DexKit scanning and never blocks
     * adaptation. Used for hosts whose real code is packed and therefore unresolvable statically.
     */
    PRESET_AUX("内置增强"),
}

data class MethodQuery(val className: String = "", val methodName: String = "", val returnType: String = "void",
    val parameters: List<String> = emptyList(), val strings: List<String> = emptyList()) {
    fun validate() {
        require(className.length <= 240 && methodName.length <= 120 && returnType.length <= 240)
        require(className.isNotBlank() || strings.any { it.isNotBlank() }) { "至少提供类名或一个 Dex 字符串特征" }
        require(parameters.size <= 16 && parameters.all { it.isNotBlank() && it.length <= 240 })
        require(strings.size <= 8 && strings.all { it.isNotBlank() && it.length <= 256 })
        require(returnType.isNotBlank()) { "请填写返回类型" }
        require(methodName != "<init>" && methodName != "<clinit>") { "不支持构造方法" }
    }
}

data class AppRule(val id: String, val name: String, val enabled: Boolean = false, val priority: Int = 50,
    val query: MethodQuery, val action: HookAction = HookAction.OBSERVE, val value: String = "",
    val argumentIndex: Int = 0, val argumentEquals: String? = null,
    val failurePolicy: FailurePolicy = FailurePolicy.SKIP_RULE, val descriptor: String? = null,
    val presetId: String? = null, val logArguments: Boolean = false, val logResult: Boolean = false) {
    /** Dependency bindings describe one interception target; they are not part of its identity. */
    val targetDescriptor: String? get() = descriptor?.substringBefore('\n')
    fun validate() {
        require(id.matches(Regex("[a-zA-Z0-9-]{1,64}")))
        require(name.isNotBlank() && name.length <= 80) { "规则名称需为 1 至 80 字符" }
        require(priority in -1000..1000 && value.length <= 1024)
        require(argumentIndex in 0..15 && (argumentEquals?.length ?: 0) <= 256)
        if (argumentEquals != null) require(argumentIndex < query.parameters.size) { "条件参数序号超出方法参数范围" }
        // An auxiliary feature has no host method to locate; its query stays empty on purpose.
        if (action != HookAction.PRESET_AUX) query.validate()
        else require(presetId != null && descriptor == null) { "内置增强不属于方法规则" }
        when (action) {
            HookAction.RETURN_STRING -> require(query.returnType == "java.lang.String") { "文本动作要求 String 返回类型" }
            HookAction.RETURN_BOOLEAN -> require(query.returnType == "boolean" && value in listOf("true", "false")) { "布尔动作要求 boolean 类型和 true/false 值" }
            HookAction.RETURN_INT -> require(query.returnType == "int" && value.toIntOrNull() != null) { "整数动作要求 int 类型和有效整数" }
            HookAction.RETURN_LONG -> require(query.returnType == "long" && value.toLongOrNull() != null)
            HookAction.PRESET -> require(presetId != null) { "内置动作只能用于预设规则" }
            HookAction.SKIP_VOID -> require(query.returnType == "void") { "跳过执行要求 void 返回类型" }
            HookAction.RETURN_NULL -> require(query.returnType !in listOf("void", "boolean", "byte", "short", "int", "long", "float", "double", "char")) { "基本类型不能返回 null" }
            HookAction.OBSERVE -> Unit
            HookAction.MODIFY_RETURN -> ReturnValue.parse(query.returnType, value)
            HookAction.BLOCK_EXECUTION -> Unit
            HookAction.PRESET_AUX -> Unit
        }
        descriptor?.let { require(it.length <= 2048 && it.startsWith("L") && it.contains(";->") && it.contains('(')) }
    }
    fun result(): Any? = when (action) {
        HookAction.RETURN_STRING -> value
        HookAction.RETURN_BOOLEAN -> value.toBooleanStrict()
        HookAction.RETURN_INT -> value.toInt()
        HookAction.RETURN_LONG -> value.toLong()
        HookAction.MODIFY_RETURN -> ReturnValue.parse(query.returnType, value)
        HookAction.PRESET_AUX -> null
        HookAction.BLOCK_EXECUTION -> when (query.returnType) {
            "boolean" -> false; "byte" -> 0.toByte(); "short" -> 0.toShort(); "int" -> 0; "long" -> 0L
            "float" -> 0f; "double" -> 0.0; "char" -> '\u0000'; else -> null
        }
        else -> null
    }
}

data class AppProfile(val packageName: String, val revision: Long = 1, val enabled: Boolean = false,
    val fingerprint: Fingerprint? = null, val rules: List<AppRule> = emptyList(),
    val subprocesses: Boolean = false, val delayMs: Int = 0, val retryCount: Int = 3,
    val diagnostics: Boolean = true, val resolverVersion: Int = 2,
    val stealth: AppStealth = AppStealth(),
    val dump: DumpPolicy = DumpPolicy(),
    val forcePresets: Boolean = false,
    val enabledExtensions: Set<CustomExtension> = emptySet(),
    val extensionsEnabled: Boolean = true,
    val extensionAlgorithms: Map<CustomExtension, Set<String>> = emptyMap(),
    val extensionSettings: ExtensionSettings = ExtensionSettings()) {
    companion object {
        /** Enough headroom for the largest preset plus the full custom-rule budget. */
        const val MAX_RULES = 96
        const val MAX_CUSTOM_RULES = 32
    }
    fun validate() {
        require(packageName.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) { "应用包名无效" }
        require(packageName != Contract.MANAGER_PACKAGE) { "不能配置 Hookit 自身" }
        require(revision > 0 && resolverVersion == 2)
        require(delayMs in 0..30000 && retryCount in 0..10)
        stealth.validate()
        dump.validate()
        extensionSettings.validate()
        require(extensionAlgorithms.all { (extension, labels) ->
            extension in ExtensionAlgorithms.families && labels.isNotEmpty() &&
                ExtensionAlgorithms.choices(extension).containsAll(labels)
        }) { "扩展算法筛选无效" }
        require(rules.size <= MAX_RULES && rules.map { it.id }.distinct().size == rules.size)
        require(rules.count { it.presetId == null } <= MAX_CUSTOM_RULES) { "自定义规则最多 $MAX_CUSTOM_RULES 条" }
        fingerprint?.let { it.validate(); require(it.packageName == packageName) }
        rules.forEach(AppRule::validate)
        PresetCatalog.validate(this)
        require(!forcePresets || PresetCatalog.find(packageName) != null) { "强制启用仅用于预设应用" }
        // Enablement is user intent. Unresolved enabled rules are never installed by the runtime.
        require(!enabled || hasConfiguredFeatures) { "请先添加规则或选择扩展" }
        rules.filter { it.enabled && it.action != HookAction.OBSERVE && it.descriptor != null }.groupBy { it.targetDescriptor }.values.forEach {
            // YouTube component options share one parser and exactly the same serialized bindings.
            // AppRuntime groups this descriptor into one engine; SocialPresetHooks applies the
            // enabled option set together and invokes the host parser once.
            val sharedComponent = packageName == SocialPresets.YOUTUBE && it.map { rule -> rule.descriptor }.distinct().size == 1 && it.all { rule ->
                rule.action == HookAction.PRESET && rule.id in SocialPresets.componentIds && SocialPresets.owns(rule)
            }
            require(it.size <= 1 || sharedComponent) { "同一方法只能启用一条返回替换规则" }
        }
    }
    val activeExtensions get() = if (extensionsEnabled) enabledExtensions else emptySet()
    val hasConfiguredFeatures get() = enabledExtensions.isNotEmpty() || rules.isNotEmpty()
    val hasEnabledFeatures get() = activeExtensions.isNotEmpty() || rules.any { it.enabled }
    val hasCustomConfiguration get() = enabledExtensions.isNotEmpty() || rules.any { it.presetId == null }
    val adapted get() = (forcePresets || fingerprint != null) && hasConfiguredFeatures &&
        rules.filter { it.enabled && it.action != HookAction.PRESET_AUX }.all { it.descriptor != null }
    fun processAllowed(process: String) = process == packageName || subprocesses && process.startsWith("$packageName:")
    fun withRemainingRules(remaining: List<AppRule>) =
        copy(rules = remaining, enabled = enabled && (enabledExtensions.isNotEmpty() || remaining.isNotEmpty()))
    fun withExtension(extension: CustomExtension, selected: Boolean): AppProfile {
        val next = if (selected) enabledExtensions + extension else enabledExtensions - extension
        return copy(enabledExtensions = next, enabled = enabled && (next.isNotEmpty() || rules.isNotEmpty()))
    }
    fun withExtensionAlgorithms(extension: CustomExtension, algorithms: Set<String>): AppProfile {
        val all = ExtensionAlgorithms.choices(extension).toSet()
        require(algorithms.isNotEmpty() && all.containsAll(algorithms)) { "请选择至少一个有效的算法分类" }
        return copy(extensionAlgorithms = if (algorithms == all) extensionAlgorithms - extension
            else extensionAlgorithms + (extension to algorithms.toSet()))
    }
    fun invalidate() = copy(enabled = false, fingerprint = null, rules = rules.map { it.copy(descriptor = null) })
}

/** Per-app, bounded, checksummed transport; no executable code or class deserialization. */
object ProfileCodec {
    const val MAX_SIZE = 131072
    /** v7: named extensions; v8: algorithm filters; v9: bounded recording and behavior settings. */
    const val VERSION = 9
    fun group(pkg: String) = "hookit-app-$pkg"
    fun encode(p: AppProfile): String = encode(p, VERSION)
    /**
     * Writes the wire format of [target]. Only tests use a version below [VERSION], which is how the
     * backwards-compatibility contract is exercised against a real payload instead of a guess.
     */
    internal fun encode(p: AppProfile, target: Int): String {
        p.validate()
        require(target in 3..VERSION) { "不支持写入配置版本 $target" }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeInt(target); d.writeUTF(p.packageName); d.writeLong(p.revision); d.writeBoolean(p.enabled)
            d.writeBoolean(p.subprocesses); d.writeInt(p.delayMs); d.writeInt(p.retryCount); d.writeBoolean(p.diagnostics); d.writeInt(p.resolverVersion)
            d.writeBoolean(p.fingerprint != null)
            p.fingerprint?.let { f ->
                d.writeLong(f.userSerial); d.writeLong(f.versionCode); d.strings(f.signers)
                d.writeInt(f.sources.size); f.sources.forEach { d.writeUTF(it.name); d.writeUTF(it.sha256) }
            }
            d.writeInt(p.rules.size)
            p.rules.forEach { r ->
                d.writeUTF(r.id); d.writeUTF(r.name); d.writeBoolean(r.enabled); d.writeInt(r.priority)
                d.writeUTF(r.query.className); d.writeUTF(r.query.methodName); d.writeUTF(r.query.returnType)
                d.strings(r.query.parameters); d.strings(r.query.strings)
                d.writeUTF(r.action.name); d.writeUTF(r.value); d.writeInt(r.argumentIndex)
                d.nullable(r.argumentEquals); d.writeUTF(r.failurePolicy.name); d.nullable(r.descriptor); d.nullable(r.presetId)
                d.writeBoolean(r.logArguments); d.writeBoolean(r.logResult)
            }
            if (target >= 5) {
                d.writeInt(p.stealth.features.size)
                p.stealth.features.sortedBy { it.ordinal }.forEach { d.writeUTF(it.name) }
                d.writeInt(p.dump.passes); d.writeBoolean(p.dump.heapScan); d.writeBoolean(p.dump.objectScan)
                d.writeBoolean(p.dump.forceRefill); d.writeBoolean(p.dump.stopWhenStable)
            }
            if (target >= 4) d.writeBoolean(p.forcePresets)
            if (target == 6) d.writeBoolean(p.activeExtensions.any { it in CustomExtension.algorithmFamilies })
            if (target >= 7) {
                d.writeBoolean(p.extensionsEnabled)
                d.strings(p.enabledExtensions.map { it.name }.sorted())
            }
            if (target >= 8) {
                d.writeInt(p.extensionAlgorithms.size)
                p.extensionAlgorithms.entries.sortedBy { it.key.name }.forEach { (extension, algorithms) ->
                    d.writeUTF(extension.name)
                    d.strings(algorithms.sorted())
                }
            }
            if (target >= 9) p.extensionSettings.write(d)
        }
        val bytes = out.toByteArray()
        return (SnapshotCodec.sha256(bytes) + ":" + Base64.getEncoder().encodeToString(bytes)).also { require(it.length <= MAX_SIZE) }
    }
    fun decode(s: String): AppProfile {
        require(s.length in 66..MAX_SIZE && s[64] == ':') { "配置大小或格式无效" }
        val bytes = Base64.getDecoder().decode(s.substring(65))
        require(SnapshotCodec.sha256(bytes) == s.take(64)) { "配置校验失败" }
        return DataInputStream(ByteArrayInputStream(bytes)).use { d ->
            val version = d.readInt()
            require(version in 2..VERSION) { "未知配置版本" }
            val pkg = d.readUTF(); val rev = d.readLong(); val enabled = d.readBoolean()
            val sub = d.readBoolean(); val delay = d.readInt(); val retries = d.readInt(); val diag = d.readBoolean(); val resolver = d.readInt()
            val fp = if (d.readBoolean()) Fingerprint(pkg, d.readLong(), d.readLong(), d.strings(8), List(d.count(64)) { CodeSource(d.readUTF(), d.readUTF()) }) else null
            val rules = List(d.count(AppProfile.MAX_RULES)) {
                val id = d.readUTF(); val name = d.readUTF(); val on = d.readBoolean(); val priority = d.readInt()
                val query = MethodQuery(d.readUTF(), d.readUTF(), d.readUTF(), d.strings(16), d.strings(8))
                AppRule(id, name, on, priority, query, HookAction.valueOf(d.readUTF()), d.readUTF(), d.readInt(), d.nullable(), FailurePolicy.valueOf(d.readUTF()), d.nullable(), d.nullable(),
                    version >= 3 && d.readBoolean(), version >= 3 && d.readBoolean())
            }
            val stealth = if (version >= 5) {
                val features = LinkedHashSet<StealthFeature>()
                repeat(d.count(StealthFeature.maxWireFeatures)) { StealthFeature.fromWire(d.readUTF())?.let(features::add) }
                AppStealth(features)
            } else AppStealth()
            val dump = if (version >= 5) DumpPolicy(d.readInt().coerceIn(DumpLimits.MIN_PASSES, DumpLimits.MAX_PASSES),
                d.readBoolean(), d.readBoolean(), d.readBoolean(), d.readBoolean()) else DumpPolicy()
            val force = version >= 4 && d.readBoolean()
            val extensionsEnabled = version < 7 || d.readBoolean()
            val extensions = when {
                version >= 7 -> d.strings(CustomExtension.entries.size).map { name ->
                    requireNotNull(CustomExtension.fromWire(name)) { "未知扩展：$name" }
                }.let { choices -> choices.toSet().also { require(it.size == choices.size) { "扩展重复" } } }
                version == 6 && d.readBoolean() -> CustomExtension.algorithmFamilies
                else -> emptySet()
            }
            val algorithms = buildMap {
                if (version >= 8) repeat(d.count(ExtensionAlgorithms.families.size)) {
                    val family = requireNotNull(CustomExtension.fromWire(d.readUTF())) { "未知扩展类型" }
                    val choices = ExtensionAlgorithms.choices(family)
                    val labels = d.strings(choices.size)
                    require(labels.distinct().size == labels.size && put(family, labels.toSet()) == null) { "算法筛选重复" }
                }
            }
            val extensionSettings = if (version >= 9) ExtensionSettings.read(d) else ExtensionSettings()
            require(d.available() == 0) { "配置含多余数据" }
            PresetCatalog.migrateRetired(AppProfile(pkg, rev, enabled, fp, rules, sub, delay, retries, diag, resolver, stealth, dump, force,
                extensions, extensionsEnabled, algorithms, extensionSettings))
                .also(AppProfile::validate)
        }
    }
    private fun DataOutputStream.strings(v: List<String>) { writeInt(v.size); v.forEach(::writeUTF) }
    private fun DataOutputStream.nullable(v: String?) { writeBoolean(v != null); if (v != null) writeUTF(v) }
    private fun DataInputStream.count(max: Int) = readInt().also { require(it in 0..max) }
    private fun DataInputStream.strings(max: Int) = List(count(max)) { readUTF() }
    private fun DataInputStream.nullable() = if (readBoolean()) readUTF() else null
}
