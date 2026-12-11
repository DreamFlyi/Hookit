package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class QqMusicTargetsTest {
    private fun recipe(id: String) = PresetCatalog.find(QqMusicTargets.PACKAGE)!!.rules.first { it.id == id }
    private val banner = "Lcom/tencent/qqmusic/business/ad/recommend/banner/t;->e(Ljava/util/ArrayList;Lcom/tencent/qqmusic/modular/module/musichall/views/CellRecyclerViewAdapter;ZLjava/lang/Boolean;Lcom/tencent/qqmusic/business/ad/recommend/banner/YiFlowTriggerSource;)V"

    @Test fun newAdapterNameAndRenamedOwnerKeepCompleteVerifiedSignature() {
        val rule = recipe("music-bid").copy(descriptor = banner)
        val resolved = QqMusicTargets.resolvedRule(rule)!!
        assertNull(resolved.presetId)
        assertEquals("com.tencent.qqmusic.modular.module.musichall.views.CellRecyclerViewAdapter", resolved.query.parameters[1])
        assertTrue(QqMusicTargets.accepts(rule.id, MethodSignature.parse(banner.replace("views/CellRecyclerViewAdapter", "views/q"))))
        assertFalse(QqMusicTargets.accepts(rule.id, MethodSignature.parse(banner.replace("views/CellRecyclerViewAdapter", "other/Arbitrary"))))
        assertFalse(QqMusicTargets.accepts(rule.id, MethodSignature.parse(banner.replace(")V", ")Z"))))
    }

    @Test fun onlyTheShippedRecipeMayUseStructuralResolution() {
        val rule = recipe("music-free").copy(descriptor = "Lcom/tencent/qqmusic/business/ad/vipearningmode/q0;->M()Z")
        assertNotNull(QqMusicTargets.resolvedRule(rule))
        assertFalse(QqMusicTargets.dynamic(rule.copy(presetId = null)))
        assertFalse(QqMusicTargets.dynamic(rule.copy(query = rule.query.copy(methodName = "other"))))
        assertFalse(QqMusicTargets.dynamic(rule.copy(value = "true")))
        assertFalse(QqMusicTargets.accepts(rule.id, MethodQuery("android.os.Debug", "isDebuggerConnected", "boolean")))
    }

    @Test fun headerCannotRelocateIntoSearchPageEvenWhenThePagAssetIsShared() {
        assertTrue(QqMusicTargets.accepts("music-header", MethodQuery("com.tencent.qqmusic.ui.desktopheader.BaseDesktopHeaderNew", "S", "void", listOf("boolean"))))
        assertFalse(QqMusicTargets.accepts("music-header", MethodQuery("com.tencent.qqmusic.fragment.search.OnlineSearchFragment", "z5", "void", listOf("boolean"))))
        assertFalse(QqMusicTargets.accepts("music-header", MethodQuery("com.tencent.qqmusic.ui.desktopheader.BaseDesktopHeaderNew", "S", "void")))
    }

    @Test fun recipeRefreshKeepsDisabledSwitchesAndClearsObsoleteDescriptors() {
        val current = recipe("music-free-icon")
        val old = current.copy(enabled = false, query = current.query.copy(className = "com.tencent.qqmusic.business.ad.vipearningmode.p0", methodName = "b0"),
            descriptor = "Lcom/tencent/qqmusic/business/ad/vipearningmode/p0;->b0()Z")
        val migrated = PresetCatalog.migrateRetired(AppProfile(QqMusicTargets.PACKAGE, rules = listOf(old)))
        assertEquals(current.query, migrated.rules.single().query)
        assertFalse(migrated.rules.single().enabled)
        assertNull(migrated.rules.single().descriptor)
    }

    @Test fun retiredHeaderSwitchMigratesToCurrentHeaderAndFavoriteNeverTargetsAutoDownload() {
        val legacy = recipe("music-header").copy(id = "music-header-old", presetId = "music-header-old", enabled = false)
        val favor = legacy.copy(id = "music-favor-ai", presetId = "music-favor-ai")
        val migrated = PresetCatalog.migrateRetired(AppProfile(QqMusicTargets.PACKAGE, rules = listOf(legacy, favor)))
        assertEquals(listOf("music-header"), migrated.rules.map { it.id })
        assertFalse(migrated.rules.single().enabled)
        assertFalse(PresetCatalog.find(QqMusicTargets.PACKAGE)!!.rules.any { it.id in setOf("music-header-old", "music-favor-ai") })
    }
}
