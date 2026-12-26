package com.dreamfly.hookit.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.platform.RootState
import top.yukonga.miuix.kmp.basic.BasicComponent

/* ------------------------------------------------------------------------------------------
 * Shared: ROOT status and export destination
 * ---------------------------------------------------------------------------------------- */

/** ROOT authorization rows for an HCard (home and DEX extraction). */
@Composable
internal fun RootStatusRows(c: ManagerController) {
    val busy = c.checkingRoot || c.requestingRoot
    val (label, tone) = if (busy) "检查中" to Tone.NEUTRAL else when (c.rootStatus.state) {
        RootState.GRANTED -> "已授权" to Tone.SUCCESS
        RootState.AVAILABLE -> "待确认" to Tone.WARNING
        RootState.DENIED -> "未授权" to Tone.WARNING
        RootState.ERROR -> "检查失败" to Tone.DANGER
        RootState.UNAVAILABLE -> "未检测到" to Tone.NEUTRAL
    }
    HInfoItem("ROOT 权限", when {
        c.checkingRoot -> "正在检查…"
        c.requestingRoot -> "等待 ROOT 管理器授权…"
        c.rootStatus.granted -> "内存扫描受限时使用 ROOT 扫描"
        else -> c.rootStatus.detail
    }, HIcons.Lock, iconTint = toneColor(if (tone == Tone.NEUTRAL) Tone.ACCENT else tone)) {
        if (busy) HSpinner() else HTag(label, tone)
    }
    if (!c.rootStatus.granted) HCardBody(Modifier.padding(top = 0.dp)) {
        HButton("申请 ROOT 权限", enabled = !busy && c.scanningPackage == null, style = HButtonStyle.SECONDARY,
            onClick = c::requestRoot)
    }
}

/** Export switch and destination rows for an HCard. */
@Composable
internal fun DumpExportRows(c: ManagerController, alwaysExport: Boolean = false) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) c.setDumpExportTree(uri)
    }
    val canChange = !c.changingDumpExportDirectory && c.scanningPackage == null
    if (!alwaysExport) HSwitchItem("导出 DEX", c.exportDump, enabled = canChange,
        summary = "将提取到的代码文件保存到所选目录", onChange = c::setDumpExport)
    if (c.exportDump || alwaysExport) {
        val directory = c.dumpExportTree?.let(::displayTree) ?: c.dumpExportLocation
        HArrowItem(if (c.changingDumpExportDirectory) "正在保存目录…" else "导出目录", directory, HIcons.Folder,
            enabled = canChange, onClick = { picker.launch(c.dumpExportTree?.let(Uri::parse)) })
        if (c.dumpExportTree != null) HArrowItem("恢复默认目录", "dex-dump", HIcons.Reset, enabled = canChange,
            onClick = { c.setDumpExportTree(null) })
    }
}

private fun displayTree(uri: String): String = runCatching {
    val documentId = DocumentsContract.getTreeDocumentId(Uri.parse(uri))
    Uri.decode(documentId.substringAfter(':', documentId)).ifBlank { "已选择目录" }
}.getOrDefault("已选择目录")

/* ------------------------------------------------------------------------------------------
 * DEX 提取
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun DexExtractScreen(c: ManagerController, onBack: () -> Unit, launch: (String) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var deepScan by rememberSaveable { mutableStateOf(false) }
    var invoke by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { c.refreshFrameworkStatus(); c.refreshAppsIfNeeded() }
    val apps = c.apps
    val scope = c.status.scope
    val candidates = remember(apps, scope, filter) {
        val visible = apps.filter { app ->
            app.installed && app.packageName != Contract.MANAGER_PACKAGE && app.packageName != "android" &&
                (filter == 1 || !app.system)
        }
        val (scoped, other) = visible.partition { it.packageName in scope }
        scoped + other
    }
    val entries = remember(candidates, search) { candidates.matchingApps(search) }
    val enabled = !c.busy && c.scanningPackage == null && !c.requestingRoot && !c.checkingRoot && !c.changingDumpExportDirectory
    HPage("DEX 提取", subtitle = "提取应用运行时已加载的 DexFile", onBack = onBack, spacing = 0.dp) {
        if (!c.status.canSync) item(key = "framework") {
            Box(Modifier.padding(bottom = 12.dp)) { HBanner(c.status.description, Tone.DANGER, HIcons.AlertRing, title = "框架不可用") }
        }
        item(key = "root:title") { HSectionTitle("权限", Modifier.padding(bottom = 8.dp)) }
        item(key = "root") { Box(Modifier.padding(bottom = 12.dp)) { HCard { RootStatusRows(c) } } }
        item(key = "export:title") { HSectionTitle("保存位置", Modifier.padding(bottom = 8.dp)) }
        item(key = "export") { Box(Modifier.padding(bottom = 12.dp)) { HCard { DumpExportRows(c, alwaysExport = true) } } }
        item(key = "mode:title") { HSectionTitle("提取方式", Modifier.padding(bottom = 8.dp)) }
        item(key = "mode") {
            Box(Modifier.padding(bottom = 12.dp)) {
                HCard {
                    HSwitchItem("深度扫描", deepScan, enabled = enabled,
                        summary = "进一步搜索应用内存，可能找到更多代码，耗时也会增加") { deepScan = it }
                    HSwitchItem(ACTIVE_INVOCATION_LABEL, invoke, enabled = enabled, summary = ACTIVE_INVOCATION_DESCRIPTION) { invoke = it }
                }
            }
        }
        item(key = "apps:title") {
            HSectionTitle("选择应用", Modifier.padding(bottom = 8.dp)) { HText("${entries.size} 个", size = 12, muted = true) }
        }
        item(key = "apps:search") { HSearchBar(search, "搜索应用名称或包名", Modifier.padding(bottom = 12.dp)) { search = it } }
        item(key = "apps:filter") { HFilterTabs(listOf("用户应用", "全部应用"), filter, Modifier.padding(bottom = 12.dp)) { filter = it } }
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
            val scoped = app.packageName in scope
            val top = if (index == 0) 16.dp else 0.dp
            val bottom = if (index == entries.lastIndex) 16.dp else 0.dp
            val actionable = enabled && c.status.canSync
            Column(Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
                .background(HStyle.colors.surface)) {
                BasicComponent(
                    enabled = actionable,
                    onClick = {
                        if (scoped) { if (c.extractDex(app.packageName, deepScan, invoke)) launch(app.packageName) }
                        else c.requestExtractScope(app.packageName)
                    },
                    onClickLabel = if (scoped) "提取 ${app.label}" else "授权 ${app.label} 作用域",
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    startAction = { Box(Modifier.padding(end = 14.dp)) { AppIcon(app.packageName, app.label, app.versionCode, 40.dp) } },
                    endActions = {
                        HTag(if (scoped) "提取" else "授权", if (scoped) Tone.ACCENT else Tone.WARNING)
                    },
                ) {
                    HText(app.label, weight = FontWeight.Medium, maxLines = 1)
                    HText(app.packageName, size = 12, muted = true, maxLines = 1)
                    if (!scoped) HText("先在框架中授权此应用", size = 12, color = HStyle.colors.warning)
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
}
