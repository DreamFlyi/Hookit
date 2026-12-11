package com.dreamfly.hookit.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Only controlled string replacement. The downstream call always stays outside rule recovery. */
class RuleEngine(
    private val snapshot: Snapshot,
    private val onRuleFailure: (String) -> Unit = {},
    private val condition: (Rule, String?) -> Boolean = { rule, arg -> rule.argumentEquals == null || rule.argumentEquals == arg },
) {
    private val active = AtomicBoolean(snapshot.enabled)
    private val quarantined = ConcurrentHashMap.newKeySet<String>()
    private val ordered = snapshot.rules.sortedWith(compareByDescending<Rule> { it.priority }.thenBy { it.id })
    fun disable() { active.set(false) }

    fun invoke(argument: String?, original: () -> Any?): Any? {
        if (!active.get()) return original()
        for (rule in ordered) {
            if (!rule.enabled || rule.id in quarantined) continue
            val applies = try { condition(rule, argument) } catch (e: Exception) {
                if (rule.failurePolicy == FailurePolicy.QUARANTINE_SESSION) quarantined.add(rule.id)
                try { onRuleFailure(rule.id) } catch (_: Exception) { /* Diagnostic failure cannot break the host. */ }
                false
            }
            if (applies && rule.action == Action.REPLACE_STRING) {
                // Best-effort stop. A call already past this check may finish its replacement.
                return if (active.get()) rule.replacement else original()
            }
        }
        return original()
    }
}
