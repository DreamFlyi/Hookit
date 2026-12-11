package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class AppProfileTest {
    private val pkg = "org.example.authorized"
    private val fp = Fingerprint(pkg, 0, 42, listOf("a".repeat(64)), listOf(CodeSource("base", "b".repeat(64))))
    private val rule = AppRule("flag", "功能开关", true, query = MethodQuery("com.dreamfly.hookit.core.RuleFixture", "flag", "boolean"),
        action = HookAction.RETURN_BOOLEAN, value = "false", descriptor = "Lcom/dreamfly/hookit/core/RuleFixture;->flag()Z")
    private fun profile() = AppProfile(pkg, 2, true, fp, listOf(rule))
    @Test fun codecRoundTripPreservesAppIdentityAndOptions() {
        val p = profile().copy(subprocesses = true, delayMs = 30000, retryCount = 10, diagnostics = false)
        assertEquals(p, ProfileCodec.decode(ProfileCodec.encode(p)))
        assertNotEquals(ProfileCodec.group(pkg), ProfileCodec.group("org.other.authorized"))
    }
    @Test fun rejectsTamperingTrailingDataAndOversize() {
        val valid = ProfileCodec.encode(profile())
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.decode("0".repeat(64) + valid.substring(64)) }
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.decode("x".repeat(ProfileCodec.MAX_SIZE + 1)) }
        val bytes = Base64.getDecoder().decode(valid.substring(65)) + byteArrayOf(1)
        assertThrows(IllegalArgumentException::class.java) { ProfileCodec.decode(SnapshotCodec.sha256(bytes) + ":" + Base64.getEncoder().encodeToString(bytes)) }
    }
    @Test fun monitorWorksWithoutMethodRulesAndIsOffInOlderProfiles() {
        val old = profile()
        for (version in 3..5) assertEquals(old, ProfileCodec.decode(ProfileCodec.encode(old, version)))
        val monitor = old.copy(enabledExtensions = CustomExtension.algorithmFamilies).withRemainingRules(emptyList())
        assertEquals(old, ProfileCodec.decode(ProfileCodec.encode(old, 6)))
        assertEquals(monitor, ProfileCodec.decode(ProfileCodec.encode(monitor, 6)))
        assertTrue(monitor.enabled)
        assertTrue(monitor.hasCustomConfiguration)
        assertTrue(monitor.hasEnabledFeatures)
        assertTrue(monitor.adapted)
        assertFalse(monitor.copy(fingerprint = null).adapted)
        assertEquals(monitor, ProfileCodec.decode(ProfileCodec.encode(monitor)))
        assertFalse(old.withRemainingRules(emptyList()).enabled)
    }
    @Test fun extensionSelectionAndMasterRoundTripIndependentlyOfRules() {
        val selected = profile().withExtension(CustomExtension.WEBVIEW_NAVIGATION, true)
            .withExtension(CustomExtension.CIPHER, true).copy(extensionsEnabled = false)
        assertEquals(selected, ProfileCodec.decode(ProfileCodec.encode(selected)))
        assertTrue(selected.activeExtensions.isEmpty())
        assertTrue(selected.hasEnabledFeatures) // Its method rule is still enabled.
        val onlyExtensions = selected.withRemainingRules(emptyList())
        assertTrue(onlyExtensions.hasCustomConfiguration)
        assertFalse(onlyExtensions.hasEnabledFeatures)
        val resumed = onlyExtensions.copy(extensionsEnabled = true)
        assertEquals(setOf(CustomExtension.CIPHER, CustomExtension.WEBVIEW_NAVIGATION), resumed.activeExtensions)
        val lastRemoved = resumed.withExtension(CustomExtension.CIPHER, false).withExtension(CustomExtension.WEBVIEW_NAVIGATION, false)
        assertFalse(lastRemoved.enabled)
        assertFalse(lastRemoved.hasConfiguredFeatures)
    }
    @Test fun identityIsBoundWhileEnablementCanPrecedeAdaptation() {
        assertThrows(IllegalArgumentException::class.java) { profile().copy(packageName="org.other.authorized").validate() }
        profile().copy(fingerprint=null).validate()
        profile().copy(rules=listOf(rule.copy(enabled=false))).validate()
        assertThrows(IllegalArgumentException::class.java) { profile().copy(rules=emptyList()).validate() }
        assertFalse(profile().invalidate().enabled)
        assertFalse(profile().invalidate().adapted)
    }
    @Test fun subprocessPolicyDoesNotIncludeAnotherPackage() {
        assertTrue(profile().processAllowed(pkg))
        assertFalse(profile().processAllowed("$pkg:remote"))
        assertTrue(profile().copy(subprocesses=true).processAllowed("$pkg:remote"))
        assertFalse(profile().copy(subprocesses=true).processAllowed("${pkg}evil:remote"))
    }
    @Test fun ambiguousReplacementRulesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { profile().copy(rules=listOf(rule,rule.copy(id="other"))).validate() }
    }
    @Test fun typedActionsRejectInvalidReturnsAndConditions() {
        assertThrows(IllegalArgumentException::class.java) { rule.copy(value="FALSE").validate() }
        assertThrows(IllegalArgumentException::class.java) { rule.copy(action=HookAction.RETURN_NULL).validate() }
        assertThrows(IllegalArgumentException::class.java) { rule.copy(argumentEquals="x").validate() }
        assertThrows(IllegalArgumentException::class.java) { rule.copy(action=HookAction.SKIP_VOID).validate() }
    }
    @Test fun originalExceptionPropagatesExactlyOnce() {
        var calls=0
        val failure=IllegalStateException("app failure")
        val engine=AppRuleEngine(listOf(rule.copy(action=HookAction.OBSERVE)))
        assertSame(failure,assertThrows(IllegalStateException::class.java) { engine.invoke(emptyArray()) {calls++;throw failure} })
        assertEquals(1,calls)
    }
    @Test fun disableImmediatelyRestoresOriginal() {
        val engine=AppRuleEngine(listOf(rule))
        assertEquals(false,engine.invoke(emptyArray()) {error("unexpected")})
        engine.disable()
        assertEquals(true,engine.invoke(emptyArray()) {true})
    }
    @Test fun invalidRuleIsQuarantinedWithoutAffectingOtherRules() {
        var failures=0
        val engine=AppRuleEngine(listOf(rule.copy(id="bad",priority=100,value="invalid",failurePolicy=FailurePolicy.QUARANTINE_SESSION),rule)) {failures++;error("diagnostic failure")}
        repeat(2) {assertEquals(false,engine.invoke(emptyArray()) {error("unexpected")})}
        assertEquals(1,failures)
    }
    @Test fun conditionsDoNotCallHostObjectsToString() {
        val objectValue=object {override fun toString():String=error("must not be called")}
        val conditional=rule.copy(argumentEquals="match",query=rule.query.copy(parameters=listOf("java.lang.Object")))
        val engine=AppRuleEngine(listOf(conditional))
        assertEquals(true,engine.invoke(arrayOf(objectValue)) {true})
        assertEquals(false,engine.invoke(arrayOf("match")) {true})
    }
    @Test fun resolverRejectsDescriptorDriftAndNativeTargets() {
        val loader=RuleFixture::class.java.classLoader
        assertEquals("flag",MethodResolver.resolve(rule,loader).name)
        assertThrows(IllegalArgumentException::class.java) {MethodResolver.resolve(rule.copy(descriptor="Lcom/dreamfly/hookit/core/RuleFixture;->flag()I"),loader)}
        assertThrows(IllegalArgumentException::class.java) {MethodResolver.resolve(rule.copy(query=rule.query.copy(className="org.fake.Owner")),loader)}
    }
    @Test fun anUnknownPresetCannotUseTheCrossVersionFlagToRenameAMethod() {
        val renamed = rule.copy(presetId = "flag", query = rule.query.copy(methodName = "old"))
        assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(renamed, RuleFixture::class.java.classLoader, crossVersion = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(renamed, RuleFixture::class.java.classLoader, crossVersion = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(renamed.copy(query = renamed.query.copy(className = "org.fake.Owner")),
                RuleFixture::class.java.classLoader, crossVersion = true)
        }
    }
    @Test fun presetsAllowNewVersionsButRemainBoundToSignerAndRecipe() {
        PresetCatalog.entries.filter {it.rules.isNotEmpty()}.forEach { preset ->
            val p=AppProfile(preset.packageName,fingerprint=fp.copy(packageName=preset.packageName,versionCode=preset.versionCode.coerceAtLeast(1),
                signers=listOf(preset.signer ?: "1".repeat(64))),rules=preset.rules)
            p.validate()
            p.copy(fingerprint=p.fingerprint!!.copy(versionCode=p.fingerprint!!.versionCode+1)).validate()
            if (preset.signer == null) p.copy(fingerprint=p.fingerprint!!.copy(signers=listOf("0".repeat(64)))).validate()
            else assertThrows(IllegalArgumentException::class.java) {p.copy(fingerprint=p.fingerprint!!.copy(signers=listOf("0".repeat(64)))).validate()}
            assertThrows(IllegalArgumentException::class.java) {p.copy(rules=p.rules.map {it.copy(action=HookAction.OBSERVE)}).validate()}
        }
    }
    @Test fun forcedPresetsAcceptResignedTargetsThroughCodecButStillValidateRecipes() {
        PresetCatalog.entries.forEach { preset ->
            val p = AppProfile(preset.packageName, forcePresets = true, fingerprint = fp.copy(
                packageName = preset.packageName, versionCode = preset.versionCode.coerceAtLeast(1), signers = listOf("0".repeat(64))),
                rules = preset.rules)
            assertEquals(p, ProfileCodec.decode(ProfileCodec.encode(p)))
            if (preset.signer == null) p.copy(forcePresets = false).validate()
            else assertThrows(IllegalArgumentException::class.java) { p.copy(forcePresets = false).validate() }
            assertThrows(IllegalArgumentException::class.java) {
                p.copy(rules = p.rules.map { it.copy(query = it.query.copy(methodName = "invalid")) }).validate()
            }
        }
    }
}
class RuleFixture { fun flag():Boolean=true }
