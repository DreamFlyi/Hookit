package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64

class FeatureRegressionTest {
    @Test fun forceUsesPresetMethodsAcrossVersionsAndBypassesReferenceIdentity() {
        PresetCatalog.entries.forEach { preset ->
            preset.rules.forEach { rule ->
                assertEquals(PresetRuntimeTargets.descriptor(rule, preset),
                    AdaptationPolicy.direct(rule, preset, preset.versionCode + 10))
                assertEquals(AdaptationPolicy.configuredDescriptor(rule) ?: SocialPresetCatalog.descriptor(rule),
                    AdaptationPolicy.direct(rule, preset, preset.versionCode + 10, force = true))
                assertNull(AdaptationPolicy.direct(rule.copy(presetId = null), preset, preset.versionCode, force = true))
                assertNull(AdaptationPolicy.direct(rule.copy(query = rule.query.copy(methodName = "different")), preset, preset.versionCode, true))
            }
            val forced = PresetCatalog.defaults(preset.packageName)!!.copy(forcePresets = true)
            assertEquals(forced, ProfileCodec.decode(ProfileCodec.encode(forced)))
            assertTrue(PresetCatalog.merge(forced).forcePresets)
            val bad = Fingerprint(preset.packageName, 0, preset.versionCode + 10,
                listOf("a".repeat(64)), listOf(CodeSource("base", "b".repeat(64))))
            forced.copy(fingerprint = bad).validate()
            if (preset.signer == null) forced.copy(forcePresets = false, fingerprint = bad).validate()
            else assertThrows(IllegalArgumentException::class.java) { forced.copy(forcePresets = false, fingerprint = bad).validate() }
        }
    }

    @Test fun versionThreeProfilesRemainReadableWithForceDisabled() {
        val expected = PresetCatalog.defaults("com.tencent.androidqqmail")!!
        assertEquals(expected, ProfileCodec.decode(ProfileCodec.encode(expected, 3)))
        assertEquals(expected, ProfileCodec.decode(ProfileCodec.encode(expected, 4)))
        assertEquals(expected, ProfileCodec.decode(ProfileCodec.encode(expected)))
    }

    @Test fun stealthAndDumpPolicySurviveTheCodecAndClampOutOfRangePasses() {
        val base = PresetCatalog.defaults("com.tencent.androidqqmail")!!
        val profile = base.copy(
            stealth = AppStealth(setOf(StealthFeature.HIDE_TRAFFIC, StealthFeature.HIDDEN_THREADS, StealthFeature.MINIMAL_PROC)),
            dump = DumpPolicy(passes = 7, heapScan = false, objectScan = true, forceRefill = false, stopWhenStable = false))
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
        // A profile stored by a build with different bounds must never reach the host unclamped.
        assertEquals(DumpLimits.MAX_PASSES, DumpPolicy(passes = 99).clamped().passes)
        assertEquals(DumpLimits.MIN_PASSES, DumpPolicy(passes = 0).clamped().passes)
        assertThrows(IllegalArgumentException::class.java) { DumpPolicy(passes = DumpLimits.MAX_PASSES + 1).validate() }
    }

