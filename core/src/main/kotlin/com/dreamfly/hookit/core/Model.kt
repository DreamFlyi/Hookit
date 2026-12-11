package com.dreamfly.hookit.core

object Contract {
    const val ALGORITHM_LOG_CATEGORY = "Algorithm"
    const val EXTENSION_LOG_CATEGORY = "Extension"
    const val DUMP_REQUEST_KEY = "dump-request-v1"
    const val DEMO_PACKAGE = "com.dreamfly.hookit.demo"
    const val MANAGER_PACKAGE = "com.dreamfly.hookit"
    const val PREF_GROUP = "hookit-m0"
    const val GLOBAL_STEALTH_GROUP = "hookit-stealth"
    const val GLOBAL_STEALTH_KEY = "settings"
    const val SNAPSHOT_KEY = "snapshot"
    const val RESOLVER = 1
    const val MAX_RULES = 16
}

data class CodeSource(val name: String, val sha256: String)
data class Fingerprint(
    val packageName: String,
    /** Stable profile serial from UserManager; unlike an app UID it survives UID allocation changes. */
    val userSerial: Long,
    val versionCode: Long,
    val signers: List<String>,
    val sources: List<CodeSource>,
) {
    fun validate() {
        require(packageName.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) { "应用包名无效" }
        require(userSerial >= 0 && versionCode > 0)
        require(signers.isNotEmpty() && signers.size <= 8 && signers == signers.sorted().distinct())
        require(sources.isNotEmpty() && sources.size <= 64)
        require(sources.map { it.name } == sources.map { it.name }.sorted().distinct())
        require(sources.any { it.name == "base" })
        (signers + sources.map { it.sha256 }).forEach { require(it.matches(Regex("[0-9a-f]{64}"))) }
    }
}

enum class Action { OBSERVE, REPLACE_STRING }
enum class FailurePolicy { SKIP_RULE, QUARANTINE_SESSION }
data class Rule(
    val id: String,
    val enabled: Boolean,
    val priority: Int,
    val action: Action,
    val replacement: String,
    val argumentEquals: String?,
    val failurePolicy: FailurePolicy = FailurePolicy.SKIP_RULE,
)
data class Adaptation(val fingerprint: Fingerprint, val descriptor: String, val resolverVersion: Int = Contract.RESOLVER)
data class Snapshot(val generation: Long, val enabled: Boolean, val adaptation: Adaptation, val rules: List<Rule>) {
    fun validate() {
        require(generation > 0)
        require(adaptation.fingerprint.packageName == Contract.DEMO_PACKAGE) { "旧协议仅支持原测试宿主" }
        adaptation.fingerprint.validate()
        require(adaptation.resolverVersion == Contract.RESOLVER) { "定位器版本不匹配" }
        require(adaptation.descriptor.matches(Regex("Lcom/dreamfly/hookit/demo/[A-Za-z0-9_$]+;->[A-Za-z0-9_$]+\\(Ljava/lang/String;\\)Ljava/lang/String;"))) { "不支持的方法签名" }
        require(rules.size in 1..Contract.MAX_RULES)
        require(rules.map { it.id }.distinct().size == rules.size)
        rules.forEach {
            require(it.id.matches(Regex("[a-zA-Z0-9-]{1,64}")))
            require(it.priority in -1000..1000)
            require(it.replacement.length <= 256 && (it.argumentEquals?.length ?: 0) <= 256)
        }
        require(rules.count { it.enabled && it.action == Action.REPLACE_STRING } <= 1) { "同一方法只能启用一条替换规则" }
    }
    fun matches(fingerprint: Fingerprint) = adaptation.fingerprint == fingerprint
}

interface SnapshotSource {
    fun read(): String?
    fun observe(onChanged: () -> Unit): AutoCloseable
}

fun interface HookLease { fun remove() }
class ConstructorInvocationBlocked : RuntimeException(null, null, false, false)
fun interface HookBackend {
    /** Return a lease only after registration succeeds; propagate failures so unresolved targets can retry. */
    fun install(method: java.lang.reflect.Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease
    fun installContext(method: java.lang.reflect.Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease =
        install(method) { args, original -> interceptor(null, args, original) }
    /** Must throw on registration failure; callers will invoke only after a confirmed registration. */
    fun blockConstructor(constructor: java.lang.reflect.Constructor<*>, thread: Thread): HookLease =
        throw UnsupportedOperationException("当前后端不支持构造器拦截")
}
