package com.dreamfly.hookit.core

import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** One engine per resolved method. Original invocation is outside all recovery blocks. */
class AppRuleEngine(rules: List<AppRule>, private val log: (AppRule, String) -> Unit = { _, _ -> },
    private val logEnabled: () -> Boolean = { true }, private val failed: (String) -> Unit = {}) {
    private val active = AtomicBoolean(true)
    private val quarantine = ConcurrentHashMap.newKeySet<String>()
    private val ordered = rules.filter { it.enabled }
        .sortedWith(compareByDescending<AppRule> { it.priority }.thenBy { it.id }).toTypedArray()
    private val hasObservers = ordered.any { it.logArguments || it.logResult }
    fun disable() { active.set(false) }
    fun invoke(args: Array<Any?>, preset: ((AppRule, Array<Any?>, () -> Any?) -> Any?)? = null, original: () -> Any?): Any? {
        if (!active.get() || ordered.isEmpty()) return original()
        // Do not inspect/format host values when diagnostics are suppressed.
        val observe = hasObservers && runCatching(logEnabled).getOrDefault(false)
        // Most preset calls do not log. Avoid three temporary lists per hot hook invocation,
        // and allocate the observer list only once a matching rule actually requests output.
        var observers: MutableList<AppRule>? = null
        var selected: AppRule? = null
        var replacementValue: Any? = null
        var originalResult: Any? = null
        var modifiedRule: AppRule? = null
        for (rule in ordered) {
            if (rule.id in quarantine) continue
            try {
                val match = rule.argumentEquals == null || args.getOrNull(rule.argumentIndex)?.let {
                    // Conditions never invoke an arbitrary application's toString implementation.
                    when (it) { is String, is Byte, is Short, is Int, is Long, is Float, is Double, is Boolean, is Char -> it.toString(); else -> null }
                } == rule.argumentEquals
                if (observe && match && (rule.logArguments || rule.logResult)) {
                    val list = observers ?: ArrayList<AppRule>().also { observers = it }
                    list += rule
                }
                if (selected == null && match && rule.action != HookAction.OBSERVE) {
                    if (rule.action == HookAction.PRESET) {
                        if (preset != null) selected = rule
                    } else {
                        replacementValue = rule.result()
                        selected = rule
                    }
                    if (selected != null && !observe) break
                }
            } catch (_: Exception) {
                if (rule.failurePolicy == FailurePolicy.QUARANTINE_SESSION) quarantine.add(rule.id)
                runCatching { failed(rule.id) }
            }
        }
        val argumentText = if (observers?.any { it.logArguments } == true) runCatching { HookLog.arguments(args) }.getOrNull() else null
        fun emit(rule: AppRule, outcome: () -> String = { "" }) {
            try {
                if (!active.get() || !logEnabled()) return
                val header = "${rule.name} ${rule.targetDescriptor ?: rule.query.methodName}"
                val resultText = outcome()
                val argumentBudget = (4000 - header.length - resultText.length - 2).coerceAtLeast(0)
                log(rule, buildString {
                    append(header)
                    if (rule.logArguments && argumentText != null && argumentBudget > 0) {
                        append('\n').append(HookLog.truncate(argumentText, argumentBudget))
                    }
                    if (resultText.isNotEmpty()) append('\n').append(resultText)
                })
            }
            catch (_: Exception) { } catch (_: LinkageError) { }
        }
        // Argument-only observers can diagnose a call even if the host never returns.
        observers?.forEach { if (!it.logResult) emit(it) }
        // Preserve the exact result/throwable and invoke the original at most once.
        val result = try {
            when {
                selected == null || !active.get() -> original()
                selected.action == HookAction.PRESET -> checkNotNull(preset)(selected, args, original)
                selected.action == HookAction.MODIFY_RETURN -> {
                    val before = original()
                    if (observe && selected.logResult) {
                        originalResult = before
                        modifiedRule = selected
                    }
                    replacementValue
                }
                else -> replacementValue
            }
        } catch (error: Throwable) {
            observers?.forEach { rule -> if (rule.logResult) emit(rule) { "throws=${error.javaClass.name}" } }
            throw error
        }
        observers?.forEach { rule -> if (rule.logResult) emit(rule) {
            val returned = if (rule.query.returnType == "void") "void" else HookLog.value(result)
            if (rule === modifiedRule) "original=${HookLog.value(originalResult)}\nreturn=$returned" else "return=$returned"
        } }
        return result
    }
}

