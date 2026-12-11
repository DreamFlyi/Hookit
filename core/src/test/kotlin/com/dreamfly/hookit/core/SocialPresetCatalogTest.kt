package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class SocialPresetCatalogTest {
    @Test fun shortsAnchorRefreshPreservesDisabledIntentAndDropsTheOldBinding() {
        val current = SocialPresets.entries.first { it.packageName == SocialPresets.YOUTUBE }.rules.first { it.id == SocialPresets.YT_SHORTS_ADS }
        val old = current.copy(enabled = false, descriptor = "Lhost/OldShorts;->select()V", query = current.query.copy(strings = listOf(
            "startAdSelection received minTsla is empty, return early",
            "MaybeStartAdSelection() called but reelPageAdsInterface is null even after checking store."
        )))
        val custom = AppRule("youtube-observer", "我的观察规则", query = MethodQuery("host.Api", "observe"))
        val migrated = PresetCatalog.migrateRetired(AppProfile(SocialPresets.YOUTUBE, rules = listOf(old, custom)))
        val refreshed = migrated.rules.first { it.id == current.id }
        assertEquals(current.query, refreshed.query)
        assertFalse(refreshed.enabled)
        assertNull(refreshed.descriptor)
        assertEquals(custom, migrated.rules.first { it.presetId == null })
        val merged = PresetCatalog.merge(migrated)
        assertFalse(merged.rules.first { it.id == current.id }.enabled)
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
    }

    @Test fun observedFixedMethodsRetainTypedBindingsWithoutScanning() {
        val rules = SocialPresets.entries.flatMap { it.rules }.associateBy { it.id }
        for (rule in rules.values.filter { it.id != SocialPresets.X_RTB && SocialPresets.dynamic(it) }) {
            val descriptor = requireNotNull(SocialPresetCatalog.descriptor(rule))
            val resolved = requireNotNull(SocialPresets.resolvedRule(rule.copy(descriptor = descriptor)))
            assertTrue(SocialPresets.accepts(rule.id, resolved.query))
            assertEquals(descriptor.substringBefore('\n'), resolved.descriptor)
        }
        val promoted = rules.getValue(SocialPresets.X_PROMOTED)
        val bindings = SocialPresets.bindings(promoted.copy(descriptor = SocialPresetCatalog.descriptor(promoted)))
        assertEquals(6, bindings.size)
        assertNull(SocialPresetCatalog.descriptor(promoted.copy(presetId = null)))
        assertNull(SocialPresetCatalog.descriptor(rules.getValue(SocialPresets.X_RTB)))
    }

    @Test fun allYoutubeOptionsHaveCompleteFixedBindingsAndShareOneComponentParser() {
        val preset = SocialPresets.entries.first { it.packageName == SocialPresets.YOUTUBE }
        assertEquals(14, preset.rules.size)
        assertTrue(preset.rules.all { SocialPresetCatalog.descriptor(it) != null })
        val componentRules = preset.rules.filter { it.id in SocialPresets.componentIds }
        assertEquals(8, componentRules.size)
        assertEquals(1, componentRules.map(SocialPresetCatalog::descriptor).distinct().size)
        val component = componentRules.first()
        val bindings = SocialPresets.bindings(component.copy(descriptor = SocialPresetCatalog.descriptor(component)))
        assertEquals(setOf("main", "factory", "height", "touch", "serializer"), bindings.keys)
        val panel = preset.rules.first { it.id == SocialPresets.YT_PANEL }
        assertEquals(setOf("main", "identifier"), SocialPresets.bindings(panel.copy(descriptor = SocialPresetCatalog.descriptor(panel))).keys)
        val measured = preset.rules.first { it.id == SocialPresets.YT_PREMIUM_MEASURE }
        assertEquals(measured.query, MethodSignature.parse(requireNotNull(SocialPresetCatalog.descriptor(measured))))
        val forced = AppProfile(preset.packageName, forcePresets = true,
            rules = preset.rules.map { it.copy(enabled = true, descriptor = SocialPresetCatalog.descriptor(it)) })
        ProfileCodec.decode(ProfileCodec.encode(forced)).also { assertEquals(forced, it) }
    }
}
