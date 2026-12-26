package com.dreamfly.hookit.ui

import android.os.Build
import android.os.Process
import android.os.UserManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.BuildConfig
import com.dreamfly.hookit.R
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon

/** Home: framework status at a glance, attention items, device facts, shortcuts. */
@Composable
internal fun HomeScreen(
    c: ManagerController, presets: () -> Unit, apps: () -> Unit, logs: () -> Unit,
    dex: () -> Unit, stealth: () -> Unit,
) {
    val metrics = remember(c.apps, c.profiles, c.stalePackages) { overviewMetrics(c.apps, c.profiles, c.stalePackages) }
    // A failed refresh leaves the last complete snapshot available. Keep its counts visible and
    // explain that they may be cached instead of replacing useful numbers with placeholders.
    val ready = c.appsLoaded && !c.initializing
    HPage("Hookit", actions = {
        HIconAction(HIcons.Refresh, "刷新状态", enabled = !c.loadingApps) {
            c.refreshFrameworkStatus(); c.refresh(true)
        }
    }) {
        item(key = "status") { FrameworkStatusCard(c) }
        item(key = "metrics") { OverviewCards(c, metrics, ready, apps) }
        c.appsError?.let { error ->
            item(key = "apps-error") {
                HBanner(
                    if (c.appsLoaded) "未能更新应用列表，当前显示的可能是缓存结果。" else error,
                    Tone.WARNING, HIcons.AlertRing, title = "应用列表读取失败",
                    action = if (c.loadingApps) "正在读取…" else "重试",
                    actionEnabled = !c.loadingApps, onAction = { if (!c.loadingApps) c.refresh(true) },
                )
            }
        }
        if (ready && metrics.needsAttention > 0 && c.canAdaptAllPresets) item(key = "attention") {
            HBanner(stringResource(R.string.home_check_updates_detail), Tone.WARNING, HIcons.Update,
                title = stringResource(R.string.home_check_updates),
                action = stringResource(R.string.home_check_presets), onAction = c::adaptAllPresets)
        }
        c.scanningPackage?.let { pkg ->
            item(key = "scanning") {
                HCard {
                    HInfoItem("正在适配", c.app(pkg)?.label ?: pkg, HIcons.Scan) { HSpinner() }
                }
            }
        }
        item(key = "shortcuts:title") { HSectionTitle(stringResource(R.string.home_shortcuts)) }
        item(key = "primary-shortcuts") {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ShortcutCard(stringResource(R.string.home_manage_apps), HIcons.Apps, Modifier.weight(1f), apps)
                ShortcutCard(stringResource(R.string.home_presets), HIcons.Presets, Modifier.weight(1f), presets)
            }
        }
        item(key = "tools") {
            HCard {
                HArrowItem("DEX 提取", "提取并导出应用运行时加载的 DEX", HIcons.Chip, onClick = dex)
                HDivider(inset = 16.dp)
                HArrowItem("隐蔽性", "管理隐藏功能和生效范围", HIcons.Shield, onClick = stealth)
                HDivider(inset = 16.dp)
                HArrowItem(stringResource(R.string.home_log), stringResource(R.string.home_log_detail),
                    HIcons.History, onClick = logs)
            }
        }
        item(key = "info:title") { HSectionTitle("运行环境") }
        item(key = "info") { DeviceInfoCard(c, metrics.installed) }
        item(key = "root:title") { HSectionTitle("高级扫描权限") }
        item(key = "root") { HCard { RootStatusRows(c) } }
    }
}

