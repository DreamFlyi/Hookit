package com.dreamfly.hookit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.R
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.InstalledApp
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.core.AppProfile
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon

internal fun customState(c: ManagerController, pkg: String): Pair<String, Tone> = customProfileStatus(
    c.isInstalled(pkg), c.profiles[pkg], pkg in c.stalePackages, c.status.canSync,
    c.syncedRevisions[pkg], c.runtimeStates[pkg].orEmpty().toList(),
)

/* ------------------------------------------------------------------------------------------
 * 应用 tab — 按应用管理规则与扩展
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun AppListScreen(c: ManagerController, open: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(DirectoryFilter.USER) }
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val profiles = c.profiles
    val configured = remember(profiles) { profiles.filterValues { it.hasCustomConfiguration }.keys }
    val apps = c.apps
    val scoped = c.status.scope
    val candidates = remember(apps, configured, scoped, filter) { appDirectory(apps, configured, scoped, filter) }
    val directory = remember(candidates, search) { candidates.matching(search) }
    LaunchedEffect(c) { c.refreshFrameworkStatus() }
    val categories = listOf(stringResource(R.string.dir_user), stringResource(R.string.dir_system),
        stringResource(R.string.dir_configured))
    val changeFilter: (DirectoryFilter) -> Unit = {
        filter = it
        focus.clearFocus()
        scope.launch { listState.scrollToItem(0) }
    }
    val openApp: (String) -> Unit = { focus.clearFocus(); open(it) }
    val configuredTitle = stringResource(R.string.dir_configured_group, directory.configured.size)
    val remainingTitle = if (directory.configured.isEmpty())
        stringResource(R.string.dir_all_group, categories[filter.ordinal], directory.remaining.size)
    else stringResource(R.string.dir_other_group, directory.remaining.size)

    // Rows of one group touch each other, so this page manages its own vertical rhythm.
    HPage(stringResource(R.string.dir_title), subtitle = stringResource(R.string.dir_subtitle), listState = listState,
        spacing = 0.dp, actions = {
            HIconAction(HIcons.Refresh, stringResource(R.string.dir_retry), enabled = !c.loadingApps) { c.refresh(true) }
        }) {
        item(key = "search") {
            HSearchBar(search, stringResource(R.string.dir_search), Modifier.padding(bottom = 12.dp)) { search = it }
        }
        item(key = "filter") {
            HFilterTabs(categories, filter.ordinal, Modifier.padding(bottom = 8.dp)) { changeFilter(DirectoryFilter.entries[it]) }
        }
        val failed = c.appsError != null
        if (failed) item(key = "error") {
            Box(Modifier.padding(vertical = 4.dp)) { HBanner(if (c.apps.isEmpty()) c.appsError.orEmpty() else stringResource(R.string.dir_cached), Tone.WARNING,
                action = if (c.loadingApps) "正在读取…" else stringResource(R.string.dir_retry),
                actionEnabled = !c.loadingApps, onAction = { if (!c.loadingApps) c.refresh(true) }) }
        }
        if (c.loadingApps && !directory.isEmpty) item(key = "refresh") {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                HSpinner(size = 16.dp)
                HText(stringResource(R.string.dir_refreshing), size = 13, muted = true)
            }
        }
        appGroup("configured", configuredTitle, directory.configured, c, openApp)
        appGroup("remaining", remainingTitle, directory.remaining, c, openApp)
        if (directory.isEmpty && (!failed || c.apps.isNotEmpty())) item(key = "empty") {
            Column {
                when {
                    !c.appsLoaded && c.loadingApps -> HLoadingState(stringResource(R.string.dir_loading))
                    search.isNotBlank() -> {
                        HEmptyState(stringResource(R.string.dir_empty_search))
                        HButton(stringResource(R.string.dir_clear_search), style = HButtonStyle.SECONDARY) { search = "" }
                    }
                    filter == DirectoryFilter.CONFIGURED -> {
                        HEmptyState(stringResource(R.string.dir_empty_configured), HIcons.Code)
                        HButton(stringResource(R.string.dir_browse_user), style = HButtonStyle.SECONDARY) {
                            changeFilter(DirectoryFilter.USER)
                        }
                    }
                    else -> HEmptyState(stringResource(R.string.dir_empty_category), HIcons.Apps)
                }
            }
        }
    }
}

/**
 * One visual card per group, one lazy item per application: the rounded corners belong to the
 * first and last rows so off-screen icons are never loaded eagerly.
 */
