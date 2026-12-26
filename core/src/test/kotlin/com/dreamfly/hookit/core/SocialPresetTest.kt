package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class SocialPresetTest {
    @Test fun entryGrammarRejectsNaturalLanguageAndPreservesOrdinaryPosts() {
        assertEquals(SocialContentPolicy.Post.PROMOTED, SocialContentPolicy.entry("promoted-tweet-12345"))
        assertEquals(SocialContentPolicy.Post.PROMOTED, SocialContentPolicy.entry("conversation-32-promoted-tweet-12345-a_1"))
        assertEquals(SocialContentPolicy.Post.ORGANIC, SocialContentPolicy.entry("tweet-12345"))
        assertEquals(SocialContentPolicy.Post.ORGANIC, SocialContentPolicy.entry("conversation-32-tweet-12345"))
        listOf("I promoted this tweet", "promoted", "tweet-", "promoted-tweet-12 text", "promoted--tweet-12", "x".repeat(257))
            .forEach { assertEquals(it, SocialContentPolicy.Post.UNKNOWN, SocialContentPolicy.entry(it)) }
        assertFalse(SocialContentPolicy.promotedAction("PromotedDismissAd is just text"))
        assertTrue(SocialContentPolicy.promotedAction("PostActionType#PromotedDismissAd"))
    }
    @Test fun youtubeTogglesAreIndependentAndProtectedContentSurvives() {
        val ads = setOf(SocialPresets.YT_ADS)
        assertTrue(SocialContentPolicy.hideYoutube("full_width_square_image_layout.eml|id|CellType|", ads, false))
        assertFalse(SocialContentPolicy.hideYoutube("full_width_square_image_layout.eml|id|CellType|", emptySet(), false))
        assertFalse(SocialContentPolicy.hideYoutube("premium_promo.eml|id|CellType|", ads, false))
        assertTrue(SocialContentPolicy.hideYoutube("premium_promo.eml|id|CellType|", setOf(SocialPresets.YT_PREMIUM), false))
        assertFalse(SocialContentPolicy.hideYoutube("home_video_with_context.eml|ad|product_item.eml|", ads, true))
        assertFalse(SocialContentPolicy.hideYoutube("root.eml|comment.eml|product_item.eml|", ads, true))
        val shorts = setOf(SocialPresets.YT_SHORTS)
        assertTrue(SocialContentPolicy.hideYoutube("shorts_shelf.eml|id|CellType|", shorts, true))
        assertFalse(SocialContentPolicy.hideYoutube("shorts_shelf.eml|id|CellType|", shorts, false))
        assertFalse(SocialContentPolicy.hideYoutube("reel_player_overlay.eml|id|CellType|", shorts, true))
        assertFalse(SocialContentPolicy.hideYoutube("video_lockup.eml|shorts_shelf.eml|", shorts, true))
    }
    @Test fun dynamicRecipesRejectUnrelatedDescriptorsAndCustomRulesCannotUseTheEscape() {
        val rule = SocialPresets.entries.first { it.packageName == SocialPresets.YOUTUBE }.rules.first { it.id == SocialPresets.YT_VIDEO }
        val valid = rule.copy(descriptor = "Lhost/Ads;->activate(Lhost/Trigger;)V")
        val resolved = requireNotNull(SocialPresets.resolvedRule(valid))
        assertEquals(listOf("host.Trigger"), resolved.query.parameters)
        assertNull(resolved.presetId)
        assertNull(SocialPresets.resolvedRule(valid.copy(presetId = null)))
        assertThrows(IllegalArgumentException::class.java) { SocialPresets.resolvedRule(valid.copy(descriptor = "Ljava/lang/Runtime;->exit(I)V")) }
        assertThrows(IllegalArgumentException::class.java) { SocialPresets.resolvedRule(valid.copy(descriptor = "Lhost/Ads;->activate()V")) }
    }

    @Test fun premiumHomeShelvesRequireAnOwnRootAndPreserveHistoryPlaylistsAndNestedVideos() {
        val enabled = setOf(SocialPresets.YT_PREMIUM)
        val shelf = "horizontal_shelf.eml|id|CellType|"
        val slots = "horizontal_shelf_slots.eml|id|CellType|ContainerType|"
        for (path in listOf(shelf, slots, "horizontal_shelf.eml-v|id|CellType|")) {
            assertTrue(path, SocialContentPolicy.hideYoutube(path, enabled, false, "browse:SPunlimited"))
            assertFalse(path, SocialContentPolicy.hideYoutube(path, emptySet(), true, "SPunlimited"))
            assertFalse(path, SocialContentPolicy.hideYoutube(path, enabled, true, "FEhistory SPunlimited"))
            assertFalse(path, SocialContentPolicy.hideYoutube(path, enabled, true, "FEplaylist_aggregation SPunlimited"))
            assertFalse(path, SocialContentPolicy.hideYoutube(path, enabled, true, "SPunlimited" + "x".repeat(1_048_576)))
        }
        for (path in listOf("horizontal_shelf.eml|id|CellType|video_lockup.eml|id|CellType|",
            "horizontal_shelf_content.eml|id|CellType|", "shelf_header.eml|id|CellType|",
            "horizontal_shelf.eml|id|", "other_shelf.eml|id|CellType|")) {
            assertFalse(path, SocialContentPolicy.hideYoutube(path, enabled, true, "SPunlimited"))
        }
        assertFalse(SocialContentPolicy.hideYoutube(shelf, enabled, true, null))
        assertFalse(SocialContentPolicy.hideYoutube(shelf, enabled, true, "unrelated shelf"))
    }
    @Test fun twitterIsRestoredWithoutRevivingObsoleteRecipesOrDeletingCustomRules() {
        assertNotNull(PresetCatalog.find(SocialPresets.X))
        assertFalse(SocialPresets.X in PresetCatalog.retiredPackages)
        val custom = AppRule("x-promoted", "我的规则", true, query = MethodQuery("host.Api", "enabled", "boolean"), action = HookAction.RETURN_BOOLEAN, value = "false")
        val obsolete = AppRule("twitter-old", "旧预设", true, query = MethodQuery("old.Host", "ad"), action = HookAction.SKIP_VOID, presetId = "twitter-old")
        val old = AppProfile(SocialPresets.X, enabled = false, rules = listOf(custom, obsolete))
        val migrated = PresetCatalog.migrateRetired(old)
        assertEquals(listOf(custom), migrated.rules)
        val merged = PresetCatalog.merge(migrated)
        assertFalse(merged.enabled)
        val retained = merged.rules.single { it.presetId == null }
        assertEquals(custom.copy(id = retained.id), retained)
        assertNotEquals(custom.id, retained.id)
        assertTrue(merged.rules.any { it.presetId == SocialPresets.X_RTB })
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
    }
    @Test fun publishedPresetsHaveOnlyAdvertisingOrCleanupAndKeepDisabledSwitches() {
        for (preset in SocialPresets.entries) {
            val profile = requireNotNull(PresetCatalog.defaults(preset.packageName))
            profile.validate()
            assertTrue(preset.rules.all { it.action == HookAction.PRESET && !SocialPresets.feature(it.id)!!.category.contains("会员") })
            val disabled = profile.copy(rules = profile.rules.map { it.copy(enabled = false) })
            assertTrue(PresetCatalog.merge(disabled).rules.none { it.enabled })
            assertEquals(disabled, ProfileCodec.decode(ProfileCodec.encode(disabled)))
        }
    }
    @Test fun adaptationBundleIsBoundedAndRejectsDuplicateRoles() {
        assertNull(SocialPresets.encode("x".repeat(2049)))
        val rule = SocialPresets.entries.last().rules.first { it.id == SocialPresets.YT_ADS }
        assertThrows(IllegalArgumentException::class.java) { SocialPresets.bindings(rule.copy(descriptor = "Lhost/A;->a()V\nmain=Lhost/B;->b()V")) }
    }
}
