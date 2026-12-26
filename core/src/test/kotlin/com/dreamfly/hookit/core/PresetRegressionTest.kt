package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class PresetRegressionTest {
    @Test fun firstLaunchEnablesEveryPresetWithoutPretendingItIsAdapted() {
        assertEquals(9, PresetCatalog.entries.size)
        assertEquals(93, PresetCatalog.entries.sumOf { it.rules.size })
        assertNull(PresetCatalog.find("tv.danmaku.bili"))
        assertNull(PresetCatalog.defaults("tv.danmaku.bili"))
        assertNotNull(PresetCatalog.defaults(SocialPresets.X))
        assertNotNull(PresetCatalog.defaults(SocialPresets.YOUTUBE))
        assertFalse(PresetCatalog.defaults(SocialPresets.YOUTUBE)!!.rules.single { it.id == SocialPresets.YT_SHORTS }.enabled)
        PresetCatalog.entries.forEach { preset ->
            val profile = requireNotNull(PresetCatalog.defaults(preset.packageName))
            assertTrue(profile.enabled)
            assertTrue(profile.rules.isNotEmpty())
            assertTrue(profile.rules.any { it.enabled })
            assertTrue(profile.rules.all { it.descriptor == null })
            assertFalse(profile.adapted)
            assertEquals(profile, ProfileCodec.decode(ProfileCodec.encode(profile)))
            assertEquals(preset.rules.size, preset.rules.map { it.id }.distinct().size)
            assertTrue(preset.rules.all { PresetCatalog.feature(it).description.isNotBlank() })
        }
    }

    @Test fun migrationKeepsSwitchesAndParametersAndEnablesNewFeatures() {
        val initial = PresetCatalog.defaults("com.baidu.input_mi")!!
        val retained = initial.rules.first().copy(enabled = false, value = "2300",
            descriptor = "Lcom/baidu/input/clipboard/config/a;->b()I")
        val old = initial.copy(enabled = false, rules = listOf(retained))
        val merged = PresetCatalog.merge(old)
        assertFalse(merged.enabled)
        assertEquals(retained, merged.rules.first())
        assertTrue(merged.rules.drop(1).all { it.enabled && it.descriptor == null })
        assertEquals(merged, PresetCatalog.merge(merged))
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
    }

    @Test fun changedQueriesDiscardOldResolvedMethods() {
        val initial = PresetCatalog.defaults("com.tencent.qqmusic")!!
        val oldRule = initial.rules.first().copy(query = initial.rules.first().query.copy(methodName = "old"), descriptor = "Lold/Config;->old()Z")
        val merged = PresetCatalog.merge(initial.copy(rules = listOf(oldRule)))
        assertNull(merged.rules.first().descriptor)
    }

    @Test fun reportedBaiduAndDaysMatterTargetsRemainExact() {
        val baidu = PresetCatalog.find("com.baidu.input_mi")!!
        assertEquals(MethodQuery(
            "com.baidu.input.clipboard.datamanager.clipboard.a", "V1", "java.util.List"),
            baidu.rules.single { it.id == "clipboard-query" }.query)
        assertEquals(MethodQuery(
            "com.baidu.input.clipboard.datamanager.clipboard.a", "Q1", "java.util.ArrayList",
            listOf("java.util.List")), baidu.rules.single { it.id == "clipboard-sync-query" }.query)

        // Both the state reader and the boolean entry delegate to the local purchase root.
        val days = PresetCatalog.find("com.clover.daysmatter")!!
        assertEquals(1, days.rules.size)
        assertEquals(MethodQuery(
            "com.clover.daysmatter.ds", "OooO0o0", "boolean", listOf("android.app.Application"),
            listOf("PREFERENCE_NAME_LOCAL_PURCHASE")),
            days.rules.single().query)
        assertEquals(HookAction.RETURN_BOOLEAN, days.rules.single().action)
        assertEquals("true", days.rules.single().value)
        assertFalse(PresetCatalog.defaults("com.clover.daysmatter")!!.subprocesses)
    }

    @Test fun wpsPresetCoversBothFunctionalChainsWithOneUserOption() {
        val wps = PresetCatalog.find("cn.wps.moffice_eng")!!
        assertEquals(1661, wps.versionCode)
        // 混淆短名会跨版本复用：pb4 在 26.10.2 已经是 TTS 回调，商品表根换 owner 后无法定位。
        assertTrue(wps.rules.none { it.id == "wps-data-root" })
        // A 链：商品表读取与异步交付都带 listener，替换后必须回调。
        assertEquals(MethodQuery("cn.wps.kprivilege.impl.KPrivilege", "g", "cn.wps.api.MerchandisesInfo",
            listOf("java.lang.String", "cn.wps.api.PrivilegeListener"), listOf("getMerchandises call : ")),
            wps.rules.single { it.id == "wps-merchandises" }.query)
        assertEquals(HookAction.PRESET, wps.rules.single { it.id == "wps-merchandises" }.action)
        assertEquals("i", wps.rules.single { it.id == "wps-privileges" }.query.methodName)
        assertEquals("d", wps.rules.single { it.id == "wps-cache" }.query.methodName)
        // B 链：26.12.1 的 EnVasPrivilegeUtil 短名已漂移；国际版列表改由共享商品表根派生，逐项门禁随短名迁移。
        assertTrue(wps.rules.none { it.id == "wps-en-list" })
        assertEquals(MethodQuery("cn.wps.moffice.privilege.EnVasPrivilegeUtil", "g", "boolean",
            listOf("java.lang.String")), wps.rules.single { it.id == "wps-en-feature" }.query)
        assertTrue(wps.rules.none { it.id.startsWith("wps-ui-") })
        val profile = PresetCatalog.defaults(wps.packageName)!!
        val option = PresetOptions.groups(profile).single()
        assertEquals("vip", option.id)
        assertEquals(wps.rules, option.rules)
        val disabled = PresetOptions.toggle(profile, option.id, false)
        assertTrue(disabled.rules.none { it.enabled })
        assertTrue(PresetOptions.toggle(disabled, option.id, true).rules.all { it.enabled })
        assertTrue(wps.rules.none { it.id == "wps-gate" })
        assertTrue(PresetCatalog.defaults("cn.wps.moffice_eng")!!.subprocesses)
    }

    @Test fun packedHostUsesTheUnpackedMembershipChain() {
        val lexis = PresetCatalog.find("cn.com.langeasy.LangEasyLexis")!!
        // 9 membership read points + 1 Collins gate + 1 account-verdict handler. The 爱加密 DRisk
        // probes and product-url type override have been retired; no packer SDK hooks are installed.
        assertEquals(11, lexis.rules.size)
        assertEquals(0, lexis.rules.count { it.action == HookAction.PRESET_AUX })
        assertTrue(lexis.rules.none { it.id.startsWith("lexis-drisk-") || it.id == "lexis-shell-attack" })
        // The Collins gate is opened by our own membership rules; leaving it open turns every page
        // load into a hook-only `bb/word/c-interpret` request that the server answers with 30104.
        val collins = lexis.rules.single { it.id == "lexis-collins-online-guard" }
        assertEquals(MethodQuery("cn.com.langeasy.LangEasyLexis.widget.collins.CollinsDetailView",
            "isProductGranted", "boolean"), collins.query)
        assertEquals(HookAction.RETURN_BOOLEAN, collins.action)
        assertEquals("false", collins.value)
        // 30175 is still answered; 30104 must reach the host so the session is really re-established.
        val tamper = lexis.rules.single { it.id == "lexis-tamper-dialog" }
        assertEquals("dealAccountExpire", tamper.query.methodName)
        assertEquals(HookAction.PRESET, tamper.action)
        assertNull(tamper.argumentEquals)
        assertEquals(MethodQuery("cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege", "isGranted", "boolean"),
            lexis.rules.single { it.id == "lexis-granted" }.query)
        assertEquals(MethodQuery("cn.com.langeasy.LangEasyLexis.sharepreference.UserInfoBean", "getProductExpireDate",
            "long", listOf("int"), listOf("privielegs:", "test2524", ", pr:")),
            lexis.rules.single { it.id == "lexis-product-expire" }.query)
        val profile = PresetCatalog.defaults(lexis.packageName)!!
        assertFalse(profile.adapted)
        assertEquals(11, profile.rules.count { it.enabled })
        assertEquals(1, PresetOptions.groups(profile).size)
    }

    @Test fun reportedQqMusicTargetsFollowTheCurrentBuild() {
        val music = PresetCatalog.find("com.tencent.qqmusic")!!
        // 20.9.8.8 moved the singleton to q0 and its icon guard from b0()Z to c0()Z.
        assertEquals("com.tencent.qqmusic.business.ad.vipearningmode.q0",
            music.rules.single { it.id == "music-free" }.query.className)
        assertEquals("com.tencent.qqmusic.business.ad.vipearningmode.q0",
            music.rules.single { it.id == "music-free-icon" }.query.className)
        assertEquals("c0", music.rules.single { it.id == "music-free-icon" }.query.methodName)
        assertEquals("com.tencent.qqmusic.ui.desktopheader.BaseDesktopHeaderNew",
            music.rules.single { it.id == "music-header" }.query.className)
        assertEquals(5, music.rules.count(QqMusicTargets::dynamic))
        assertTrue(music.rules.none { it.id in setOf("music-header-old", "music-favor-ai") })
        music.rules.filter { it.id in QqMusicTargets.bannerMarkers }.forEach {
            assertEquals("com.tencent.qqmusic.modular.module.musichall.views.CellRecyclerViewAdapter", it.query.parameters[1])
        }
        assertEquals("z5", music.rules.single { it.id == "music-search-ai" }.query.methodName)
        assertEquals("com.tencent.qqmusic.business.ad.recommend.w0",
            music.rules.single { it.id == "music-oneshot-focus" }.query.parameters.last())
        // Keep the original baseline for the other recipes; structural roles always scan.
        assertEquals(7508, music.versionCode)
    }

    @Test fun retiredShoppingAppsAreAbsentFromTheCatalog() {
        for (pkg in listOf("com.jingdong.app.mall", "com.taobao.taobao")) {
            assertNull(PresetCatalog.find(pkg))
            assertNull(PresetCatalog.defaults(pkg))
            assertTrue(pkg in PresetCatalog.retiredPackages)
        }
    }

    @Test fun clipboardParametersAreBoundedAndOtherRecipeValuesAreFixed() {
        val initial = PresetCatalog.defaults("com.baidu.input_mi")!!
        assertEquals("5000", initial.rules.single { it.id == "clipboard-count" }.value)
        assertEquals("50000", initial.rules.single { it.id == "clipboard-length" }.value)
        for ((id, values) in listOf("clipboard-count" to listOf("299", "10001", "bad"), "clipboard-length" to listOf("6999", "100001", "-1"))) {
            values.forEach { value -> assertThrows(IllegalArgumentException::class.java) {
                initial.copy(rules = initial.rules.map { if (it.id == id) it.copy(value = value) else it }).validate()
            } }
        }
        val cam = PresetCatalog.defaults("com.intsig.camscanner")!!
        assertThrows(IllegalArgumentException::class.java) {
            cam.copy(rules = cam.rules.map { if (it.id == "cam-type") it.copy(value = "2") else it }).validate()
        }
    }

    @Test fun longReturnPreservesValuesBeyondIntRange() {
        val expiry = PresetCatalog.find("com.intsig.camscanner")!!.rules.first { it.id == "cam-expire" }
        assertEquals(4133980800L, AppRuleEngine(listOf(expiry)).invoke(emptyArray()) { 0L })
        assertThrows(IllegalArgumentException::class.java) { expiry.copy(value = "9223372036854775808").validate() }
    }

    @Test fun presetHostExceptionIsNotRetriedOrQuarantined() {
        var calls = 0
        var failed = 0
        val hostError = IllegalStateException("host")
        val rule = PresetCatalog.find("com.tencent.qqmusic")!!.rules.first { it.action == HookAction.PRESET }
        val thrown = assertThrows(IllegalStateException::class.java) {
            AppRuleEngine(listOf(rule)).invoke(emptyArray(), preset = { _, _, original ->
                HookRecovery.invoke(original, { failed++ }) { it() }
            }) { calls++; throw hostError }
        }
        assertSame(hostError, thrown)
        assertEquals(1, calls)
        assertEquals(0, failed)
    }

    @Test fun adapterFailureBeforeAndAfterHostCallsOriginalOnce() {
        for (after in listOf(false, true)) {
            var calls = 0
            var failures = 0
            val expected = Any()
            val actual = HookRecovery.invoke({ calls++; expected }, { failures++; error("receipt") }) { original ->
                if (after) original()
                throw NoSuchMethodException("changed host")
            }
            assertSame(expected, actual)
            assertEquals(1, calls)
            assertEquals(1, failures)
        }
    }

    @Test fun missingAdapterClassFallsBackButFatalHostErrorsPropagateOnce() {
        var calls = 0
        var failed = 0
        assertEquals("host", HookRecovery.invoke({ calls++; "host" }, { failed++ }) { throw NoClassDefFoundError("adapter") })
        val fatal = AssertionError("host")
        assertSame(fatal, assertThrows(AssertionError::class.java) {
            HookRecovery.invoke({ calls++; throw fatal }, { failed++ }) { it() }
        })
        assertEquals(2, calls)
        assertEquals(1, failed)
    }
}
