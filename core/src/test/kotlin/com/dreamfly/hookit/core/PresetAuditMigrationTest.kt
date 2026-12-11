package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class PresetAuditMigrationTest {
    private fun legacy(id: String, enabled: Boolean) = AppRule(id, id, enabled,
        query = MethodQuery("legacy.Owner", "read", "boolean"),
        action = HookAction.RETURN_BOOLEAN, value = "true", presetId = id)
    private val custom = AppRule("custom", "user rule", false,
        query = MethodQuery("example.Custom", "read", "boolean"))

    @Test fun removedWrappersMigrateToTheirRootAndKeepCustomRules() {
        val cases = listOf(
            Triple("com.tencent.qqmusic", "music-slot-async", setOf("music-slot")),
            Triple("com.clover.daysmatter", "days-pro", setOf("days-truth")),
            Triple("com.intsig.camscanner", "cam-vip", setOf("cam-type", "cam-expire")),
            Triple("com.intsig.camscanner", "cam-sync", setOf("cam-type")),
            Triple("cn.wps.moffice_eng", "wps-identity", setOf("wps-identity-list")),
            Triple("cn.com.langeasy.LangEasyLexis", "lexis-product-trial", setOf("lexis-trial")),
        )
        for ((pkg, id, roots) in cases) for (enabled in listOf(false, true)) {
            val old = AppProfile(pkg, enabled = false, rules = listOf(legacy(id, enabled), custom))
            val migrated = PresetCatalog.migrateRetired(old)
            assertFalse(migrated.enabled)
            assertEquals(roots, migrated.rules.mapNotNull { it.presetId }.toSet())
            assertTrue(migrated.rules.filter { it.presetId != null }.all { it.enabled == enabled && it.descriptor == null })
            assertEquals(custom, migrated.rules.single { it.presetId == null })
            migrated.validate()
            val merged = PresetCatalog.merge(migrated)
            assertTrue(merged.rules.filter { it.id in roots }.all { it.enabled == enabled })
            assertEquals(merged, PresetCatalog.merge(merged))
            assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
        }
    }

    @Test fun anEnabledPathKeepsTheConsolidatedRootEnabled() {
        val pkg = "com.clover.daysmatter"
        val root = PresetCatalog.find(pkg)!!.rules.single().copy(enabled = false)
        val old = AppProfile(pkg, rules = listOf(root, legacy("days-state", true), custom))
        assertTrue(PresetCatalog.migrateRetired(old).rules.single { it.id == "days-truth" }.enabled)
        assertTrue(PresetCatalog.merge(old).rules.single { it.id == "days-truth" }.enabled)
    }

    @Test fun incorrectRulesDisappearWithoutReplacingThemWithAnotherOverride() {
        for ((pkg, ids) in listOf(
            "com.tencent.qqmusic" to setOf("music-mask-s"),
            "com.intsig.camscanner" to setOf("cam-identity"),
            "cn.wps.moffice_eng" to setOf("wps-cache-data"),
            "cn.com.langeasy.LangEasyLexis" to setOf("lexis-valid-days", "lexis-product-valid-days"),
        )) {
            val migrated = PresetCatalog.migrateRetired(AppProfile(pkg,
                rules = ids.map { legacy(it, true) } + custom))
            assertEquals(listOf(custom), migrated.rules)
        }
    }

    @Test fun reviewedConfigurationKeysMayRenameOnlyWithinTheirNamespace() {
        for (id in listOf("music-vip", "music-union", "clipboard-cross", "clipboard-length")) {
            val recipe = PresetCatalog.entries.flatMap { it.rules }.single { it.id == id }
            val plan = PresetCompatibility.plan(recipe)
            assertEquals(PresetCompatibility.Kind.ANCHORED, plan.kind)
            assertTrue(plan.anchors.isNotEmpty())
            assertTrue(plan.accepts(recipe.query, recipe.query.copy(
                className = plan.namespace + "Changed", methodName = "renamed")))
            assertFalse(plan.accepts(recipe.query, recipe.query.copy(className = "unrelated.Owner")))
            assertFalse(plan.accepts(recipe.query, recipe.query.copy(parameters = recipe.query.parameters + "int")))
        }
    }
}
