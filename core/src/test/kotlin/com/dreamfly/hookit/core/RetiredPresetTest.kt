package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

class RetiredPresetTest {
    private val pkg = "tv.danmaku.bili"
    private val retired = listOf(
        AppRule("bili-player", "播放器下方广告", true,
            query = MethodQuery("com.bapis.bilibili.app.viewunite.v1.CM", "hasCmUnderPlayer", "boolean"),
            action = HookAction.RETURN_BOOLEAN, value = "false", presetId = "bili-player"),
        AppRule("bili-feed", "推荐流商业广告", true,
            query = MethodQuery("com.bilibili.ad.adview.hot.FeedAdViewHolder", "onBind"),
            action = HookAction.PRESET, presetId = "bili-feed"))
    // A user rule may have a legacy-looking ID; only presetId identifies built-in rules.
    private val custom = AppRule("bili-user", "My custom rule", true, 80,
        MethodQuery("example.Api", "value", "int", listOf("int")), HookAction.RETURN_INT, "42",
        argumentEquals = "1", descriptor = "Lexample/Api;->value(I)I")
    private val fingerprint = Fingerprint(pkg, 0, 9110400,
        listOf("93ba270f5521139ecafe4bb638ac5b1198bc548f62d9fd8f8580a079faf5910e"),
        listOf(CodeSource("base", "a".repeat(64))))
    private fun legacy() = AppProfile(pkg, 27, true, fingerprint, retired + custom,
        subprocesses = true, delayMs = 700, retryCount = 5, diagnostics = false, forcePresets = true)

    @Test fun decodingLegacyVersionsRemovesPresetsAndPreservesCustomSettings() {
        val old = legacy()
        val expected = old.copy(rules = listOf(custom), forcePresets = false)
        for (version in 2..4) {
            val migrated = ProfileCodec.decode(legacyWire(old, version))
            assertEquals(expected, migrated)
            assertEquals(migrated, ProfileCodec.decode(ProfileCodec.encode(migrated)))
            assertTrue(PresetOptions.groups(migrated).isEmpty())
        }
    }

    @Test fun presetOnlyConfigurationsBecomeDisabledAndSafeToPublish() {
        val old = legacy().copy(rules = retired)
        val migrated = ProfileCodec.decode(legacyWire(old))
        assertFalse(migrated.enabled)
        assertFalse(migrated.forcePresets)
        assertFalse(migrated.adapted)
        assertTrue(migrated.rules.isEmpty())
        assertEquals(fingerprint, migrated.fingerprint)
        assertEquals(migrated, ProfileCodec.decode(ProfileCodec.encode(migrated)))
        assertEquals("host", AppRuleEngine(migrated.rules).invoke(emptyArray()) { "host" })
    }

    @Test fun disabledUserIntentAndNewCustomOnlyProfilesStayUnchanged() {
        val old = legacy().copy(enabled = false)
        assertFalse(ProfileCodec.decode(legacyWire(old)).enabled)
        val customOnly = legacy().copy(rules = listOf(custom), forcePresets = false)
        assertEquals(customOnly, ProfileCodec.decode(ProfileCodec.encode(customOnly)))
        assertSame(customOnly, PresetCatalog.migrateRetired(customOnly))
    }

    @Test fun forcedCustomOnlyLegacyProfileClearsOnlyTheRetiredForceFlag() {
        val old = legacy().copy(rules = listOf(custom))
        assertEquals(old.copy(forcePresets = false), ProfileCodec.decode(legacyWire(old)))
    }

