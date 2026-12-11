package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class PresetCompatibilityTest {
    private fun rule(id: String) = PresetCatalog.entries.flatMap { it.rules }.single { it.id == id }
    private fun resolved(rule: AppRule, query: MethodQuery) = rule.copy(
        descriptor = AdaptationPolicy.configuredDescriptor(rule.copy(query = query)))

    @Test fun everyCatalogRuleHasABoundedPolicyAndItsOriginalShapeRemainsValid() {
        val rules = PresetCatalog.entries.flatMap { it.rules }
        assertEquals(95, rules.size)
        rules.forEach { rule ->
            assertTrue(rule.id, PresetCompatibility.owns(rule))
            val plan = PresetCompatibility.plan(rule)
            if (plan.kind !in setOf(PresetCompatibility.Kind.STRUCTURAL, PresetCompatibility.Kind.RUNTIME))
                assertTrue(rule.id, plan.accepts(rule.query, rule.query))
            if (plan.kind !in setOf(PresetCompatibility.Kind.STRUCTURAL, PresetCompatibility.Kind.RUNTIME)) {
                val descriptor = requireNotNull(AdaptationPolicy.configuredDescriptor(rule))
                assertEquals(rule.query.copy(strings = emptyList()), MethodSignature.parse(descriptor))
            }
            if (plan.namespace != null) {
                assertTrue(rule.id, plan.namespace.endsWith('.'))
                assertTrue(rule.id, plan.anchors.isNotEmpty())
            }
            assertFalse(rule.id, plan.anchors.any { it in setOf("0", "user", "null cannot be cast to non-null type android.app.Application") })
        }
    }

    @Test fun flexibleParameterNamesRemainInsideTheirReviewedNamespace() {
        val rule = rule("music-oneshot-focus")
        val actual = rule.query.copy(className = "com.tencent.qqmusic.business.ad.recommend.oneshot.NewManager",
            methodName = "renamed", parameters = rule.query.parameters.dropLast(1) + "com.tencent.qqmusic.business.ad.recommend.NewContext")
        assertEquals(actual.copy(strings = emptyList()), PresetCompatibility.resolvedRule(resolved(rule, actual))!!.query)
        for (type in listOf("java.lang.Object", "com.tencent.qqmusic.business.ad.recommendation.Other", "com.tencent.qqmusic.business.ad.recommend.NewContext[]")) {
            assertThrows(IllegalArgumentException::class.java) {
                PresetCompatibility.resolvedRule(resolved(rule, actual.copy(parameters = actual.parameters.dropLast(1) + type)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetCompatibility.resolvedRule(resolved(rule, actual.copy(parameters = actual.parameters + "int")))
        }
    }

    @Test fun aResolvedRuntimeDumpUsesItsStoredSignatureEvenAtTheReferenceVersion() {
        val rule = rule("music-cold-v1").copy(descriptor =
            "Lcom/tencent/qqmusic/business/ad/splash/config/VersionChanged;->renamedFlag()Z")
        assertEquals("renamedFlag", MethodResolver.resolve(rule, javaClass.classLoader, crossVersion = false).name)
        assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(rule.copy(presetId = null), javaClass.classLoader, crossVersion = true)
        }
    }

    @Test fun forceUsesThePresetSignatureAtBothReferenceAndChangedVersions() {
        PresetCatalog.entries.forEach { preset -> preset.rules.forEach { rule ->
            val expected = AdaptationPolicy.configuredDescriptor(rule) ?: SocialPresetCatalog.descriptor(rule)
            assertEquals(rule.id, expected,
                AdaptationPolicy.direct(rule, preset, preset.versionCode + 1, force = true))
            assertEquals(rule.id, expected,
                AdaptationPolicy.direct(rule, preset, preset.versionCode, force = true))
        } }
    }

    @Test fun migrationClearsLegacyGuessesButKeepsSwitchesAndCustomRules() {
        val original = rule("music-player-switch")
        val guessed = resolved(original, original.query.copy(methodName = "aDifferentBoolean")).copy(enabled = false)
        val custom = AppRule("custom", "custom", query = MethodQuery("example.Owner", "read", "int"),
            descriptor = "Lexample/Owner;->read()I")
        val saved = AppProfile("com.tencent.qqmusic", rules = listOf(guessed, custom))
        val decoded = ProfileCodec.decode(ProfileCodec.encode(saved))
        assertFalse(decoded.rules.first().enabled)
        assertNull(decoded.rules.first().descriptor)
        assertEquals(custom, decoded.rules.last())
        assertEquals(decoded, PresetCompatibility.sanitize(decoded))
    }

    @Test fun renamedClassCannotEscapeItsFunctionalPackage() {
        val rule = rule("music-search-ai")
        assertThrows(IllegalArgumentException::class.java) {
            PresetCompatibility.resolvedRule(resolved(rule, rule.query.copy(className = "com.tencent.qqmusic.ui.desktopheader.BaseDesktopHeaderNew")))
        }
    }

    @Test fun camScannerExpiryMayRenameOnlyInsideItsTimestampOwner() {
        val rule = rule("cam-expire")
        val renamed = rule.query.copy(methodName = "renamedExpiry")
        val plan = PresetCompatibility.plan(rule)
        assertNull(plan.namespace)
        assertNull(plan.method)
        assertEquals(rule.query.strings, plan.anchors)
        assertEquals(renamed.copy(strings = emptyList()), PresetCompatibility.resolvedRule(resolved(rule, renamed))!!.query)
        assertThrows(IllegalArgumentException::class.java) {
            PresetCompatibility.resolvedRule(resolved(rule, renamed.copy(className = "com.intsig.comm.account_data.AccountHelper")))
        }
    }

    @Test fun camScannerMigrationDropsADurationBindingWithoutChangingTheUsersSwitch() {
        val rule = rule("cam-expire")
        val wrongOwner = rule.query.copy(className = "com.intsig.comm.account_data.AccountHelper", methodName = "\u3007\u3007888")
        val saved = AppProfile("com.intsig.camscanner", rules = listOf(resolved(rule, wrongOwner).copy(enabled = false)))
        val decoded = ProfileCodec.decode(ProfileCodec.encode(saved))
        assertFalse(decoded.rules.single().enabled)
        assertNull(decoded.rules.single().descriptor)
        assertEquals(decoded, PresetCompatibility.sanitize(decoded))
    }
}
