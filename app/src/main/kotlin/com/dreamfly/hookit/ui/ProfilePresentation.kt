package com.dreamfly.hookit.ui

import com.dreamfly.hookit.adapter.miuix.Tone
import com.dreamfly.hookit.control.InstalledApp
import com.dreamfly.hookit.core.AdaptationPolicy
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.HookAction

internal data class OverviewMetrics(val installed: Int, val configured: Int, val needsAttention: Int)

internal fun overviewMetrics(
    apps: List<InstalledApp>, profiles: Map<String, AppProfile>, stalePackages: Set<String>,
): OverviewMetrics {
    val installed = apps.mapTo(HashSet()) { it.packageName }
    val active = profiles.values.filter { it.packageName in installed && it.enabled && it.hasEnabledFeatures }
    return OverviewMetrics(
        apps.count { !it.system }, active.size,
        active.count { profile ->
            (!profile.forcePresets && (profile.fingerprint == null || profile.packageName in stalePackages)) ||
                profile.rules.any { it.enabled && it.descriptor == null && it.action != HookAction.PRESET_AUX }
        },
    )
}

internal fun presetProfileStatus(
    installed: Boolean, profile: AppProfile?, stale: Boolean, scanError: Boolean, scanning: Boolean,
    canSync: Boolean, syncedRevision: Long?, runtimeStates: Set<String>,
): Pair<String, Tone> = when {
    !installed -> "未安装" to Tone.NEUTRAL
    scanning -> "适配中" to Tone.ACCENT
    profile?.enabled != true -> "已停用" to Tone.NEUTRAL
    profile.rules.none { it.enabled } -> "全部关闭" to Tone.NEUTRAL
    !profile.forcePresets && (scanError || stale || !profile.adapted) -> "需适配" to Tone.WARNING
    profile.forcePresets && !profile.adapted -> "预设方法不完整" to Tone.WARNING
    runtimeStates.any { it in setOf("RULE_FAILURE", "FAILED", "STALE") } -> "运行异常" to Tone.WARNING
    "RESTART_REQUIRED" in runtimeStates -> "需重启应用" to Tone.WARNING
    !canSync -> "等待框架" to Tone.WARNING
    syncedRevision != profile.revision -> "待同步" to Tone.WARNING
    profile.forcePresets -> "强制启用" to Tone.SUCCESS
    else -> "已适配" to Tone.SUCCESS
}

internal fun customProfileStatus(
    installed: Boolean, profile: AppProfile?, stale: Boolean, canSync: Boolean,
    syncedRevision: Long?, runtimeStates: List<String>,
): Pair<String, Tone> {
    val rules = profile?.rules.orEmpty().filter { it.presetId == null }
    return when {
        !installed -> "未安装" to Tone.NEUTRAL
        profile == null || !profile.hasCustomConfiguration -> "未配置" to Tone.NEUTRAL
        !profile.enabled -> "已停用" to Tone.NEUTRAL
        !profile.extensionsEnabled && profile.enabledExtensions.isNotEmpty() && rules.none { it.enabled } -> "扩展已暂停" to Tone.NEUTRAL
        profile.enabledExtensions.isEmpty() && rules.none { it.enabled } -> "规则已关闭" to Tone.NEUTRAL
        stale && profile.rules.isEmpty() -> "应用已更新，请同步配置" to Tone.WARNING
        stale -> "应用已更新，请复核签名" to Tone.WARNING
        rules.any { it.enabled && AdaptationPolicy.configuredDescriptor(it) == null } -> "方法签名不完整" to Tone.WARNING
        profile.fingerprint == null && !profile.forcePresets -> "待同步签名" to Tone.ACCENT
        runtimeStates.any { it in setOf("FAILED", "RULE_FAILURE", "STALE") } -> "运行异常" to Tone.WARNING
        "RESTART_REQUIRED" in runtimeStates -> "需重启应用" to Tone.WARNING
        !canSync -> "等待框架" to Tone.WARNING
        syncedRevision != profile.revision -> "待同步" to Tone.WARNING
        else -> "已配置" to Tone.SUCCESS
    }
}
