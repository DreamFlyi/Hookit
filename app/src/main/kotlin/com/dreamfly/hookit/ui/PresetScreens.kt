package com.dreamfly.hookit.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.core.*

internal fun presetState(c: ManagerController, preset: AppPreset): Pair<String, Tone> {
    val pkg = preset.packageName
    return when {
        !c.appsLoaded -> "检测中" to Tone.NEUTRAL
        c.appsError != null && c.app(pkg) == null -> "读取失败" to Tone.WARNING
        else -> presetProfileStatus(c.app(pkg) != null, c.profiles[pkg], pkg in c.stalePackages, c.scanErrors[pkg] != null,
            c.scanningPackage == pkg, c.status.canSync, c.syncedRevisions[pkg], c.runtimeStates[pkg].orEmpty())
    }
}

/* ------------------------------------------------------------------------------------------
 * 预设 tab
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun PresetListScreen(c: ManagerController, open: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var installedOnly by rememberSaveable { mutableIntStateOf(0) }
    val installedCount = remember(c.apps) { PresetCatalog.entries.count { c.app(it.packageName) != null } }
    val entries = remember(c.apps, search, installedOnly) {
        val query = search.trim()
        PresetCatalog.entries.filter { preset ->
            (installedOnly == 0 || c.app(preset.packageName) != null) &&
                (preset.title.contains(query, true) || preset.packageName.contains(query, true))
        }.sortedBy { c.app(it.packageName) == null }
    }
    HPage("预设", subtitle = "内置的应用增强方案", actions = {
        if (c.canAdaptAllPresets) HIconAction(HIcons.Scan, "适配全部已安装应用", onClick = c::adaptAllPresets)
    }) {
        item(key = "search") { HSearchBar(search, "搜索应用名称或包名") { search = it } }
        item(key = "filter") {
            HFilterTabs(listOf("全部 ${PresetCatalog.entries.size}", "已安装 $installedCount"), installedOnly) { installedOnly = it }
        }
        if (c.appsError != null) item(key = "error") {
            HBanner("暂时无法更新安装状态，你仍然可以浏览全部预设。", Tone.WARNING,
                action = if (c.loadingApps) "正在读取…" else "重新读取",
                actionEnabled = !c.loadingApps, onAction = { if (!c.loadingApps) c.refresh(true) })
        }
        items(entries, key = { it.packageName }) { preset -> PresetRow(c, preset) { open(preset.packageName) } }
        if (entries.isEmpty()) item(key = "empty") {
            Column {
                if (!c.appsLoaded && c.appsError == null) HLoadingState("正在读取已安装的应用…")
                else HEmptyState(when {
                    search.isNotBlank() -> "没有找到这个预设，试试应用名称或包名。"
                    c.appsError != null -> "暂时无法确认哪些应用已安装"
                    else -> "这台设备上暂无安装带预设的应用"
                }, HIcons.Presets)
                if (installedOnly != 0 || search.isNotEmpty()) HButton("查看全部预设", style = HButtonStyle.SECONDARY) {
                    search = ""; installedOnly = 0
                }
            }
        }
    }
}

@Composable
private fun PresetRow(c: ManagerController, preset: AppPreset, open: () -> Unit) {
    val (label, tone) = presetState(c, preset)
    val app = c.app(preset.packageName)
    val featureCount = remember(preset.packageName) {
        PresetCatalog.defaults(preset.packageName)?.let { PresetOptions.groups(it).size } ?: 0
    }
    HCard(onClick = open) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AppIcon(preset.packageName, preset.title, app?.versionCode ?: 0)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HText(preset.title, size = 16, weight = FontWeight.Medium, maxLines = 1)
                HText(listOfNotNull(app?.versionName?.takeIf(String::isNotBlank)?.let { "v$it" }, "$featureCount 项功能")
                    .joinToString(" · "), size = 13, muted = true, maxLines = 1)
                HTag(label, tone)
            }
            top.yukonga.miuix.kmp.basic.Icon(HIcons.Forward, null, Modifier.size(18.dp), tint = HStyle.colors.secondary)
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * Preset detail
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun PresetDetailScreen(
    c: ManagerController, pkg: String?, onBack: () -> Unit, launch: (String) -> Unit,
    edit: (AppRule) -> Unit, advanced: () -> Unit,
) {
    val title = pkg?.let(PresetCatalog::find)?.title ?: "预设"
    ProfileGate(c, pkg, title, onBack) { p ->
        val preset = PresetCatalog.find(p.packageName)
        if (preset == null) {
            HPage(title, onBack = onBack) { item { HEmptyState("这个应用没有内置预设", HIcons.Presets) } }
            return@ProfileGate
        }
        PresetDetail(c, p, preset, onBack, launch, edit, advanced)
    }
}

@Composable
private fun PresetDetail(
    c: ManagerController, p: AppProfile, preset: AppPreset, onBack: () -> Unit, launch: (String) -> Unit,
    edit: (AppRule) -> Unit, advanced: () -> Unit,
) {
    val app = c.app(p.packageName)
    val status = presetState(c, preset)
    val options = remember(p) { PresetOptions.groups(p) }
    var search by rememberSaveable(p.packageName) { mutableStateOf("") }
    var showDiagnostics by rememberSaveable(p.packageName) { mutableStateOf(false) }
    val searchable = options.size >= 6
    val categories = remember(options, search) {
        // A catalog update may reduce the option count and remove the search field.
        val query = if (searchable) search.trim() else ""
        options.filter { option ->
            query.isBlank() || listOf(option.title, option.description, option.category).any { it.contains(query, true) }
        }.groupBy { it.category }
    }
    val editable = c.canEdit(p.packageName)
    val mismatch = app != null && app.versionCode != preset.versionCode
    val error = c.scanErrors[p.packageName]
    val adapting = c.scanningPackage == p.packageName
    val needsAdaptation = !p.forcePresets && app != null && (error != null || p.packageName in c.stalePackages || !p.adapted)

    HPage(preset.title, onBack = onBack, actions = {
        if (app != null) HIconAction(HIcons.Play, "打开${preset.title}") { launch(p.packageName) }
        HIconAction(HIcons.Tune, "高级设置", onClick = advanced)
    }) {
        item(key = "header") {
            AppHeaderCard(p.packageName, preset.title, app?.versionCode ?: 0, listOf(
                app?.versionName?.let { "版本 $it · 参考 ${preset.version}" } ?: "尚未安装",
                "${options.count { it.enabled || it.partial }} / ${options.size} 项功能开启",
            ), status) {
                HDivider()
                HSwitchItem("启用此应用", p.enabled, summary = "关闭后保留全部选择，不再 Hook 此应用",
                    enabled = editable) { c.toggleApp(p.packageName, it) }
            }
        }
        if (p.forcePresets) item(key = "forced") {
            val missing = p.rules.filter { it.enabled && it.action != HookAction.PRESET_AUX && it.descriptor == null }
            HBanner(
                if (missing.isEmpty()) "直接按预设方法 Hook，应用更新后继续使用，不执行方法扫描。"
                else "以下功能没有可直接使用的预设方法：${missing.joinToString { it.name }}",
                if (missing.isEmpty()) Tone.ACCENT else Tone.WARNING, HIcons.Info, title = "强制启用预设",
            )
        }
        if (needsAdaptation || adapting) item(key = "adapt") {
            HCard(color = toneContainer(if (adapting) Tone.ACCENT else Tone.WARNING)) {
                HInfoItem(
                    when { adapting -> "正在适配…"; error != null -> "部分功能尚未适配"
                        p.packageName in c.stalePackages -> "应用更新后需要重新适配"; else -> "首次使用需要适配" },
                    if (mismatch) "当前 ${app.versionName} · 参考 ${preset.version}" else "定位当前版本中的目标方法",
                    HIcons.Scan, iconTint = toneColor(if (adapting) Tone.ACCENT else Tone.WARNING),
                ) { if (adapting) HSpinner() }
                if (!adapting || error != null) HCardBody(Modifier.padding(top = 0.dp)) {
                    if (error != null) {
                        if (showDiagnostics) SelectionContainer { HText(error, size = 12, muted = true) }
                        else HText(error.lineSequence().firstOrNull().orEmpty(), size = 13, color = HStyle.colors.warning, maxLines = 2)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (error != null) HButton(if (showDiagnostics) "收起详情" else "查看详情", Modifier.weight(1f),
                            style = HButtonStyle.SECONDARY) { showDiagnostics = !showDiagnostics }
                        if (editable && app != null && !adapting) HButton("适配当前版本", Modifier.weight(1f)) { c.scan(p.packageName) }
                    }
                }
            }
        }
        if (app != null && (p.forcePresets || p.adapted)) item(key = "sync") {
            val synced = c.syncedRevisions[p.packageName] == p.revision
            val syncing = c.syncStates[p.packageName] == "正在同步"
            HCard {
                HInfoItem(if (synced) "配置已同步" else "等待同步",
                    if (synced) "修改后重新启动${preset.title}生效" else c.syncStates[p.packageName] ?: "设置已保存，等待同步",
                    if (synced) HIcons.Check else HIcons.Update,
                    iconTint = if (synced) HStyle.colors.success else HStyle.colors.warning) {
                    if (!synced && !syncing) HIconAction(HIcons.Refresh, "重试同步", onClick = c::retrySync)
                    else if (syncing) HSpinner()
                }
            }
        }
        if (searchable) item(key = "search") { HSearchBar(search, "搜索功能") { search = it } }
        categories.forEach { (category, members) ->
            item(key = "cat:$category:title") {
                HSectionTitle(category) { HText("${members.count { it.enabled }} / ${members.size}", size = 12, muted = true) }
            }
            item(key = "cat:$category") {
                HCard {
                    members.forEach { option ->
                        key(option.id) {
                            HSwitchItem(option.title, option.enabled, enabled = editable,
                                summary = (if (option.partial) "部分开启 · " else "") + option.description) {
                                c.togglePresetOption(option.id, it)
                            }
                            option.rules.filter { PresetCatalog.customizable(it.id) }.forEach { rule ->
                                val count = rule.id == "clipboard-count"
                                HArrowItem(if (count) "保留条数" else "单条字数", value = "${rule.value}${if (count) " 条" else " 字"}",
                                    enabled = editable, onClick = { edit(rule) })
                            }
                        }
                    }
                }
            }
        }
        if (categories.isEmpty()) item(key = "none") { HEmptyState("没有匹配的功能") }
    }
}
