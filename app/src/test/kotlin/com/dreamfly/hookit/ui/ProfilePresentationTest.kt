package com.dreamfly.hookit.ui

import com.dreamfly.hookit.control.InstalledApp
import com.dreamfly.hookit.adapter.miuix.Tone
import com.dreamfly.hookit.core.*
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePresentationTest {
    private val pkg = "example.target"
    private val app = InstalledApp(pkg, "Target", "1.0", 1, false)
    private val custom = AppRule("custom-one", "Observe", true, 50,
        MethodQuery("example.Target", "run", "void", emptyList()), HookAction.OBSERVE,
        descriptor = "Lexample/Target;->run()V")
    private val fingerprint = Fingerprint(pkg, 0, 1, listOf("a".repeat(64)), listOf(CodeSource("base.apk", "b".repeat(64))))
    private val configured = AppProfile(pkg, enabled = true, fingerprint = fingerprint, rules = listOf(custom))

    private fun status(profile: AppProfile?, stale: Boolean = false, states: List<String> = emptyList(),
        canSync: Boolean = true, synced: Long? = profile?.revision) =
        customProfileStatus(true, profile, stale, canSync, synced, states).first

    @Test fun emptyProfileDoesNotInflateAttention() {
        assertEquals(OverviewMetrics(1, 0, 0), overviewMetrics(listOf(app), mapOf(pkg to AppProfile(pkg)), setOf(pkg)))
    }

    @Test fun disabledProfileIsNotActiveOrPending() {
        val disabled = configured.copy(enabled = false, fingerprint = null)
        assertEquals(OverviewMetrics(1, 0, 0), overviewMetrics(listOf(app), mapOf(pkg to disabled), setOf(pkg)))
    }

    @Test fun allRulesOffDoesNotInflateAttention() {
        val disabled = configured.copy(fingerprint = null, rules = listOf(custom.copy(enabled = false)))
        assertEquals(OverviewMetrics(1, 0, 0), overviewMetrics(listOf(app), mapOf(pkg to disabled), emptySet()))
    }

    @Test fun unresolvedActiveProfileNeedsAttention() {
        val unresolved = configured.copy(rules = listOf(custom.copy(descriptor = null)))
        assertEquals(OverviewMetrics(1, 1, 1), overviewMetrics(listOf(app), mapOf(pkg to unresolved), emptySet()))
    }

    @Test fun staleActiveProfileNeedsAttention() {
        assertEquals(OverviewMetrics(1, 1, 1), overviewMetrics(listOf(app), mapOf(pkg to configured), setOf(pkg)))
    }

    @Test fun uninstalledProfileDoesNotCount() {
        assertEquals(OverviewMetrics(0, 0, 0), overviewMetrics(emptyList(), mapOf(pkg to configured), setOf(pkg)))
    }

    @Test fun readyActiveProfileIsNotPending() {
        assertEquals(OverviewMetrics(1, 1, 0), overviewMetrics(listOf(app), mapOf(pkg to configured), emptySet()))
    }

    @Test fun systemAppsAreNotCountedAsUserApps() {
        assertEquals(OverviewMetrics(0, 1, 0), overviewMetrics(listOf(app.copy(system = true)), mapOf(pkg to configured), emptySet()))
    }

    @Test fun presetOnlyProfileIsNotCustomConfigured() {
        assertEquals("未配置", status(configured.copy(rules = listOf(custom.copy(presetId = "preset"))), stale = true))
    }

    @Test fun disabledCustomProfileDoesNotReportStale() {
        assertEquals("已停用", status(configured.copy(enabled = false), stale = true))
    }

    @Test fun enabledPresetDoesNotMaskDisabledCustomRules() {
        assertEquals("规则已关闭", status(configured.copy(rules = listOf(custom.copy(enabled = false),
            custom.copy(id = "preset", presetId = "preset")))))
    }

    @Test fun extensionOnlyCountsAsConfiguredAndHasAnActionableUpdateStatus() {
        val p = configured.copy(rules = emptyList(), enabledExtensions = setOf(CustomExtension.TOAST))
        assertEquals(OverviewMetrics(1, 1, 0), overviewMetrics(listOf(app), mapOf(pkg to p), emptySet()))
        assertEquals("已配置", status(p))
        assertEquals("扩展已暂停", status(p.copy(extensionsEnabled = false)))
        assertEquals("已配置", status(p.copy(extensionsEnabled = false, rules = listOf(custom))))
        assertEquals("应用已更新，请同步配置", status(p, stale = true))
        assertEquals("已停用", status(p.copy(enabled = false)))
    }

    @Test fun eventTemplatesResolveToVoidAndroidMethods() {
        val loader = checkNotNull(javaClass.classLoader)
        for ((title, query) in uiEventTemplates) {
            val rule = AppRule("event", title, query = query)
            val method = MethodResolver.resolve(rule.copy(descriptor = AdaptationPolicy.configuredDescriptor(rule)), loader)
            assertEquals(Void.TYPE, method.returnType)
            assertEquals(query.methodName, method.name)
        }
    }

    @Test fun restartRequiredIsVisible() {
        assertEquals("需重启应用", status(configured, states = listOf("RESTART_REQUIRED")))
    }

    @Test fun runtimeFailureHasPriorityOverRestart() {
        assertEquals("运行异常", status(configured, states = listOf("RESTART_REQUIRED", "RULE_FAILURE")))
    }

    @Test fun pendingSyncAndFrameworkAreDistinct() {
        assertEquals("待同步", status(configured, synced = 0))
        assertEquals("等待框架", status(configured, canSync = false, synced = 0))
        assertEquals("已配置", status(configured))
    }

    @Test fun adaptedAndNeedsAdaptationHaveDistinctSemanticColors() {
        fun presetStatus(profile: AppProfile = configured, stale: Boolean = false, error: Boolean = false) =
            presetProfileStatus(true, profile, stale, error, false, true, profile.revision, emptySet())
        assertEquals("已适配" to Tone.SUCCESS, presetStatus())
        assertEquals("需适配" to Tone.WARNING, presetStatus(configured.copy(fingerprint = null)))
        assertEquals("需适配" to Tone.WARNING, presetStatus(stale = true))
        assertEquals("需适配" to Tone.WARNING, presetStatus(error = true))
    }

    @Test fun forcedProfilesIgnoreStaleFingerprintsAndDoNotRequestAdaptation() {
        val initial = PresetCatalog.defaults("com.tencent.androidqqmail")!!
        val forced = AdaptationPolicy.forced(initial.copy(forcePresets = true))
        val installed = app.copy(packageName = forced.packageName)
        assertEquals("强制启用" to Tone.SUCCESS, presetProfileStatus(true, forced, true, true,
            false, true, forced.revision, emptySet()))
        assertEquals(OverviewMetrics(1, 1, 0), overviewMetrics(listOf(installed),
            mapOf(forced.packageName to forced), setOf(forced.packageName)))
    }
}
