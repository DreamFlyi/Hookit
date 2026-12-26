package com.dreamfly.hookit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.core.HardeningMarks
import com.dreamfly.hookit.core.StealthFeature
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Switch

/** Global stealth policy: feature groups, extra hidden packages, reach and the app list. */
@Composable
internal fun StealthScreen(c: ManagerController, onBack: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var editingHidden by rememberSaveable { mutableStateOf(false) }
    var hiddenSession by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { c.refreshAppsIfNeeded() }
    val policy = c.globalStealth
    val apps = c.apps
    val selectedPackages = policy.blacklist
    val candidates = remember(apps, selectedPackages, filter) { stealthAppEntries(apps, selectedPackages, filter = filter) }
    val entries = remember(candidates, search) { candidates.matchingApps(search) }
    val editable = c.canEditGlobalStealth
    val groups = listOf(
        Triple("基础隐藏", null, StealthFeature.entries.filter { it.proactive }),
        Triple("减少运行痕迹", "开启后可能减少运行日志", StealthFeature.entries.filter { !it.proactive && !it.native }),
        Triple("底层检测", "Native ART Hook，可能导致崩溃", StealthFeature.entries.filter { it.native }),
    )
    HPage("隐蔽性", onBack = onBack, spacing = 0.dp) {
        item(key = "scope:title") { HSectionTitle("生效范围", Modifier.padding(bottom = 8.dp)) }
        item(key = "scope") {
            Column(Modifier.padding(bottom = 12.dp)) {
                HCard {
                    HDropdownItem(
                        title = "生效模式",
                        options = listOf("黑名单模式", "全局模式"),
                        selected = if (policy.allApps) 1 else 0,
                        summary = if (policy.allApps) "勾选的应用将被排除" else "仅对勾选的应用启用隐藏",
                        enabled = editable,
                        onSelect = { c.toggleGlobalStealthScope(it == 1) },
                    )
                }
            }
        }
        groups.forEach { (title, caption, features) ->
            if (features.isEmpty()) return@forEach
            item(key = "features:$title:title") { HSectionTitle(title, Modifier.padding(bottom = 8.dp)) }
            item(key = "features:$title") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    HCard {
                        features.forEach { feature ->
                            HSwitchItem(feature.title, c.globalStealthEnabled(feature), summary = feature.description,
                                enabled = editable) { c.toggleGlobalStealth(feature, it) }
                        }
                    }
                    if (caption != null) HText(caption, Modifier.padding(horizontal = 16.dp), size = 12, muted = true)
                }
            }
        }
        item(key = "hidden:title") { HSectionTitle("额外隐藏的应用", Modifier.padding(bottom = 8.dp)) }
        item(key = "hidden") {
            Column(Modifier.padding(bottom = 12.dp)) {
                HCard {
                    HArrowItem("编辑隐藏名单",
                        if (policy.hiddenPackages.isEmpty()) "内置名单包含 ${HardeningMarks.riskyPackages.size} 个应用"
                        else "已添加 ${policy.hiddenPackages.size} 个应用",
                        HIcons.Hide, value = policy.hiddenPackages.size.takeIf { it > 0 }?.toString(), enabled = editable,
                        onClick = { hiddenSession++; editingHidden = true })
                }
            }
        }
        item(key = "apps:title") {
            HSectionTitle(if (policy.allApps) "排除的应用" else "黑名单", Modifier.padding(bottom = 8.dp)) {
                HTag("已选 ${policy.blacklist.size}", Tone.ACCENT)
            }
        }
        item(key = "apps:search") { HSearchBar(search, "搜索应用名称或包名", Modifier.padding(bottom = 12.dp)) { search = it } }
        item(key = "apps:filter") {
            HFilterTabs(listOf("用户应用", "全部应用", "已选择"), filter, Modifier.padding(bottom = 12.dp)) { filter = it }
        }
        c.appsError?.let { error ->
            item(key = "apps:error") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    HBanner(error, Tone.WARNING,
                        action = if (c.loadingApps) "正在读取…" else "重新读取",
                        actionEnabled = !c.loadingApps, onAction = { if (!c.loadingApps) c.refresh(true) })
                }
            }
        }
        itemsIndexed(entries, key = { _, app -> app.packageName }, contentType = { _, _ -> "app" }) { index, app ->
            val top = if (index == 0) 16.dp else 0.dp
            val bottom = if (index == entries.lastIndex) 16.dp else 0.dp
            val selected = app.packageName in policy.blacklist
            Column(Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
                .background(HStyle.colors.surface)) {
                BasicComponent(
                    onClick = if (editable) ({ c.toggleStealthPackage(app.packageName, if (policy.allApps) selected else !selected) }) else null,
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    startAction = { Box(Modifier.padding(end = 14.dp)) { AppIcon(app.packageName, app.label, app.versionCode, 40.dp, installed = app.installed) } },
                    endActions = {
                        Switch(checked = selected, enabled = editable, onCheckedChange = {
                            c.toggleStealthPackage(app.packageName, if (policy.allApps) !it else it)
                        })
                    },
                ) {
                    HText(app.label, weight = FontWeight.Medium, maxLines = 1)
                    HText(app.packageName, size = 12, muted = true, maxLines = 1)
                    if (!app.installed) HText("未安装", size = 12, color = HStyle.colors.warning)
                }
                if (index != entries.lastIndex) HDivider(inset = 70.dp)
            }
        }
        if (entries.isEmpty()) item(key = "apps:empty") {
            when {
                !c.appsLoaded && c.loadingApps -> HLoadingState("正在读取应用…")
                !c.appsLoaded && c.appsError != null -> HEmptyState("暂时无法读取应用列表", HIcons.AlertRing)
                else -> HEmptyState("没有匹配的应用", HIcons.Apps)
            }
        }
    }
    key(hiddenSession) { HiddenPackagesSheet(c, editingHidden) { editingHidden = false } }
}

@Composable
private fun HiddenPackagesSheet(c: ManagerController, show: Boolean, dismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(c.globalStealth.hiddenPackages.sorted().joinToString("\n")) }
    var error by remember { mutableStateOf<String?>(null) }
    HSheet(show, "额外隐藏的应用", dismiss) {
        HText("内置名单默认隐藏 ${HardeningMarks.riskyPackages.size} 个高风险应用." +
            "这里只填写名单之外的应用",
            size = 13, muted = true)
        HTextField("每行一个应用包名", text, multiline = true, limit = 5000, enabled = c.canEditGlobalStealth, error = error,
            ) { text = it; error = null }
        HButtonRow("取消", dismiss, "保存", {
            error = c.saveHiddenPackages(text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList())
            if (error == null) dismiss()
        }, primaryEnabled = c.canEditGlobalStealth)
    }
}