@Composable
private fun FrameworkStatusCard(c: ManagerController) {
    val status = c.status
    val (title, icon, tone) = when {
        status.checking -> Triple(R.string.home_connecting, HIcons.Refresh, Tone.NEUTRAL)
        status.canSync -> Triple(R.string.home_connected, HIcons.CheckRing, Tone.SUCCESS)
        status.connected -> Triple(R.string.home_incompatible, HIcons.AlertRing, Tone.WARNING)
        else -> Triple(R.string.home_offline, HIcons.AlertRing, Tone.DANGER)
    }
    val detail = when {
        status.checking -> stringResource(R.string.home_connecting_short)
        status.canSync -> listOf(
            status.frameworkName.ifBlank { "Hook" }, status.frameworkVersion,
            if (status.apiVersion > 0) "API ${status.apiVersion}" else "",
        ).filter(String::isNotBlank).joinToString(" · ")
        status.connected -> stringResource(R.string.home_incompatible_short)
        else -> stringResource(R.string.home_offline_short)
    }
    val container = toneContainer(tone)
    val color = if (HStyle.reducedMotion) container
        else animateColorAsState(container, tween(180), label = "frameworkStatus").value
    HCard(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, color = color) {
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            HItemIcon(icon, tint = toneColor(tone), size = 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                HText(stringResource(R.string.home_status_label), size = 12, muted = true, weight = FontWeight.Medium)
                HText(stringResource(title), size = 24, weight = FontWeight.Bold)
                HText(detail, size = 14, muted = true)
            }
        }
    }
}

@Composable
private fun OverviewCards(c: ManagerController, metrics: OverviewMetrics, ready: Boolean, apps: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MetricCard(stringResource(R.string.home_enabled), metrics.configured.takeIf { ready }, Modifier.weight(1f),
            tone = Tone.ACCENT, onClick = apps)
        val needsAttention = ready && metrics.needsAttention > 0
        MetricCard(stringResource(R.string.home_review), metrics.needsAttention.takeIf { ready }, Modifier.weight(1f),
            tone = if (needsAttention) Tone.WARNING else Tone.NEUTRAL,
            onClick = if (needsAttention && c.canAdaptAllPresets) c::adaptAllPresets else null)
    }
}

@Composable
private fun MetricCard(title: String, value: Int?, modifier: Modifier, tone: Tone, onClick: (() -> Unit)?) {
    HCard(modifier.fillMaxHeight(), padding = 16.dp, onClick = onClick) {
        HText(value?.toString() ?: "—", size = 26, weight = FontWeight.Bold, color = toneColor(tone))
        HText(title, size = 13, muted = true)
    }
}

@Composable
private fun ShortcutCard(title: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    HCard(modifier.fillMaxHeight(), padding = 16.dp, onClick = onClick) {
        HItemIcon(icon)
        Spacer(Modifier.height(8.dp))
        HText(title, size = 15, weight = FontWeight.SemiBold)
    }
}

@Composable
private fun DeviceInfoCard(c: ManagerController, userAppCount: Int) {
    val context = LocalContext.current
    val userSerial by produceState<Long?>(null, context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.getSystemService(UserManager::class.java)
                    ?.getSerialNumberForUser(Process.myUserHandle())?.takeIf { it >= 0 }
            }.getOrNull()
        }
    }
    val userLabel = userSerial?.let { "用户 $it" } ?: "当前用户"
    val appsLabel = when {
        c.loadingApps && !c.appsLoaded -> "正在读取"
        c.appsError != null -> "读取失败"
        c.appsLoaded -> "$userAppCount 个用户应用"
        else -> "正在读取"
    }
    HCard {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
            InfoLine(HIcons.Device, "设备", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            InfoLine(HIcons.Info, "Android 版本", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                (Build.SUPPORTED_ABIS.firstOrNull() ?: "未知架构"))
            InfoLine(HIcons.Tune, "Hook 框架", when {
                c.status.checking -> stringResource(R.string.home_connecting)
                c.status.connected -> listOf(c.status.frameworkName, c.status.frameworkVersion,
                    if (c.status.apiVersion > 0) "API ${c.status.apiVersion}" else "").filter(String::isNotBlank).joinToString(" · ")
                else -> "未连接"
            })
            InfoLine(HIcons.Apps, "应用", "$userLabel · $appsLabel")
            InfoLine(HIcons.Favorites, "Hookit", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        }
    }
}

@Composable
private fun InfoLine(icon: ImageVector, title: String, value: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.padding(end = 14.dp).size(22.dp), tint = HStyle.colors.ink)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            HText(title, size = 15, weight = FontWeight.Medium)
            HText(value.ifBlank { "—" }, size = 13, muted = true)
        }
    }
}