    @Test fun unknownPresetsAndInvalidRemainingUserRulesAreStillRejected() {
        val unrelated = AppProfile("example.other", rules = retired)
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.decode(legacyWire(unrelated)) }
        val invalidCustom = legacy().copy(rules = retired + custom.copy(value = "not-an-int"))
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.decode(legacyWire(invalidCustom)) }
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.encode(legacy()) }
    }

    @Test fun obsoleteWpsRecipesAreDroppedAndCurrentOnesRestored() {
        val obsolete = listOf(
            AppRule("wps-gate", "登录闸门", true,
                query = MethodQuery("cn.wps.moffice.common.qing.roaming.IRoaming", "a0", "boolean"),
                action = HookAction.RETURN_BOOLEAN, value = "true", presetId = "wps-gate"),
            // The rewritten preset answers both chains; this leaf no longer exists anywhere.
            AppRule("wps-docer", "稻壳 Pro+ 判断", true,
                query = MethodQuery("cn.wps.moffice.plugin.bridge.docer.privilege.DocerPrivilegeCenter",
                    "isSeniorVip", "boolean"),
                action = HookAction.RETURN_BOOLEAN, value = "true", presetId = "wps-docer"))
        val userRule = custom.copy(id = "wps-user-rule", name = "My own WPS rule")
        val old = AppProfile("cn.wps.moffice_eng", enabled = true, rules = obsolete + userRule,
            subprocesses = true, forcePresets = true)
        val migrated = ProfileCodec.decode(legacyWire(old))
        assertEquals(listOf(userRule), migrated.rules)
        assertTrue(migrated.enabled)
        val merged = PresetCatalog.merge(migrated)
        assertEquals(PresetCatalog.find("cn.wps.moffice_eng")!!.rules.size + 1, merged.rules.size)
        assertTrue(merged.rules.any { it.presetId == "wps-merchandises" })
        assertTrue(merged.rules.none { it.presetId in setOf("wps-gate", "wps-docer", "wps-en-list") })
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
    }

    @Test fun retiredWpsDisplayRecipesAreRemovedWithoutLosingUserRulesOrSwitches() {
        val initial = PresetCatalog.defaults("cn.wps.moffice_eng")!!
        val disabled = initial.rules.first().copy(enabled = false)
        val display = listOf("wps-ui-account-label", "wps-ui-tangram-label", "wps-ui-home-icon").map {
            AppRule(it, "Legacy display", true, query = MethodQuery("legacy.View", "update"),
                action = HookAction.PRESET, presetId = it)
        }
        val userRule = custom.copy(id = "wps-ui-home-icon")
        val old = initial.copy(rules = listOf(disabled) + display + userRule)
        val decoded = ProfileCodec.decode(legacyWire(old))
        assertEquals(listOf(disabled, userRule), decoded.rules)
        val merged = PresetCatalog.merge(decoded)
        assertEquals(disabled, merged.rules.first())
        assertTrue(merged.rules.contains(userRule))
        assertTrue(merged.rules.none { it.presetId in display.map { it.presetId } })
        val option = PresetOptions.groups(merged).single()
        assertTrue(option.partial)
        val toggled = PresetOptions.toggle(merged, option.id, false)
        assertEquals(userRule, toggled.rules.single { it.presetId == null })
        assertTrue(toggled.rules.filter { it.presetId != null }.none { it.enabled })
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
    }

    @Test fun retiringShoppingPresetsPreservesEveryCustomSettingAndDisablesPresetOnlyProfiles() {
        for (pkg in listOf("com.jingdong.app.mall", "com.taobao.taobao")) {
            val removed = listOf("splash", "detail").map {
                AppRule(it, "Legacy preset", true, query = MethodQuery("legacy.Page", "open"),
                    action = HookAction.PRESET, presetId = it)
            }
            val userRule = custom.copy(id = "detail")
            val old = AppProfile(pkg, revision = 77, enabled = true,
                fingerprint = fingerprint.copy(packageName = pkg), rules = removed + userRule,
                subprocesses = true, delayMs = 350, retryCount = 8, diagnostics = false, forcePresets = true)
            val migrated = ProfileCodec.decode(legacyWire(old))
            assertEquals(old.copy(rules = listOf(userRule), forcePresets = false), migrated)
            assertEquals(migrated, PresetCatalog.merge(migrated))
            assertEquals(migrated, ProfileCodec.decode(ProfileCodec.encode(migrated)))
            assertTrue(PresetOptions.groups(migrated).isEmpty())
            val presetOnly = ProfileCodec.decode(legacyWire(old.copy(rules = removed)))
            assertFalse(presetOnly.enabled)
            assertFalse(presetOnly.forcePresets)
            assertTrue(presetOnly.rules.isEmpty())
        }
    }

    @Test fun oldClipboardCombinedRecipeMigratesBeforeDecodeValidation() {
        val initial = PresetCatalog.defaults("com.baidu.input_mi")!!
        val oldCombined = initial.rules.first { it.id == "clipboard-query" }.copy(enabled = false,
            query = MethodQuery("b41.b", "f", "void", listOf("int")), descriptor = "Lb41/b;->f(I)V")
        val count = initial.rules.first { it.id == "clipboard-count" }.copy(value = "2300")
        val old = initial.copy(rules = listOf(count, oldCombined))
        val decoded = ProfileCodec.decode(legacyWire(old))
        val recent = decoded.rules.first { it.id == "clipboard-query" }
        assertEquals("V1", recent.query.methodName)
        assertEquals("java.util.List", recent.query.returnType)
        assertNull(recent.descriptor)
        assertFalse(recent.enabled)
        val merged = PresetCatalog.merge(decoded)
        assertFalse(merged.rules.first { it.id == "clipboard-sync-query" }.enabled)
        assertEquals("2300", merged.rules.first { it.id == "clipboard-count" }.value)
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
        val unsupported = oldCombined.copy(query = oldCombined.query.copy(className = "unknown.Query"))
        // A recipe whose shape no longer exists is dropped at read time instead of failing the
        // whole profile; only the custom-rule conditions remain strict.
        val dropped = ProfileCodec.decode(legacyWire(old.copy(rules = listOf(unsupported))))
        assertTrue(dropped.rules.isEmpty())
        assertFalse(dropped.enabled)
    }

    @Test fun newPresetIdsKeepConflictingCustomRulesAndExistingSuffixIds() {
        for ((pkg, addedId) in listOf("com.baidu.input_mi" to "clipboard-sync-query",
            "com.tencent.qqmusic" to PresetRuntimeTargets.MUSIC_MY_PAGE)) {
            val initial = PresetCatalog.defaults(pkg)!!
            val colliding = custom.copy(id = addedId, name = "User rule claiming a future preset ID",
                enabled = false, logArguments = true, logResult = true)
            val existingSuffix = custom.copy(id = "$addedId-custom", descriptor = null)
            val old = initial.copy(revision = 71, enabled = false,
                rules = initial.rules.filterNot { it.id == addedId } + colliding + existingSuffix,
                subprocesses = true, delayMs = 350, retryCount = 8, diagnostics = false, forcePresets = true)
            val decoded = ProfileCodec.decode(legacyWire(old))
            val merged = PresetCatalog.merge(decoded)
            merged.validate()

            val retained = merged.rules.single { it.presetId == null && it.name == colliding.name }
            assertNotEquals(colliding.id, retained.id)
            assertNotEquals(existingSuffix.id, retained.id)
            assertEquals(colliding.copy(id = retained.id), retained)
            assertTrue(merged.rules.contains(existingSuffix))
            assertEquals(initial.rules.single { it.id == addedId }, merged.rules.single { it.presetId == addedId })
            assertEquals(old.copy(rules = merged.rules), merged)
            assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
            assertEquals(merged, PresetCatalog.merge(merged))
        }
    }

    @Test fun fullLegacyProfilesCanAddNewRecipesWithoutLosingAnyCustomRules() {
        for ((pkg, addedId) in listOf("com.baidu.input_mi" to "clipboard-sync-query",
            "com.tencent.qqmusic" to PresetRuntimeTargets.MUSIC_MY_PAGE)) {
            val initial = PresetCatalog.defaults(pkg)!!
            val previousRecipes = initial.rules.filterNot { it.id == addedId }
            val userRules = List(8) { index ->
                custom.copy(id = "user-$index", enabled = index % 2 == 0, descriptor = null)
            }
            val old = initial.copy(rules = previousRecipes + userRules)
            assertEquals(previousRecipes.size + 8, old.rules.size)
            val decoded = ProfileCodec.decode(legacyWire(old))
            val merged = PresetCatalog.merge(decoded)

            assertEquals(initial.rules.size + 8, merged.rules.size)
            assertEquals(userRules, merged.rules.filter { it.presetId == null })
            assertTrue(merged.rules.any { it.presetId == addedId })
            merged.validate()
            assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
        }
    }

    @Test fun maximumHistoricalCustomCapacityFitsTheCatalogAndRemainsBounded() {
        val userRules = List(AppProfile.MAX_CUSTOM_RULES) { index ->
            custom.copy(id = "user-$index", descriptor = null)
        }
        val old = AppProfile("com.tencent.qqmusic", enabled = true, rules = userRules)
        val merged = PresetCatalog.merge(ProfileCodec.decode(legacyWire(old)))
        assertEquals(userRules, merged.rules.filter { it.presetId == null })
        assertEquals(PresetCatalog.find(old.packageName)!!.rules.size + userRules.size, merged.rules.size)
        assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))

        val excessiveCustom = old.copy(rules = userRules + custom.copy(id = "one-too-many", descriptor = null))
        assertThrows(IllegalArgumentException::class.java) { excessiveCustom.validate() }
        val excessiveTransport = old.copy(rules = List(AppProfile.MAX_RULES + 1) { index ->
            custom.copy(id = "over-budget-$index", descriptor = null)
        })
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.decode(legacyWire(excessiveTransport)) }
    }

    /** Encode historical input without today's catalog validation, as old installations did. */
    private fun legacyWire(p: AppProfile, version: Int = 4): String {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeInt(version); d.writeUTF(p.packageName); d.writeLong(p.revision); d.writeBoolean(p.enabled)
            d.writeBoolean(p.subprocesses); d.writeInt(p.delayMs); d.writeInt(p.retryCount)
            d.writeBoolean(p.diagnostics); d.writeInt(p.resolverVersion); d.writeBoolean(p.fingerprint != null)
            p.fingerprint?.let { f ->
                d.writeLong(f.userSerial); d.writeLong(f.versionCode)
                d.writeInt(f.signers.size); f.signers.forEach(d::writeUTF)
                d.writeInt(f.sources.size); f.sources.forEach { d.writeUTF(it.name); d.writeUTF(it.sha256) }
            }
            d.writeInt(p.rules.size)
            p.rules.forEach { r ->
                d.writeUTF(r.id); d.writeUTF(r.name); d.writeBoolean(r.enabled); d.writeInt(r.priority)
                d.writeUTF(r.query.className); d.writeUTF(r.query.methodName); d.writeUTF(r.query.returnType)
                d.writeInt(r.query.parameters.size); r.query.parameters.forEach(d::writeUTF)
                d.writeInt(r.query.strings.size); r.query.strings.forEach(d::writeUTF)
                d.writeUTF(r.action.name); d.writeUTF(r.value); d.writeInt(r.argumentIndex)
                d.nullable(r.argumentEquals); d.writeUTF(r.failurePolicy.name)
                d.nullable(r.descriptor); d.nullable(r.presetId)
                if (version >= 3) { d.writeBoolean(r.logArguments); d.writeBoolean(r.logResult) }
            }
            if (version >= 4) d.writeBoolean(p.forcePresets)
        }
        val bytes = out.toByteArray()
        return SnapshotCodec.sha256(bytes) + ":" + Base64.getEncoder().encodeToString(bytes)
    }
    private fun DataOutputStream.nullable(value: String?) {
        writeBoolean(value != null); if (value != null) writeUTF(value)
    }
}
