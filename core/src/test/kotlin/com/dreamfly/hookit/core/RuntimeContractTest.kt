package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

class RuntimeContractTest {
    private val fingerprint = Fingerprint(Contract.DEMO_PACKAGE, 0L, 1, listOf("a".repeat(64)), listOf(CodeSource("base", "b".repeat(64))))
    private val rule = Rule("greeting", true, 50, Action.REPLACE_STRING, "changed", null)
    private fun snapshot(rules: List<Rule> = listOf(rule)) = Snapshot(1, true,
        Adaptation(fingerprint, "Lcom/dreamfly/hookit/demo/DemoLogic;->greeting(Ljava/lang/String;)Ljava/lang/String;"), rules)

    @Test fun codecRoundTripPreservesUnicodeAndConditions() {
        val value = snapshot(listOf(rule.copy(replacement = "你好 🌱", argumentEquals = "Hello")))
        assertEquals(value, SnapshotCodec.decode(SnapshotCodec.encode(value)))
    }
    @Test fun rejectsTamperingOversizeAndUnknownSchema() {
        val valid = SnapshotCodec.encode(snapshot())
        assertThrows(IllegalArgumentException::class.java) { SnapshotCodec.decode("0".repeat(64) + valid.substring(64)) }
        assertThrows(IllegalArgumentException::class.java) { SnapshotCodec.decode("x".repeat(SnapshotCodec.MAX_ENCODED + 1)) }
        val unknown = ByteArrayOutputStream().apply { DataOutputStream(this).writeInt(100) }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { SnapshotCodec.decode(SnapshotCodec.sha256(unknown) + ":" + Base64.getEncoder().encodeToString(unknown)) }
    }
    @Test fun rejectsConflictingReplacements() {
        assertThrows(IllegalArgumentException::class.java) { snapshot(listOf(rule, rule.copy(id = "other"))).validate() }
    }
    @Test fun sameVersionDifferentDexOrSignerInvalidates() {
        val value = snapshot()
        assertFalse(value.matches(fingerprint.copy(sources = listOf(CodeSource("base", "c".repeat(64))))))
        assertFalse(value.matches(fingerprint.copy(signers = listOf("d".repeat(64)))))
        assertFalse(value.matches(fingerprint.copy(userSerial = 10L)))
        assertFalse(value.matches(fingerprint.copy(sources = fingerprint.sources + CodeSource("split:feature", "e".repeat(64)))))
    }
    @Test fun originalIsCalledExactlyOnceAndItsExceptionPropagates() {
        var calls = 0
        val engine = RuleEngine(snapshot(listOf(rule.copy(argumentEquals = "other"))))
        val failure = IllegalStateException("original")
        val caught = assertThrows(IllegalStateException::class.java) { engine.invoke("input") { calls++; throw failure } }
        assertSame(failure, caught); assertEquals(1, calls)
    }
    @Test fun replacementSkipsOriginalAndDisableRestoresIt() {
        var calls = 0; val engine = RuleEngine(snapshot())
        assertEquals("changed", engine.invoke("input") { calls++; "original" })
        assertEquals(0, calls)
        engine.disable()
        assertEquals("original", engine.invoke("input") { calls++; "original" }); assertEquals(1, calls)
    }
    @Test fun failedRuleDoesNotPreventIndependentRule() {
        val bad = rule.copy(id = "bad", priority = 100, action = Action.OBSERVE)
        val failures = mutableListOf<String>()
        val engine = RuleEngine(snapshot(listOf(bad, rule)), failures::add) { current, _ ->
            if (current.id == "bad") error("broken condition") else true
        }
        assertEquals("changed", engine.invoke("input") { error("must not call") })
        assertEquals(listOf("bad"), failures)
    }
    @Test fun quarantinesOnlyFailedRuleAndSwallowsDiagnosticFailure() {
        var evaluations = 0; var originalCalls = 0
        val engine = RuleEngine(snapshot(listOf(rule.copy(failurePolicy = FailurePolicy.QUARANTINE_SESSION))),
            { error("diagnostics failed") }) { _, _ -> evaluations++; error("rule failed") }
        repeat(2) { assertEquals("original", engine.invoke("input") { originalCalls++; "original" }) }
        assertEquals(1, evaluations); assertEquals(2, originalCalls)
    }
    @Test fun priorityOrderIsDeterministicForObservers() {
        val seen = mutableListOf<String>()
        val observer = rule.copy(action = Action.OBSERVE)
        val engine = RuleEngine(snapshot(listOf(observer.copy(id = "z", priority = 1), observer.copy(id = "b", priority = 2), observer.copy(id = "a", priority = 2))),
            condition = { current, _ -> seen.add(current.id); true })
        assertEquals("original", engine.invoke("input") { "original" })
        assertEquals(listOf("a", "b", "z"), seen)
    }
    @Test fun descriptorOutsideDemoScopeIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            snapshot().copy(adaptation = Adaptation(fingerprint, "Ljava/lang/String;->toString()Ljava/lang/String;")).validate()
        }
    }
}