private fun LazyListScope.appGroup(
    id: String, title: String, apps: List<InstalledApp>, c: ManagerController, open: (String) -> Unit,
) {
    if (apps.isEmpty()) return
    item(key = "group:$id", contentType = "group") { HSectionTitle(title, Modifier.padding(top = 4.dp, bottom = 8.dp)) }
    itemsIndexed(apps, key = { _, app -> app.packageName }, contentType = { _, _ -> "app" }) { index, app ->
        val top = if (index == 0) 16.dp else 0.dp
        val bottom = if (index == apps.lastIndex) 16.dp else 0.dp
        AppDirectoryRow(app, c, RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
            divider = index != apps.lastIndex, open)
    }
    item(key = "space:$id", contentType = "space") { Spacer(Modifier.height(8.dp)) }
}

@Composable
private fun AppDirectoryRow(
    app: InstalledApp, c: ManagerController, shape: RoundedCornerShape, divider: Boolean, open: (String) -> Unit,
) {
    val label = app.directoryLabel
    val profile = c.profiles[app.packageName]
    val manageLabel = stringResource(R.string.dir_manage_app, label)
    Column(Modifier.fillMaxWidth().clip(shape).background(HStyle.colors.surface)) {
        BasicComponent(
            onClick = { open(app.packageName) }, onClickLabel = manageLabel,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            startAction = { Box(Modifier.padding(end = 14.dp)) { AppIcon(app.packageName, label, app.versionCode) } },
            endActions = { Icon(HIcons.Forward, null, Modifier.size(18.dp), tint = HStyle.colors.secondary) },
        ) {
            HText(label, size = 16, weight = FontWeight.Medium, maxLines = 1)
            if (label != app.packageName) HText(app.packageName, size = 12, muted = true, maxLines = 1)
            if (profile?.hasCustomConfiguration == true) {
                val (status, tone) = customState(c, app.packageName)
                val ruleCount = profile.rules.count { it.presetId == null }
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HTag(status, tone)
                    if (ruleCount > 0) HTag(stringResource(R.string.dir_list_rule_count, ruleCount), Tone.ACCENT)
                    if (profile.enabledExtensions.isNotEmpty()) HTag(stringResource(
                        if (profile.extensionsEnabled) R.string.dir_list_extension_count else R.string.dir_list_extensions_paused,
                        profile.enabledExtensions.size), Tone.NEUTRAL)
                }
            } else if (app.packageName in c.status.scope) {
                Row(Modifier.padding(top = 4.dp)) { HTag("已在作用域", Tone.NEUTRAL) }
            }
        }
        if (divider) HDivider(inset = 76.dp)
    }
}

