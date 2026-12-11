package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class MusicMyPagePresetTest {
    @Test fun cleanupHasAnExactFrameworkTargetAndFitsTheProfileLimit() {
        val preset = PresetCatalog.find("com.tencent.qqmusic")!!
        val rule = preset.rules.single { it.id == PresetRuntimeTargets.MUSIC_MY_PAGE }
        assertEquals(PresetRuntimeTargets.MUSIC_MY_PAGE_DESCRIPTOR, PresetRuntimeTargets.descriptor(rule, preset))
        assertEquals(MethodQuery("android.view.View", "onAttachedToWindow", "void"), rule.query)
        assertTrue(preset.rules.size <= 40)
        AppProfile(preset.packageName, rules = preset.rules).validate()
    }

    @Test fun onlyTheReviewedQqMusicRecipeCanUseTheFrameworkTarget() {
        val preset = PresetCatalog.find("com.tencent.qqmusic")!!
        val rule = preset.rules.single { it.id == PresetRuntimeTargets.MUSIC_MY_PAGE }
        assertNull(PresetRuntimeTargets.descriptor(rule.copy(presetId = null), preset))
        assertNull(PresetRuntimeTargets.descriptor(rule.copy(action = HookAction.SKIP_VOID), preset))
        assertNull(PresetRuntimeTargets.descriptor(rule.copy(query = rule.query.copy(methodName = "setVisibility")), preset))
        assertNull(PresetRuntimeTargets.descriptor(rule, PresetCatalog.find("com.tencent.androidqqmail")))
    }

    @Test fun separateSwitchesInheritTheOldValueOnlyOnce() {
        val defaults = requireNotNull(PresetCatalog.defaults(QqMusicTargets.PACKAGE))
        val previous = defaults.rules.single { it.id == PresetRuntimeTargets.MUSIC_MY_PAGE }.copy(
            enabled = false, descriptor = PresetRuntimeTargets.MUSIC_MY_PAGE_DESCRIPTOR)
        val explicit = defaults.rules.single { it.id == PresetRuntimeTargets.MUSIC_MY_DRESS }
        val merged = PresetCatalog.merge(defaults.copy(rules = listOf(previous, explicit)))
        val byId = merged.rules.associateBy(AppRule::id)
        assertEquals(PresetRuntimeTargets.MUSIC_MY_PAGE_DESCRIPTOR, byId.getValue(previous.id).descriptor)
        assertFalse(byId.getValue(PresetRuntimeTargets.MUSIC_MY_CHECK_IN).enabled)
        assertFalse(byId.getValue(PresetRuntimeTargets.MUSIC_PROFILE_GOLD).enabled)
        assertTrue(byId.getValue(PresetRuntimeTargets.MUSIC_MY_DRESS).enabled)
        assertEquals(merged, PresetCatalog.merge(merged))
    }

    @Test fun theCoinGestureLauncherCanRelocateWithinItsPackage() {
        val rule = requireNotNull(PresetCatalog.find(QqMusicTargets.PACKAGE)).rules.single {
            it.id == PresetRuntimeTargets.MUSIC_PULL_COIN
        }
        val plan = PresetCompatibility.plan(rule)
        val renamed = rule.query.copy(className = "com.tencent.qqmusic.fragment.mymusic.my.mytabpull.Bridge", methodName = "launch")
        assertEquals(PresetCompatibility.Kind.ANCHORED, plan.kind)
        assertTrue(plan.accepts(rule.query, renamed))
        assertFalse(plan.accepts(rule.query, renamed.copy(className = "com.tencent.qqmusic.fragment.jump.Bridge")))
        assertFalse(plan.accepts(rule.query, renamed.copy(parameters = listOf("java.lang.String"))))
    }
}
