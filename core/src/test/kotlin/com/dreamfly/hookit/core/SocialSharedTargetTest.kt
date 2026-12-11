package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class SocialSharedTargetTest {
    private val shared = "Lhost/social/Parser;->parse(Lhost/social/Context;Lhost/social/Path;IIII)Lhost/social/Component;\n" +
        "factory=Lhost/social/EmptyFactory;->create(Lhost/social/Context;)Lhost/social/Wrapper;"

    private fun componentRules() = PresetCatalog.find(SocialPresets.YOUTUBE)!!.rules
        .filter { it.id in SocialPresets.componentIds }
        .map { it.copy(enabled = true, descriptor = shared) }

    @Test fun allComponentOptionsCanShareTheSameParserAndBindingsThroughTheCodec() {
        val profile = AppProfile(SocialPresets.YOUTUBE, enabled = true, rules = componentRules())
        assertTrue(profile.rules.size > 1)
        profile.validate()
        assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
    }

    @Test fun theGroupedEngineCallsTheAdapterAndHostOnlyOnce() {
        var adapters = 0
        var originals = 0
        val marker = Any()
        val engine = AppRuleEngine(componentRules())
        assertSame(marker, engine.invoke(emptyArray(), preset = { _, _, proceed ->
            adapters++
            proceed()
        }) { originals++; marker })
        assertEquals(1, adapters)
        assertEquals(1, originals)
    }

    @Test fun customRulesAndOtherSocialFeaturesStillCannotShareTheTarget() {
        val component = componentRules().first()
        val custom = component.copy(id = "custom-parser", presetId = null,
            query = MethodSignature.parse(shared.substringBefore('\n')), action = HookAction.RETURN_NULL,
            descriptor = component.targetDescriptor)
        assertThrows(IllegalArgumentException::class.java) {
            AppProfile(SocialPresets.YOUTUBE, rules = listOf(component, custom)).validate()
        }
        val other = PresetCatalog.find(SocialPresets.YOUTUBE)!!.rules.first { it.id == SocialPresets.YT_LAYOUT }
            .copy(descriptor = shared)
        assertThrows(IllegalArgumentException::class.java) {
            AppProfile(SocialPresets.YOUTUBE, rules = listOf(component, other)).validate()
        }
    }

    @Test fun lookalikeComponentRulesCannotUseTheSharedTargetException() {
        val components = componentRules().take(2)
        val forged = components[1].copy(presetId = null, action = HookAction.RETURN_NULL,
            query = MethodSignature.parse(shared.substringBefore('\n')))
        assertThrows(IllegalArgumentException::class.java) {
            AppProfile(SocialPresets.YOUTUBE, rules = listOf(components[0], forged)).validate()
        }
    }

    @Test fun componentBindingsMustAgreeForTheSamePhysicalParser() {
        val components = componentRules().take(2)
        val otherBindings = components[1].copy(descriptor = shared.replace("EmptyFactory", "OtherEmptyFactory"))
        assertEquals(components[0].targetDescriptor, otherBindings.targetDescriptor)
        assertThrows(IllegalArgumentException::class.java) {
            AppProfile(SocialPresets.YOUTUBE, rules = listOf(components[0], otherBindings)).validate()
        }
    }

    @Test fun aCustomObserverSharesThePhysicalParserAndTheHostRunsOnce() {
        val components = componentRules()
        val observer = AppRule("custom-observer", "custom-observer", enabled = true,
            query = MethodSignature.parse(shared.substringBefore('\n')), action = HookAction.OBSERVE,
            descriptor = shared.substringBefore('\n'), logResult = true)
        // Put the plain descriptor first too: grouping must not depend on catalog order.
        val profile = AppProfile(SocialPresets.YOUTUBE, rules = listOf(observer) + components)
        profile.validate()
        val groups = profile.rules.groupBy { it.targetDescriptor }
        assertEquals(1, groups.size)
        val messages = mutableListOf<String>()
        val engine = AppRuleEngine(groups.values.single(), log = { _, text -> messages.add(text) })
        var adapters = 0
        var originals = 0
        val marker = Any()
        assertSame(marker, engine.invoke(emptyArray(), preset = { _, _, proceed ->
            adapters++
            proceed()
        }) { originals++; marker })
        assertEquals(1, adapters)
        assertEquals(1, originals)
        assertEquals(1, messages.size)
        assertTrue(messages.single().startsWith("custom-observer "))
    }
}
