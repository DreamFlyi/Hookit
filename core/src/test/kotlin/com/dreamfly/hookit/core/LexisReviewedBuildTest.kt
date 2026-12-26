package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

/** Static contracts independently read from the user-provided unpacked 5.11.14 / 381 APK. */
class LexisReviewedBuildTest {
    private val preset = requireNotNull(PresetCatalog.find(PACKAGE))

    @Test fun onlyTheReviewedVersionCanSkipThePackedInputScan() {
        assertEquals("5.11.14", preset.version)
        assertEquals(381L, preset.versionCode)
        assertFalse(PresetCatalog.requiresRuntimeDex(PACKAGE, 381))
        for (version in listOf<Long?>(null, 375, 380, 382)) assertTrue(PresetCatalog.requiresRuntimeDex(PACKAGE, version))
        assertTrue(PresetCatalog.requiresRuntimeDex("com.intsig.camscanner", 381))
        assertFalse(PresetCatalog.requiresRuntimeDex(SocialPresets.YOUTUBE, 1561325216))
    }

    @Test fun reviewedMethodsKeepTheirExactTypesAndNeverWidenOnAnotherBuild() {
        val contracts = mapOf(
            "lexis-collins-online-guard" to "widget/collins/CollinsDetailView;->isProductGranted()Z",
            "lexis-tamper-dialog" to "asynchttp/CoolHttpClientV3;->dealAccountExpire(ILjava/lang/String;)V",
            "lexis-quota-granted" to "bean/Privileges\$QuotaPrivilege;->isGranted()Z",
            "lexis-granted" to "bean/Privileges\$Privilege;->isGranted()Z",
            "lexis-trial" to "bean/Privileges\$Privilege;->isTrial()Z",
            "lexis-expire" to "bean/Privileges\$Privilege;->getExpireDate()J",
            "lexis-isvip" to "sharepreference/UserInfoBean;->isVip()Z",
            "lexis-product-granted" to "sharepreference/UserInfoBean;->isProductGranted(I)Z",
            "lexis-product-expire" to "sharepreference/UserInfoBean;->getProductExpireDate(I)J",
            "lexis-bbvip" to "sharepreference/UserPreferences;->isBBVip()Z",
            "lexis-privileges-bbvip" to "bean/Privileges;->getBBVip()Lcn/com/langeasy/LangEasyLexis/bean/Privileges\$Privilege;",
        )
        assertEquals(contracts.keys, preset.rules.map { it.id }.toSet())
        for (rule in preset.rules) {
            val descriptor = "Lcn/com/langeasy/LangEasyLexis/" + contracts.getValue(rule.id)
            assertEquals(rule.id, descriptor, AdaptationPolicy.direct(rule, preset, 381))
            assertNull(rule.id, AdaptationPolicy.direct(rule, preset, 382))
            val parsed = MethodSignature.parse(descriptor)
            val plan = PresetCompatibility.plan(rule)
            assertEquals(PresetCompatibility.Kind.EXACT, plan.kind)
            assertTrue(plan.accepts(rule.query, parsed))
            assertFalse(plan.accepts(rule.query, parsed.copy(methodName = "unverifiedRename")))
        }
    }

    @Test fun reviewedBaselineStillRejectsAnUnexpectedInstalledSigner() {
        val profile = requireNotNull(PresetCatalog.defaults(PACKAGE))
        val verified = Fingerprint(PACKAGE, 0, 381, listOf(requireNotNull(preset.signer)),
            listOf(CodeSource("base", "0".repeat(64))))
        PresetCatalog.validate(profile.copy(enabled = false, fingerprint = verified))
        assertThrows(IllegalArgumentException::class.java) {
            PresetCatalog.validate(profile.copy(enabled = false,
                fingerprint = verified.copy(signers = listOf("0".repeat(64)))))
        }
    }

    private companion object { const val PACKAGE = "cn.com.langeasy.LangEasyLexis" }
}
