package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class AdaptationPolicyTest {
    @Test fun catalogMergePreservesTheUsersSubprocessPolicy() {
        listOf("com.baidu.input_mi", "cn.wps.moffice_eng").forEach { pkg ->
            val defaults = requireNotNull(PresetCatalog.defaults(pkg))
            assertTrue(defaults.subprocesses)
            val saved = defaults.copy(subprocesses = false)
            assertFalse(PresetCatalog.merge(saved).subprocesses)
            assertEquals(saved, PresetCatalog.merge(saved))
        }
    }

    @Test fun matchingVersionsResolveStaticRecipesButDynamicRecipesAlwaysScan() {
        PresetCatalog.entries.forEach { preset -> preset.rules
            .filter { it.action != HookAction.PRESET_AUX }
            .forEach ruleLoop@ { rule ->
            if (QqMusicTargets.dynamic(rule) || SocialPresets.dynamic(rule)) {
                assertNull(AdaptationPolicy.direct(rule, preset, preset.versionCode))
                assertEquals(AdaptationPolicy.configuredDescriptor(rule) ?: SocialPresetCatalog.descriptor(rule),
                    AdaptationPolicy.direct(rule, preset, preset.versionCode, force = true))
                return@ruleLoop
            }
            val descriptor = requireNotNull(AdaptationPolicy.direct(rule, preset, preset.versionCode)) { rule.id }
            assertTrue(descriptor.startsWith("L"))
            assertTrue(descriptor.contains(";->"))
            assertEquals(PresetRuntimeTargets.descriptor(rule, preset), AdaptationPolicy.direct(rule, preset, preset.versionCode + 1))
            assertNull(AdaptationPolicy.direct(rule.copy(presetId = null), preset, preset.versionCode))
        } }
        // Runtime-only features have no host method by design.
        PresetCatalog.entries.flatMap { it.rules }.filter { it.action == HookAction.PRESET_AUX }.forEach {
            assertNull(AdaptationPolicy.direct(it, PresetCatalog.find("com.tencent.qqmusic")!!, 7508))
        }
        val mail = PresetCatalog.find("com.tencent.androidqqmail")!!
        assertEquals("Lcom/tencent/qqmail/advertise/AMSAdvertiseLoader;->preload(I)V",
            AdaptationPolicy.direct(mail.rules.first(), mail, mail.versionCode))
    }

    @Test fun forcedPresetsUseConfiguredMethodsWithoutAFingerprintOrVersionMatch() {
        val initial = PresetCatalog.defaults("com.tencent.androidqqmail")!!
        val stale = "Lold/Relocated;->wrong()V"
        val userRule = AppRule("user", "User", true, query = MethodQuery("example.User", "run"),
            descriptor = "Lexample/User;->run()V")
        val forced = AdaptationPolicy.forced(initial.copy(forcePresets = true,
            rules = initial.rules.map { it.copy(descriptor = stale) } + userRule))
        assertNull(forced.fingerprint)
        assertTrue(forced.adapted)
        forced.rules.filter { it.presetId != null }.forEach { rule ->
            assertEquals(AdaptationPolicy.configuredDescriptor(rule), rule.descriptor)
            assertEquals(rule.descriptor, AdaptationPolicy.direct(rule, PresetCatalog.find(initial.packageName), Long.MAX_VALUE, force = true))
        }
        assertEquals(userRule, forced.rules.last())
        assertEquals(forced, ProfileCodec.decode(ProfileCodec.encode(forced)))
    }

    @Test fun forceNeverInventsAMethodForAnUnresolvedStructuralRecipe() {
        val unresolved = AppRule("structural", "Structural", true,
            query = MethodQuery(className = "example.scope"), action = HookAction.PRESET, presetId = "structural")
        val preset = AppPreset("example.target", "Target", "1.0", 1, null, "", listOf(unresolved))
        assertNull(AdaptationPolicy.direct(unresolved, preset, 99, force = true))
        val saved = unresolved.copy(descriptor = "Lexample/scope/Saved;->saved()V")
        assertEquals(saved.descriptor, AdaptationPolicy.direct(saved, preset, 99, force = true))
        val regular = AppProfile(preset.packageName, rules = listOf(unresolved))
        assertSame(regular, AdaptationPolicy.forced(regular))
    }

    @Test fun forcedProfilesDoNotBlockBatchAdaptationOfOrdinaryProfiles() {
        val ordinary = PresetCatalog.defaults("com.tencent.androidqqmail")!!
        val forced = AdaptationPolicy.forced(PresetCatalog.defaults("com.tencent.qqmusic")!!.copy(forcePresets = true))
        assertTrue(AdaptationPolicy.canAdaptAll(listOf(ordinary, forced)))
        assertFalse(AdaptationPolicy.canAdaptAll(listOf(forced)))
    }

    @Test fun ambiguousOrMissingCandidatesNeverResolve() {
        assertNull(AdaptationPolicy.selectUnique(emptyList()))
        assertNull(AdaptationPolicy.selectUnique(listOf("La;->a()Z", "Lb;->b()Z")))
        assertEquals("La;->a()Z", AdaptationPolicy.selectUnique(listOf("La;->a()Z", "La;->a()Z")))
    }

    @Test fun completeCustomSignatureResolvesWithoutScanning() {
        val rule = AppRule(
            id = "custom-direct",
            name = "Custom direct",
            query = MethodQuery(
                className = "org.example.Owner",
                methodName = "check",
                returnType = "boolean",
                parameters = listOf("java.lang.String", "int"),
            ),
        )
        assertEquals(
            "Lorg/example/Owner;->check(Ljava/lang/String;I)Z",
            AdaptationPolicy.configuredDescriptor(rule),
        )
        assertNull(AdaptationPolicy.configuredDescriptor(rule.copy(query = rule.query.copy(methodName = ""))))
        assertNull(AdaptationPolicy.configuredDescriptor(rule.copy(query = rule.query.copy(className = ""))))
    }

    @Test fun migrationRetainsCustomRulesAndUserSwitches() {
        val original = PresetCatalog.defaults("com.tencent.androidqqmail")!!
        val custom = AppRule("custom-rule", "Observe", query = MethodQuery("org.example.Owner", "call"))
        val merged = PresetCatalog.merge(original.copy(enabled = false, rules = original.rules + custom))
        assertFalse(merged.enabled)
        assertEquals(custom, merged.rules.last())
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
    }

    @Test fun customProfilesPreserveConditionsAndAdvancedOptionsBeforeScanning() {
        val rule = AppRule("custom-rule", "Conditional", true, 100,
            MethodQuery("org.example.Owner", "call", "java.lang.String", listOf("int")),
            HookAction.RETURN_STRING, "replacement", 0, "42", FailurePolicy.QUARANTINE_SESSION)
        val profile = AppProfile("org.example.custom", enabled = true, rules = listOf(rule),
            subprocesses = true, delayMs = 100, retryCount = 2, diagnostics = false)
        assertFalse(profile.adapted)
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
        val engine = AppRuleEngine(listOf(rule))
        assertEquals("replacement", engine.invoke(arrayOf(42)) { "original" })
        assertEquals("original", engine.invoke(arrayOf(1)) { "original" })
    }

    @Test fun onlyCrossVersionPresetFeaturesMayRelocateAndSignaturesRemainExact() {
        val resolved = "Lcom/dreamfly/hookit/core/RuleFixture;->flag()Z"
        val rule = AppRule("relocated", "relocated", query = MethodQuery("old.Owner", "oldName", "boolean", strings = listOf("marker")),
            descriptor = resolved, presetId = "fixture")
        val loader = RuleFixture::class.java.classLoader
        assertThrows(IllegalArgumentException::class.java) { MethodResolver.resolve(rule, loader, true) }
        assertThrows(IllegalArgumentException::class.java) { MethodResolver.resolve(rule, loader) }
        assertThrows(IllegalArgumentException::class.java) { MethodResolver.resolve(rule.copy(presetId = null), loader, true) }
        assertThrows(IllegalArgumentException::class.java) { MethodResolver.resolve(rule.copy(query = rule.query.copy(returnType = "int")), loader, true) }
    }
}