object MethodResolver {
    private fun type(name: String, loader: ClassLoader): Class<*> = when (name) {
        "void" -> Void.TYPE; "boolean" -> Boolean::class.javaPrimitiveType!!; "byte" -> Byte::class.javaPrimitiveType!!
        "short" -> Short::class.javaPrimitiveType!!; "int" -> Int::class.javaPrimitiveType!!; "long" -> Long::class.javaPrimitiveType!!
        "float" -> Float::class.javaPrimitiveType!!; "double" -> Double::class.javaPrimitiveType!!; "char" -> Char::class.javaPrimitiveType!!
        else -> if (name.endsWith("[]")) java.lang.reflect.Array.newInstance(type(name.dropLast(2), loader), 0).javaClass else Class.forName(name, false, loader)
    }
    private fun descriptor(c: Class<*>): String = when (c) {
        Void.TYPE -> "V"; Boolean::class.javaPrimitiveType -> "Z"; Byte::class.javaPrimitiveType -> "B"
        Short::class.javaPrimitiveType -> "S"; Int::class.javaPrimitiveType -> "I"; Long::class.javaPrimitiveType -> "J"
        Float::class.javaPrimitiveType -> "F"; Double::class.javaPrimitiveType -> "D"; Char::class.javaPrimitiveType -> "C"
        else -> if(c.isArray) c.name.replace('.', '/') else "L${c.name.replace('.', '/')};"
    }
    @Suppress("UNUSED_PARAMETER")
    fun resolve(rule: AppRule, loader: ClassLoader, crossVersion: Boolean = false): Method {
        QqMusicTargets.resolvedRule(rule)?.let { return resolve(it, loader) }
        SocialPresets.resolvedRule(rule)?.let { return resolve(it, loader) }
        PresetCompatibility.resolvedRule(rule)?.let { return resolve(it, loader) }
        val resolved = requireNotNull(rule.descriptor)
        val owner = resolved.substringAfter('L').substringBefore(';').replace('/', '.')
        val name = resolved.substringAfter("->").substringBefore('(')
        require(rule.query.className.isBlank() || owner == rule.query.className) { "定位类与规则不一致" }
        require(rule.query.methodName.isBlank() || name == rule.query.methodName) { "定位方法与规则不一致" }
        val klass = Class.forName(owner, false, loader)
        val declaringLoader = klass.classLoader ?: loader
        val parameters = rule.query.parameters.map { type(it, declaringLoader) }.toTypedArray()
        val returnType = type(rule.query.returnType, declaringLoader)
        val named = klass.getDeclaredMethod(name, *parameters)
        // Reflection's name/parameter lookup prefers the most specific return type. DEX also
        // distinguishes the generated bridge method, so fall back to its complete signature.
        val method = named.takeIf { it.returnType == returnType } ?: requireNotNull(klass.declaredMethods.singleOrNull {
            it.name == name && it.returnType == returnType && it.parameterTypes.contentEquals(parameters)
        }) { "方法返回类型与规则不一致" }
        HookTargetPolicy.validate(method)
        val full = descriptor(klass) + "->" + method.name + "(" + method.parameterTypes.joinToString("") { descriptor(it) } + ")" + descriptor(method.returnType)
        require(full == resolved) { "方法签名与适配结果不一致" }
        require(!java.lang.reflect.Modifier.isAbstract(method.modifiers) && !java.lang.reflect.Modifier.isNative(method.modifiers)) { "不支持 abstract/native 方法" }
        return method
    }
}