/* ------------------------------------------------------------------------------------------
 * App detail
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun AppDetailScreen(
    c: ManagerController, pkg: String?, onBack: () -> Unit, launch: (String) -> Unit,
    rules: () -> Unit, logs: (String?) -> Unit, extensions: () -> Unit, advanced: () -> Unit,
) {
    val title = pkg?.let { c.app(it)?.directoryLabel } ?: "应用详情"
    ProfileGate(c, pkg, title, onBack) { profile ->
        val app = c.app(profile.packageName)
        val editable = c.canEdit(profile.packageName)
        val custom = profile.rules.filter { it.presetId == null }
        HPage(title, onBack = onBack, actions = {
            if (app != null) HIconAction(HIcons.Play, stringResource(R.string.dir_open)) { launch(profile.packageName) }
        }) {
            item(key = "header") {
                AppHeaderCard(profile.packageName, app?.directoryLabel ?: profile.packageName, app?.versionCode ?: 0,
                    listOf(
                        if (app?.directoryLabel != null && app.directoryLabel != profile.packageName) profile.packageName else "",
                        when {
                            app == null -> stringResource(R.string.dir_not_installed)
                            app.versionName.isBlank() -> stringResource(R.string.dir_version_code, app.versionCode)
                            else -> stringResource(R.string.dir_version, app.versionName, app.versionCode)
                        },
                    ), customState(c, profile.packageName)) {
                    HDivider()
                    HSwitchItem(stringResource(R.string.dir_enable), profile.enabled,
                        summary = stringResource(if (profile.hasConfiguredFeatures) R.string.dir_enable_effect else R.string.dir_enable_new),
                        enabled = editable && profile.hasConfiguredFeatures) { c.toggleApp(profile.packageName, it) }
                }
            }
            item(key = "manage:title") { HSectionTitle(stringResource(R.string.dir_app_management)) }
            item(key = "manage") {
                HCard {
                    HArrowItem(stringResource(R.string.dir_rules),
                        if (custom.isEmpty()) stringResource(R.string.dir_no_rules)
                        else stringResource(R.string.dir_rules_summary, custom.size, custom.count { it.enabled }),
                        HIcons.Code, value = custom.size.takeIf { it > 0 }?.toString(), onClick = rules)
                    HArrowItem(stringResource(R.string.dir_logs), stringResource(R.string.dir_logs_help), HIcons.History,
                        onClick = { logs(null) })
                }
            }
            item(key = "extra:title") { HSectionTitle(stringResource(R.string.dir_extra)) }
            item(key = "extra") {
                val chosen = profile.enabledExtensions.size
                HCard {
                    HArrowItem(stringResource(R.string.dir_extension), when {
                        chosen == 0 -> stringResource(R.string.dir_extension_help)
                        !profile.extensionsEnabled -> stringResource(R.string.dir_list_extensions_paused, chosen)
                        else -> stringResource(R.string.dir_list_extension_count, chosen)
                    }, HIcons.Presets, onClick = extensions)
                    HArrowItem(stringResource(R.string.dir_advanced), stringResource(R.string.dir_advanced_help), HIcons.Tune,
                        onClick = advanced)
                }
            }
            item(key = "sync:title") { HSectionTitle(stringResource(R.string.dir_sync_section)) }
            item(key = "sync") { AppSyncCard(c, profile, app != null, editable) }
        }
    }
}

@Composable
private fun AppSyncCard(c: ManagerController, p: AppProfile, installed: Boolean, editable: Boolean) {
    val pkg = p.packageName
    val scoped = pkg in c.status.scope
    val extensionsOnly = p.enabledExtensions.isNotEmpty() && p.rules.isEmpty()
    var showReceipt by rememberSaveable(pkg) { mutableStateOf(false) }
    val synced = p.revision == c.syncedRevisions[pkg]
    val guidance = when {
        !installed -> stringResource(R.string.dir_sync_not_installed)
        !c.status.canSync -> stringResource(R.string.dir_sync_no_framework)
        !scoped -> stringResource(R.string.dir_sync_no_scope)
        !p.hasConfiguredFeatures -> stringResource(R.string.dir_sync_no_rules)
        extensionsOnly && (pkg in c.stalePackages || p.fingerprint == null) -> stringResource(R.string.dir_sync_new_version)
        pkg in c.stalePackages -> stringResource(R.string.dir_sync_check_rules)
        else -> c.syncStates[pkg] ?: stringResource(if (synced) R.string.dir_sync_done else R.string.dir_sync_local)
    }
    val healthy = installed && c.status.canSync && scoped && synced && pkg !in c.stalePackages
    HCard {
        HInfoItem(if (healthy) "已同步" else "同步状态", guidance,
            if (healthy) HIcons.Check else HIcons.Update,
            iconTint = if (healthy) HStyle.colors.success else HStyle.colors.warning)
        HCardBody {
            c.scanErrors[pkg]?.let { HText(it, size = 13, color = HStyle.colors.warning) }
            if (installed && c.status.canSync && !scoped) {
                HButton(stringResource(R.string.dir_request_scope), enabled = editable) { c.requestExtractScope(pkg) }
            } else {
                HButton(stringResource(R.string.dir_sync), style = HButtonStyle.SECONDARY,
                    enabled = editable && installed && c.status.canSync && scoped && p.hasConfiguredFeatures &&
                        (p.fingerprint != null || p.forcePresets || extensionsOnly), onClick = c::retrySync)
            }
        }
        val receipt = c.receipts[pkg]?.takeIf(String::isNotBlank)
        if (receipt != null) {
            HDivider()
            HArrowItem(stringResource(R.string.dir_receipt),
                stringResource(if (showReceipt) R.string.dir_hide_receipt else R.string.dir_show_receipt),
                HIcons.Report, onClick = { showReceipt = !showReceipt })
            if (showReceipt) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                SelectionContainer { HText(receipt, size = 13, muted = true) }
            }
        }
    }
}
