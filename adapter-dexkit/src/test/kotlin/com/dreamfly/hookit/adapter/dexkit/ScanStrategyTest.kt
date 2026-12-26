package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.*
import org.junit.Assert.*
import org.junit.Test

class ScanStrategyTest {
    private fun rule(id: String) = PresetCatalog.entries.flatMap { it.rules }.single { it.id == id }

    @Test fun unanchoredAndWeakStringRulesCannotGuessAnotherMethod() {
        for (id in listOf("music-player-switch", "mail-ad-gate", "wps-member-list")) {
            val rule = rule(id)
            val plan = ScanStrategy.plan(rule, true)
            assertEquals(id, rule.query.methodName, plan.method)
            assertEquals(id, rule.query.className, plan.owner)
            assertNull(plan.namespace)
            assertFalse(plan.accepts(rule.query, rule.query.copy(methodName = "unrelated")))
        }
    }

    @Test fun aStringAnchoredRoleDoesNotPreferAnObfuscatedOldName() {
        val rule = rule("music-cold-v1")
        val plan = ScanStrategy.plan(rule, true)
        assertNull(plan.method)
        assertTrue(plan.accepts(rule.query, rule.query.copy(className = "${plan.namespace}Changed", methodName = "x")))
        assertFalse(plan.accepts(rule.query, rule.query.copy(className = "${plan.namespace!!.dropLast(1)}other.Changed")))
        assertFalse(plan.accepts(rule.query, rule.query.copy(returnType = "int")))
    }

    @Test fun referenceVersionAndCustomRulesKeepExactConstraints() {
        val original = rule("music-cold-v1")
        for (rule in listOf(original, original.copy(presetId = null))) {
            val plan = ScanStrategy.plan(rule, rule.presetId == null)
            assertEquals(rule.query.className, plan.owner)
            assertEquals(rule.query.methodName, plan.method)
            assertEquals(rule.query.strings, plan.anchors)
        }
    }

    @Test fun onlyExplicitTypedClassRolesMayRenameWithoutMethodStrings() {
        val rule = rule("wps-en-feature")
        val plan = ScanStrategy.plan(rule, true)
        assertEquals(PresetCompatibility.Kind.CLASS_SHAPE, plan.kind)
        assertTrue(plan.accepts(rule.query, rule.query.copy(methodName = "renamed")))
        assertFalse(plan.accepts(rule.query, rule.query.copy(className = "other.Owner")))
    }

    @Test fun camScannerExpiryRejectsTheSameKeyInTheDaysCalculation() {
        val rule = rule("cam-expire")
        val plan = ScanStrategy.plan(rule, true)
        // Both 7.31.0 methods read tkreds3sdvv22ccsx3xd3 and have the ()J shape.
        val timestamp = "Lcom/intsig/comm/account_data/AccountPreference;->o800o8O()J"
        val duration = "Lcom/intsig/comm/account_data/AccountHelper;->\u3007\u3007888()J"
        val candidates = listOf(duration, timestamp).filter { plan.accepts(rule.query, MethodSignature.parse(it)) }
        assertEquals(listOf(timestamp), candidates)
        assertEquals(timestamp, AdaptationPolicy.selectUnique(candidates))
        assertNull(plan.method)
        assertEquals(rule.query.strings, plan.anchors)
        val renamed = "Lcom/intsig/comm/account_data/AccountPreference;->renamedExpiry()J"
        assertTrue(plan.accepts(rule.query, MethodSignature.parse(renamed)))
        // Another matching getter in the owner must still stop adaptation as ambiguous.
        assertNull(AdaptationPolicy.selectUnique(candidates + renamed))
    }
}
