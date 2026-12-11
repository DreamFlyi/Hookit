package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class MailAdPresetTest {
    @Test fun migratingTheOldGatePreservesItsSwitchButDiscardsItsDescriptor() {
        for (wasEnabled in listOf(false, true)) {
            val current = requireNotNull(PresetCatalog.defaults("com.tencent.androidqqmail"))
            val old = current.copy(rules = current.rules.filterNot { it.id in PresetCatalog.mailAdCompanionIds }.map {
                if (it.id == "mail-ad-gate") it.copy(query = MethodQuery("p3", "f", "boolean"),
                    enabled = wasEnabled, action = HookAction.RETURN_BOOLEAN, value = "true", descriptor = "Lp3;->f()Z")
                else it
            })
            val migrated = PresetCatalog.migrateRetired(old)
            migrated.validate()
            val gate = migrated.rules.single { it.id == "mail-ad-gate" }
            assertEquals(wasEnabled, gate.enabled)
            assertNull(gate.descriptor)
            val merged = PresetCatalog.merge(migrated)
            val companions = merged.rules.filter { it.id in PresetCatalog.mailAdCompanionIds }
            assertEquals(4, companions.size)
            assertTrue(companions.all { it.enabled == wasEnabled })
            assertEquals(merged, PresetCatalog.merge(merged))
            assertEquals(merged, ProfileCodec.decode(ProfileCodec.encode(merged)))
            assertEquals(old.rules.single { it.id == "mail-vip" }, merged.rules.single { it.id == "mail-vip" })
        }
    }

    @Test fun adsUseTypedAdOnlyTargetsAndRemainOneOption() {
        val p = requireNotNull(PresetCatalog.defaults("com.tencent.androidqqmail"))
        val rules = PresetOptions.groups(p).single { it.id == "ads" }.rules
        assertEquals(6, rules.size)
        assertTrue(rules.all { it.query.className.startsWith("com.tencent.qqmail.") })
        val listAd = rules.single { it.id == "mail-ad-gate" }
        assertEquals("Lcom/tencent/qqmail/maillist/fragment/MailListAdHelper;->renderMailListAd(Lcom/qq/e/tg/nativ/NativeUnifiedADData;)V",
            AdaptationPolicy.configuredDescriptor(listAd))
        assertEquals(HookAction.SKIP_VOID, listAd.action)
        assertFalse(PresetCompatibility.plan(listAd).accepts(listAd.query, MethodQuery("p3", "f", "boolean")))
    }
}
