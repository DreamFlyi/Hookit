package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

class CustomHookTest {
    private fun rule(id: String = "trace") = AppRule(id, "Trace", true,
        query = MethodQuery("org.example.Api", "call", "java.lang.String", listOf("java.lang.String")),
        logArguments = true, logResult = true)

    @Test fun importsDescriptorsWithPrimitiveObjectAndMultidimensionalArrays() {
        assertEquals(MethodQuery("org.example.Api\$Nested", "check", "java.lang.String[]",
            listOf("int", "int[][]", "java.lang.String", "boolean")),
            MethodSignature.parse("Lorg/example/Api\$Nested;->check(I[[ILjava/lang/String;Z)[Ljava/lang/String;"))
        assertEquals("void", MethodSignature.parse("Lorg/example/Api;->run()V").returnType)
        assertEquals(MethodQuery("org.example.Api", "run", "void"), MethodSignature.parse("invoke-virtual {p0}, Lorg/example/Api;->run()V # comment"))
    }
    @Test fun importsJavaReflectionAndNamedParameters() {
        val expected = MethodQuery("org.example.Api", "call", "java.lang.String", listOf("java.lang.String"))
        assertEquals(expected, MethodSignature.parse("public static java.lang.String org.example.Api.call(java.lang.String) throws java.io.IOException"))
        assertEquals(expected, MethodSignature.parse("String org.example.Api.call(final String input);"))
        assertEquals(expected, MethodSignature.parse("org.example.Api#call(String): java.lang.String"))
    }
    @Test fun invalidSignaturesDoNotPartiallyImport() {
        listOf("Lorg/example/A;->bad(V)I", "Lorg/example/A;->bad([V)I", "Lorg/example/A;->bad()Vjunk",
            "Lorg/example/A;-><init>()V", "void missing()", "java.util.List<String> org.example.A.bad()",
            "Lorg/example/A;->bad(Ljava/lang/String)I", "void org.example.A.bad(void)",
            "void[] org.example.A.bad()", "void org.example.A.bad(void[])",
            "org.example.A#bad(): void[][]").forEach { input ->
            assertThrows(input, IllegalArgumentException::class.java) { MethodSignature.parse(input) }
        }
    }
    @Test fun observationsRunAroundReplacementWithoutCallingOriginal() {
        val messages = mutableListOf<String>()
        val loggedRuleIds = mutableListOf<String>()
        val replace = rule("replace").copy(priority = 100, action = HookAction.RETURN_STRING, value = "new", logArguments = false, logResult = false)
        val engine = AppRuleEngine(listOf(replace, rule()), log = { rule, text ->
            loggedRuleIds.add(rule.id)
            messages.add(text)
        })
        assertEquals("new", engine.invoke(arrayOf("old")) { error("original must be skipped") })
        assertEquals(listOf("trace"), loggedRuleIds)
        assertTrue(messages.single().contains("args=[0=\"old\"]\nreturn=\"new\""))
    }
    @Test fun traceUsesEntryArgumentsAndRecordsUnchangedHostException() {
        val messages = mutableListOf<String>()
        val args = arrayOf<Any?>(intArrayOf(7))
        val failure = IllegalStateException("host message")
        val engine = AppRuleEngine(listOf(rule()), log = { _, text -> messages.add(text) })
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            engine.invoke(args) {
                (args[0] as IntArray)[0] = 8
                throw failure
            }
        })
        assertTrue(messages.single().contains("args=[0=[7]]\nthrows=java.lang.IllegalStateException"))
        assertFalse(messages.single().contains("host message"))
    }
    @Test fun blockExecutionSkipsOriginalAndReturnsTypeSafeDefaults() {
        val types = listOf(
            "boolean" to false, "byte" to 0.toByte(), "short" to 0.toShort(), "int" to 0,
            "long" to 0L, "float" to 0f, "double" to 0.0, "char" to '\u0000',
            "java.lang.String" to null, "void" to null
        )
        types.forEachIndexed { index, (type, expected) ->
            var calls = 0
            val rule = AppRule("block$index", "Block", true,
                query = MethodQuery("org.example.Api", "run", type), action = HookAction.BLOCK_EXECUTION)
            val actual = AppRuleEngine(listOf(rule)).invoke(emptyArray()) { calls++; error("must not run") }
            assertEquals(expected, actual)
            assertEquals(0, calls)
        }
    }

    @Test fun blockExecutionRoundTripsThroughProfileCodec() {
        val rule = AppRule("block", "拦截", true,
            query = MethodQuery("org.example.Api", "run", "int"),
            action = HookAction.BLOCK_EXECUTION)
        val profile = AppProfile("org.example.app", rules = listOf(rule))
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
    }
    @Test fun originalExceptionAndLoggingFailureCannotCauseSecondInvocation() {
        var calls = 0
        val error = IllegalStateException("host failure")
        val engine = AppRuleEngine(listOf(rule()), log = { _, _ -> throw IllegalStateException("logger") })
        assertSame(error, assertThrows(IllegalStateException::class.java) {
            engine.invoke(arrayOf("value")) { calls++; throw error }
        })
        assertEquals(1, calls)
    }
    @Test fun rulesWithoutLoggingNeverConsultTheDiagnosticsGate() {
        var checks = 0
        val silent = rule("silent").copy(action = HookAction.RETURN_STRING, value = "changed",
            logArguments = false, logResult = false)
        val disabled = rule("disabled").copy(enabled = false)
        val gate = { checks++; true }
        assertEquals("changed", AppRuleEngine(listOf(silent, disabled), logEnabled = gate)
            .invoke(emptyArray()) { error("original must be skipped") })
        assertEquals("original", AppRuleEngine(listOf(disabled), logEnabled = gate)
            .invoke(emptyArray()) { "original" })
        assertEquals(0, checks)
    }

    @Test fun quietLoggingPreservesReturnValueAndOriginalExceptionWithoutMessages() {
        val messages = mutableListOf<String>()
        val engine = AppRuleEngine(listOf(rule()), log = { _, text -> messages.add(text) }, logEnabled = { false })
        val result = Any()
        var calls = 0
        assertSame(result, engine.invoke(arrayOf("private input")) { calls++; result })
        val failure = IllegalArgumentException("private failure")
        assertSame(failure, assertThrows(IllegalArgumentException::class.java) {
            engine.invoke(arrayOf("private input")) { calls++; throw failure }
        })
        assertEquals(2, calls)
        assertTrue(messages.isEmpty())
    }

    @Test fun turningQuietDuringOriginalSuppressesResultLogging() {
        var enabled = true
        val messages = mutableListOf<String>()
        val argumentOnly = rule("input").copy(logResult = false)
        val engine = AppRuleEngine(listOf(argumentOnly, rule()), log = { _, text -> messages.add(text) }, logEnabled = { enabled })
        assertEquals("secret", engine.invoke(arrayOf("input")) { enabled = false; "secret" })
        assertEquals(1, messages.size)
        assertFalse(messages.single().contains("secret"))
    }

    @Test fun brokenLoggingGateDoesNotAffectHostInvocation() {
        val engine = AppRuleEngine(listOf(rule()), logEnabled = { error("diagnostics unavailable") })
        var calls = 0
        assertEquals("result", engine.invoke(emptyArray()) { calls++; "result" })
        assertEquals(1, calls)
    }

    @Test fun loggerDoesNotCallHostToStringAndHandlesCycles() {
        val hostile = object { override fun toString(): String = error("host method invoked") }
        assertTrue(HookLog.value(hostile).contains('@'))
        val cycle = arrayOfNulls<Any>(1).apply { this[0] = this }
        assertTrue(HookLog.value(cycle).length < 200)
        assertTrue(HookLog.value("a".repeat(10000)).length < 600)
    }
    @Test fun logFormattingEscapesStringsAndCapsNestedArguments() {
        assertEquals("\"\\\"\\\\\\t\\n\\u0000\"", HookLog.value("\"\\\t\n\u0000"))
        assertEquals("byte[3] {00 7f ff}", HookLog.value(byteArrayOf(0, 127, -1)))
        assertTrue(HookLog.value(ByteArray(17) { -1 }).endsWith(" ff …}"))
        val large = Array(16) { Array(16) { "\u0001".repeat(512) } }
        assertTrue(HookLog.value(large).length <= 600)
        assertTrue(HookLog.arguments(Array<Any?>(16) { large }).length <= 2200)
    }
    @Test fun disabledAndNonmatchingRulesDoNotLog() {
        val messages = mutableListOf<String>()
        val engine = AppRuleEngine(listOf(rule().copy(argumentEquals = "match")), log = { _, text -> messages.add(text) })
        engine.invoke(arrayOf("other")) { "result" }
        engine.disable()
        engine.invoke(arrayOf("match")) { "result" }
        assertTrue(messages.isEmpty())
    }
    @Test fun versionThreeRoundTripsLoggingAndVersionTwoDefaultsToOff() {
        val profile = AppProfile("org.example.app", rules = listOf(rule()))
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
        val old = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { d ->
                d.writeInt(2); d.writeUTF("org.example.app"); d.writeLong(10); d.writeBoolean(false)
                d.writeBoolean(false); d.writeInt(0); d.writeInt(3); d.writeBoolean(true); d.writeInt(2); d.writeBoolean(false)
                d.writeInt(1)
                d.writeUTF("trace"); d.writeUTF("Trace"); d.writeBoolean(true); d.writeInt(50)
                d.writeUTF("org.example.Api"); d.writeUTF("run"); d.writeUTF("void"); d.writeInt(0); d.writeInt(0)
                d.writeUTF("OBSERVE"); d.writeUTF(""); d.writeInt(0); d.writeBoolean(false)
                d.writeUTF("SKIP_RULE"); d.writeBoolean(false); d.writeBoolean(false)
            }
        }.toByteArray()
        val decoded = ProfileCodec.decode(SnapshotCodec.sha256(old) + ":" + Base64.getEncoder().encodeToString(old))
        assertFalse(decoded.rules.single().logArguments)
        assertFalse(decoded.rules.single().logResult)
    }
    @Test fun optionGroupsCoverEachPresetExactlyOnceAndToggleAtomically() {
        PresetCatalog.entries.forEach { preset ->
            // A recipe may ship switched off (the WPS login gate); compare against the all-on form.
            val p = PresetCatalog.defaults(preset.packageName)!!.let { profile ->
                profile.copy(rules = profile.rules.map { it.copy(enabled = true) })
            }
            val options = PresetOptions.groups(p)
            assertEquals(p.rules.map { it.id }.sorted(), options.flatMap { it.rules }.map { it.id }.sorted())
            options.forEach { option ->
                val off = PresetOptions.toggle(p, option.id, false)
                val ids = option.rules.map { it.id }
                assertTrue(off.rules.filter { it.id in ids }.none { it.enabled })
                assertTrue(off.rules.filter { it.id !in ids }.all { it.enabled })
                assertEquals(p, PresetOptions.toggle(off, option.id, true))
            }
        }
    }
    @Test fun resolvesParameterTypesUsingTheDeclaringLoader() {
        val parent = javaClass.classLoader
        val owner = ResolverOwner::class.java.name
        val argument = ResolverArgument::class.java.name
        val isolated = object : ClassLoader(parent) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(getClassLoadingLock(name)) {
                if (name !in setOf(owner, argument)) return@synchronized super.loadClass(name, resolve)
                val loaded = findLoadedClass(name) ?: parent.getResourceAsStream(name.replace('.', '/') + ".class")!!.use {
                    val bytes = it.readBytes(); defineClass(name, bytes, 0, bytes.size)
                }
                if (resolve) resolveClass(loaded)
                loaded
            }
        }
        val facade = object : ClassLoader(parent) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = if (name == owner) isolated.loadClass(name) else super.loadClass(name, resolve)
        }
        val rule = AppRule("resolver", "Resolver", query = MethodQuery(owner, "echo", argument, listOf(argument)),
            descriptor = "L${owner.replace('.', '/')};->echo(L${argument.replace('.', '/')};)L${argument.replace('.', '/')};")
        val method = MethodResolver.resolve(rule, facade)
        assertSame(isolated, method.declaringClass.classLoader)
        assertSame(isolated, method.parameterTypes.single().classLoader)
        assertNotEquals(ResolverArgument::class.java, method.parameterTypes.single())
    }
}
class ResolverArgument
class ResolverOwner { fun echo(input: ResolverArgument): ResolverArgument = input }