    @Test fun stealthFeaturesAreAnEnumerationAndUnknownNamesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { StealthFeature.valueOf("NO_SUCH_FEATURE") }
        // A feature set is a set: toggling is idempotent and cannot grow past the enumeration.
        val toggled = AppStealth().toggle(StealthFeature.HIDE_TRAFFIC, true).toggle(StealthFeature.HIDE_TRAFFIC, true)
        assertEquals(setOf(StealthFeature.HIDE_TRAFFIC), toggled.features)
        assertTrue(toggled.toggle(StealthFeature.HIDE_TRAFFIC, false).features.isEmpty())
        toggled.validate()
        assertTrue(StealthPolicy.of(toggled).quiet)
        assertFalse(StealthPolicy.OFF.quiet)
    }

    @Test fun retiredStealthSwitchesAreRemovedFromBothLegacyTransports() {
        val features = StealthFeature.entries.toSet()
        val base = PresetCatalog.defaults("com.tencent.androidqqmail")!!.copy(stealth = AppStealth(features))
        val global = GlobalStealthSettings(features = features)
        fun featureBlock(names: List<String>): ByteArray = java.io.ByteArrayOutputStream().also { output ->
            java.io.DataOutputStream(output).use { data ->
                data.writeInt(names.size); names.forEach(data::writeUTF)
            }
        }.toByteArray()
        val names = StealthFeature.entries.map { it.name }
        val original = featureBlock(names)
        fun withNames(encoded: String, extra: List<String>): String {
            val bytes = Base64.getDecoder().decode(encoded.substring(65))
            val offset = (0..bytes.size - original.size).first { start ->
                original.indices.all { bytes[start + it] == original[it] }
            }
            val legacy = bytes.copyOfRange(0, offset) + featureBlock(names + extra) +
                bytes.copyOfRange(offset + original.size, bytes.size)
            return SnapshotCodec.sha256(legacy) + ":" + Base64.getEncoder().encodeToString(legacy)
        }
        val retired = listOf("JITTERED_INSTALL", "PACKER_PROBES")
        assertEquals(base, ProfileCodec.decode(withNames(ProfileCodec.encode(base), retired)))
        assertEquals(global, GlobalStealthCodec.decode(withNames(GlobalStealthCodec.encode(global), retired)))
        assertThrows(IllegalArgumentException::class.java) {
            ProfileCodec.decode(withNames(ProfileCodec.encode(base), listOf("NO_SUCH_FEATURE")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GlobalStealthCodec.decode(withNames(GlobalStealthCodec.encode(global), listOf("NO_SUCH_FEATURE")))
        }
    }

    @Test fun globalStealthCodecKeepsFeaturesAndBlacklist() {
        val exclude = GlobalStealthSettings(
            features = setOf(StealthFeature.HIDE_TRAFFIC, StealthFeature.NO_FILE_TRACE),
            blacklist = setOf("com.example.one", "com.example.two"), allApps = true)
        assertEquals(exclude, GlobalStealthCodec.decode(GlobalStealthCodec.encode(exclude)))
        // allApps=true means "everything except the listed packages".
        assertEquals(AppStealth(), exclude.appStealth("com.example.one"))
        assertEquals(AppStealth(exclude.features), exclude.appStealth("com.example.other"))

        val include = exclude.copy(allApps = false)
        assertEquals(include, GlobalStealthCodec.decode(GlobalStealthCodec.encode(include)))
        assertEquals(AppStealth(include.features), include.appStealth("com.example.one"))
        assertEquals(AppStealth(), include.appStealth("com.example.other"))
        assertFalse(GlobalStealthSettings.covers(include, "com.example.other", StealthFeature.NO_FILE_TRACE))
        assertTrue(GlobalStealthSettings.covers(exclude, "com.example.other", StealthFeature.NO_FILE_TRACE))

        assertThrows(IllegalArgumentException::class.java) {
            GlobalStealthSettings(blacklist = setOf("not a package")).validate()
        }
    }

    @Test fun defaultStealthAppliesOnlyToSelectedApps() {
        val defaults = GlobalStealthSettings()
        val pkg = "com.example.selected"
        assertFalse(defaults.allApps)
        assertEquals(StealthFeature.proactiveDefaults, defaults.features)
        assertEquals(AppStealth(), defaults.appStealth(pkg))
        val selected = defaults.togglePackage(pkg, true)
        val restored = GlobalStealthCodec.decode(GlobalStealthCodec.encode(selected))
        assertEquals(AppStealth(defaults.features), restored.appStealth(pkg))
        assertEquals(AppStealth(), restored.appStealth("com.example.other"))
        assertEquals(defaults, restored.togglePackage(pkg, false))
    }

    @Test fun nativeHooksAreOptInAndSurviveBothConfigurationTransports() {
        val native = StealthFeature.entries.filter { it.native }.toSet()
        assertEquals(3, native.size)
        assertTrue(native.intersect(GlobalStealthSettings().features).isEmpty())
        val global = GlobalStealthSettings(features = native, blacklist = setOf("com.example.excluded"), allApps = true)
        assertEquals(global, GlobalStealthCodec.decode(GlobalStealthCodec.encode(global)))
        val app = AppProfile("com.example.host", stealth = global.appStealth("com.example.host"))
        assertEquals(app, ProfileCodec.decode(ProfileCodec.encode(app)))
        assertEquals(7, StealthPolicy.of(app.stealth).nativeMask)
        assertEquals(0, StealthPolicy.of(global.appStealth("com.example.excluded")).nativeMask)
        assertTrue(StealthPolicy.of(app.stealth).hardening)
    }

    @Test fun nativeOptionsRemainIndependentOfJavaHardening() {
        assertEquals(1, StealthPolicy(setOf(StealthFeature.NATIVE_FILE_PROBES)).nativeMask)
        assertEquals(2, StealthPolicy(setOf(StealthFeature.NATIVE_PROC_MAPS)).nativeMask)
        assertEquals(4, StealthPolicy(setOf(StealthFeature.NATIVE_LIBRARY_LIST)).nativeMask)
        assertEquals(0, StealthPolicy(StealthFeature.proactiveDefaults).nativeMask)
        val policy = StealthPolicy(setOf(StealthFeature.NATIVE_PROC_MAPS))
        assertFalse(policy.filterProcMaps)
        assertFalse(policy.minimalProc)
        assertFalse(policy.hideRootFiles)
    }

    @Test fun versionOneGlobalStealthStaysOptIn() {
        // A version 1 payload has no allApps flag; decoding must not silently widen its reach.
        val legacy = GlobalStealthCodec.encode(GlobalStealthSettings(
            features = setOf(StealthFeature.HIDE_TRAFFIC), blacklist = setOf("com.example.one"), allApps = false))
        assertEquals(legacy, GlobalStealthCodec.encode(GlobalStealthCodec.decode(legacy)))
        assertEquals(AppStealth(), GlobalStealthCodec.decode(legacy).appStealth("com.example.two"))
    }

    @Test fun legacyProfilesDefaultToNoStealthAndTheStandardDumpPolicy() {
        val legacy = ProfileCodec.decode(ProfileCodec.encode(PresetCatalog.defaults("com.tencent.androidqqmail")!!, 4))
        assertEquals(AppStealth(), legacy.stealth)
        assertEquals(DumpPolicy(), legacy.dump)
    }

    @Test fun batchEntryRequiresEveryInstalledPresetToBeUnresolved() {
        val profiles = PresetCatalog.entries.map { PresetCatalog.defaults(it.packageName)!! }
        assertFalse(AdaptationPolicy.canAdaptAll(emptyList()))
        assertTrue(AdaptationPolicy.canAdaptAll(profiles))
        val first = profiles.first()
        val partial = first.copy(rules = first.rules.mapIndexed { i, r ->
            if (i == 0) r.copy(descriptor = AdaptationPolicy.configuredDescriptor(r)) else r
        })
        assertFalse(AdaptationPolicy.canAdaptAll(listOf(partial) + profiles.drop(1)))
    }

    private fun modification(type: String, value: String) = AppRule("modify", "修改返回值", true,
        query = MethodQuery("example.Owner", "call", type, listOf("int")),
        action = HookAction.MODIFY_RETURN, value = value, argumentEquals = "1", logResult = true)

    @Test fun modificationRunsOriginalOncePreservesSideEffectsAndLogsFinalResult() {
        val rule = modification("int", "42").also(AppRule::validate)
        val logs = mutableListOf<String>()
        var calls = 0
        val engine = AppRuleEngine(listOf(rule), log = { _, text -> logs.add(text) })
        assertEquals(42, engine.invoke(arrayOf(1)) { calls++; 7 })
        assertEquals(1, calls)
        assertTrue(logs.single().contains("original=7\nreturn=42"))
        assertEquals(7, engine.invoke(arrayOf(2)) { calls++; 7 })
        engine.disable()
        assertEquals(7, engine.invoke(arrayOf(1)) { calls++; 7 })
        assertEquals(3, calls)
        val profile = AppProfile("example.app", rules = listOf(rule))
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
    }

    @Test fun modificationNeverSwallowsOrRetriesHostExceptions() {
        val failure = AssertionError("host")
        var calls = 0
        val engine = AppRuleEngine(listOf(modification("boolean", "true")))
        assertSame(failure, assertThrows(AssertionError::class.java) {
            engine.invoke(arrayOf(1)) { calls++; throw failure }
        })
        assertEquals(1, calls)
    }

    @Test fun returnValuesAreTypedAndBoundedBeforeInstallation() {
        val values = listOf(
            Triple("byte", "127", 127.toByte()), Triple("short", "-32768", (-32768).toShort()),
            Triple("int", "42", 42), Triple("long", "9223372036854775807", Long.MAX_VALUE),
            Triple("float", "1.5", 1.5f), Triple("double", "-0.5", -0.5),
            Triple("boolean", "true", true), Triple("char", "好", '好'),
            Triple("java.lang.Integer", "42", 42), Triple("java.lang.String", "null", "null"))
        values.forEach { (type, text, expected) ->
            val rule = modification(type, text).also(AppRule::validate)
            assertEquals(expected, rule.result())
        }
        assertNull(modification("java.lang.Integer", "null").also(AppRule::validate).result())
        assertNull(modification("java.lang.Object[]", "null").also(AppRule::validate).result())
        listOf("byte" to "128", "int" to "2147483648", "float" to "NaN", "double" to "Infinity",
            "boolean" to "TRUE", "boolean" to "null", "char" to "ab", "void" to "", "example.Object" to "new").forEach { (type, text) ->
            assertThrows(IllegalArgumentException::class.java) { modification(type, text).validate() }
        }
    }

    @Test fun invalidModificationFallsBackExactlyOnceAndQuarantines() {
        var calls = 0; var failures = 0
        val rule = modification("int", "invalid").copy(failurePolicy = FailurePolicy.QUARANTINE_SESSION)
        val engine = AppRuleEngine(listOf(rule), failed = { failures++ })
        repeat(2) { assertEquals(7, engine.invoke(arrayOf(1)) { calls++; 7 }) }
        assertEquals(2, calls); assertEquals(1, failures)
    }
}
