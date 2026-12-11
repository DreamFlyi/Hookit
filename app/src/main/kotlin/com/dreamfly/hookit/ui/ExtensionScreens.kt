package com.dreamfly.hookit.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.control.PatchInspection
import com.dreamfly.hookit.control.PatchInspectionModel
import com.dreamfly.hookit.core.*
import com.dreamfly.hookit.platform.HostFingerprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val extensionGroups = CustomExtension.entries.groupBy { it.group }

/* ------------------------------------------------------------------------------------------
 * 高级扩展
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun ExtensionsScreen(
    c: ManagerController, pkg: String?, inspector: PatchInspectionModel, onBack: () -> Unit,
    logs: () -> Unit, patchEntries: () -> Unit,
) {
    ProfileGate(c, pkg, "高级扩展", onBack) { p ->
        val packageName = p.packageName
        val editable = c.canEdit(packageName)
        var search by rememberSaveable(packageName) { mutableStateOf("") }
        var editor by rememberSaveable(packageName) { mutableStateOf<String?>(null) }
        var openFilter by rememberSaveable(packageName) { mutableStateOf<String?>(null) }
        // Each opening starts from the saved settings; a cancelled draft never reappears.
        var editorSession by rememberSaveable(packageName) { mutableIntStateOf(0) }
        val openEditor: (String) -> Unit = { editorSession++; editor = it }
        val query = search.trim()
        fun matches(text: String) = text.contains(query, ignoreCase = true)
        val showPatch = matches("热修复 本地补丁检查 APK ZIP DEX SHA-256")
        val showSecurity = matches("安全 程序签名与调试状态 SHA-256")
        val showNetwork = matches("网络 应用网络声明 网络权限 Wi-Fi")
        val visible = extensionGroups.mapValues { (group, entries) ->
            entries.filter { matches(group) || matches(it.title) || matches(it.description) ||
                matches(it.name) || ExtensionAlgorithms.choices(it).any(::matches) }
        }
        val records = p.extensionSettings.records
        HPage("高级扩展", subtitle = c.app(packageName)?.directoryLabel ?: packageName, onBack = onBack, actions = {
            HIconAction(HIcons.History, "查看扩展记录", onClick = logs)
        }) {
            item(key = "master") {
                HCard {
                    HSwitchItem("启用所选扩展", p.extensionsEnabled, enabled = editable, icon = HIcons.Presets,
                        summary = "已选 ${p.enabledExtensions.size} 项，暂停时保留选择。同步并重启目标应用后生效。",
                        onChange = c::setExtensionsEnabled)
                    HArrowItem("扩展记录", if (records.captureValues) "详细内容记录已开启，请注意敏感信息"
                        else "当前仅统计调用；可在记录设置中启用详情", HIcons.History, onClick = logs)
                    HArrowItem("记录设置", if (records.enabled)
                        "${records.maxRecordKb.takeIf { it > 0 }?.let { "$it KiB/条" } ?: "单条不限"} · " +
                            (records.maxCacheMb.takeIf { it > 0 }?.let { "$it MiB 缓存" } ?: "缓存不限")
                        else "记录已暂停，行为控制仍然生效", HIcons.Tune, onClick = { openEditor("records") })
                }
            }
            if (!p.enabled && p.enabledExtensions.isNotEmpty()) item(key = "off") {
                HBanner("此应用的 Hook 总开关已关闭，所选扩展不会生效。", Tone.WARNING, action = "启用此应用的 Hook",
                    onAction = { if (editable) c.toggleApp(packageName, true) })
            }
            if (GlobalStealthSettings.covers(c.globalStealth, packageName, StealthFeature.HIDE_TRAFFIC)) item(key = "quiet") {
                HBanner("此应用已开启「减少运行记录」，扩展统计暂停输出。", Tone.WARNING, HIcons.Hide)
            }
            item(key = "search") { HSearchBar(search, "搜索扩展或检查工具") { search = it } }
            for ((group, entries) in visible) {
                val security = group == CustomExtension.APP_SIGNATURE.group && showSecurity
                val network = group == CustomExtension.NETWORK.group && showNetwork
                if (entries.isEmpty() && !security && !network) continue
                item(key = "group:$group:title") {
                    HSectionTitle(group) {
                        val on = entries.count { it in p.enabledExtensions }
                        if (on > 0) HTag("已选 $on", Tone.ACCENT)
                    }
                }
                item(key = "group:$group") {
                    HCard {
                        entries.forEach { item ->
                            key(item.name) {
                                val selected = item in p.enabledExtensions
                                HSwitchItem(item.title, selected, enabled = editable, summary = item.description) {
                                    c.setCustomExtension(item, it)
                                }
                                extensionEditor(item)?.let { section ->
                                    HArrowItem(extensionEditorTitle(section), "配置后单独开启此功能", enabled = editable,
                                        onClick = { openEditor(section) })
                                }
                                val labels = ExtensionAlgorithms.choices(item)
                                if (selected && labels.isNotEmpty()) {
                                    val chosen = p.extensionAlgorithms[item] ?: labels.toSet()
                                    val expanded = openFilter == item.name
                                    HArrowItem(if (expanded) "收起算法筛选" else "筛选${item.title}算法",
                                        value = if (chosen.size == labels.size) "全部" else "${chosen.size} / ${labels.size}",
                                        onClick = { openFilter = if (expanded) null else item.name })
                                    if (expanded) {
                                        labels.forEach { label ->
                                            val checked = label in chosen
                                            HCheckItem(label, checked, enabled = editable && (!checked || chosen.size > 1)) { on ->
                                                c.setExtensionAlgorithms(item, if (on) chosen + label else chosen - label)
                                            }
                                        }
                                        if (chosen.size != labels.size) HCardBody(Modifier.padding(top = 0.dp)) {
                                            HButton("恢复全部分类", enabled = editable, style = HButtonStyle.SECONDARY) {
                                                c.setExtensionAlgorithms(item, labels.toSet())
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (security) PackageDetails(packageName, "应用签名与调试状态", HIcons.Shield, ::securityDetails)
                        if (network) PackageDetails(packageName, "网络权限声明", HIcons.Link, ::networkDetails)
                    }
                }
            }
            if (showPatch) {
                item(key = "patch:title") { HSectionTitle("热修复") }
                item(key = "patch") { PatchInspectionCard(packageName, inspector, patchEntries) }
            }
            if (visible.values.all { it.isEmpty() } && !showPatch && !showSecurity && !showNetwork) item(key = "none") {
                HEmptyState("没有匹配的扩展或检查工具")
            }
        }
        val section = rememberLatest(editor)
        if (section != null) key(section, editorSession) {
            ExtensionEditorSheet(c, p, section, show = editor != null) { editor = null }
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * Installed package details (read on demand)
 * ---------------------------------------------------------------------------------------- */

@Composable
private fun PackageDetails(
    packageName: String, title: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    read: (Context, String) -> String,
) {
    val context = LocalContext.current.applicationContext
    var expanded by rememberSaveable(packageName, title) { mutableStateOf(false) }
    HArrowItem(title, if (expanded) "收起" else "查看已安装版本", icon, onClick = { expanded = !expanded })
    if (expanded) {
        val detail by produceState<String?>(null, packageName) {
            value = try {
                withContext(Dispatchers.IO) { read(context, packageName) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PackageManager.NameNotFoundException) {
                "应用已卸载或在当前用户中不可见"
            } catch (error: Exception) {
                "读取失败：" + (error.localizedMessage ?: error.javaClass.simpleName)
            }
        }
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            SelectionContainer { HText(detail ?: "正在读取…", size = 13, muted = true) }
        }
    }
}

private fun securityDetails(context: Context, packageName: String): String {
    val info = HostFingerprint.packageInfo(context, packageName)
    val app = requireNotNull(info.applicationInfo) { "缺少应用信息" }
    val signers = info.signingInfo?.apkContentsSigners.orEmpty().map {
        SnapshotCodec.sha256(it.toByteArray())
    }.distinct().sorted()
    return buildString {
        appendLine("版本　" + info.versionName.orEmpty() + " (" + info.longVersionCode + ")")
        appendLine("应用调试标志　" + if (app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) "开启" else "关闭")
        append("当前签名证书 SHA-256")
        if (signers.isEmpty()) append("　不可用")
        for (digest in signers) append('\n').append(digest)
    }
}

@Suppress("DEPRECATION")
private fun networkDetails(context: Context, packageName: String): String {
    val info = context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
    val requested = info.requestedPermissions.orEmpty()
    return listOf(
        "访问互联网" to Manifest.permission.INTERNET,
        "读取网络状态" to Manifest.permission.ACCESS_NETWORK_STATE,
        "读取 Wi-Fi 状态" to Manifest.permission.ACCESS_WIFI_STATE,
        "更改网络状态" to Manifest.permission.CHANGE_NETWORK_STATE,
    ).joinToString("\n") { (title, permission) -> title + "　" + if (permission in requested) "已声明" else "未声明" }
}

/* ------------------------------------------------------------------------------------------
 * Local patch inspection
 * ---------------------------------------------------------------------------------------- */

private object LocalPatchDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
private fun PatchInspectionCard(pkg: String, inspector: PatchInspectionModel, viewEntries: () -> Unit) {
    val context = LocalContext.current
    var pickerPackage by rememberSaveable(pkg) { mutableStateOf<String?>(null) }
    var pickerError by rememberSaveable(pkg) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(LocalPatchDocument) { uri ->
        val owner = pickerPackage
        pickerPackage = null
        if (uri != null && owner != null) inspector.inspect(owner, uri)
    }
    val result = inspector.result(pkg)
    HCard {
        HInfoItem("本地补丁检查", "选择 APK、ZIP 或 DEX，查看文件指纹与 DEX 清单。此检查不执行或注入补丁。", HIcons.File) {
            if (result == PatchInspection.Reading) HSpinner()
        }
        HCardBody(Modifier.padding(top = 0.dp)) {
            if (result == PatchInspection.Reading) {
                HText("正在读取文件并计算 SHA-256…", size = 13, muted = true)
                HButton("取消检查", style = HButtonStyle.SECONDARY) { inspector.cancel(pkg) }
            } else {
                HButton("选择本地文件", enabled = pickerPackage == null, style = HButtonStyle.SECONDARY) {
                    pickerError = null
                    pickerPackage = pkg
                    try {
                        picker.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        pickerPackage = null; pickerError = "此设备没有可用的系统文件选择器"
                    } catch (_: SecurityException) {
                        pickerPackage = null; pickerError = "系统拒绝打开文件选择器"
                    }
                }
            }
            pickerError?.let { HText(it, size = 13, color = HStyle.colors.danger) }
            when (result) {
                is PatchInspection.Complete -> {
                    val report = result.report
                    HTag("DEX 校验通过", Tone.SUCCESS)
                    HText("${report.format} · ${report.entries.size} 个 DEX · ${Formatter.formatFileSize(context, result.dexBytes)}",
                        size = 13, weight = FontWeight.Medium)
                    SelectionContainer { HText("文件 SHA-256\n${report.sha256}", size = 12, muted = true) }
                }
                is PatchInspection.Failed -> HText(result.reason, size = 13, color = HStyle.colors.danger)
                PatchInspection.Cancelled -> HText("已取消检查", size = 13, muted = true)
                PatchInspection.Reading, null -> Unit
            }
        }
        if (result is PatchInspection.Complete) {
            var expanded by rememberSaveable(pkg, result.report.sha256) { mutableStateOf<String?>(null) }
            result.report.entries.take(6).forEach { entry ->
                PatchEntry(entry, expanded == entry.name) { expanded = if (expanded == entry.name) null else entry.name }
            }
            if (result.report.entries.size > 6) HArrowItem("显示全部 ${result.report.entries.size} 项", onClick = viewEntries)
        }
    }
}

@Composable
private fun PatchEntry(entry: PatchDexEntry, expanded: Boolean, toggle: () -> Unit) {
    val size = Formatter.formatFileSize(LocalContext.current, entry.size)
    HArrowItem(entry.name, "DEX ${entry.version} · $size", HIcons.Chip,
        value = if (expanded) "收起" else "SHA-256", onClick = toggle)
    if (expanded) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
        SelectionContainer { HText(entry.sha256, size = 12, muted = true) }
    }
}

@Composable
internal fun PatchEntriesScreen(result: PatchInspection.Complete?, onBack: () -> Unit) {
    HPage("DEX 清单", subtitle = result?.report?.let { "${it.entries.size} 个 DEX" }, onBack = onBack) {
        if (result == null) {
            item { HEmptyState("检查结果已失效，请返回后重新选择文件", HIcons.File) }
            return@HPage
        }
        val report = result.report
        item(key = "entries") {
            var expanded by rememberSaveable(report.sha256) { mutableStateOf<String?>(null) }
            HCard {
                report.entries.forEach { entry ->
                    key(entry.name) {
                        PatchEntry(entry, expanded == entry.name) { expanded = if (expanded == entry.name) null else entry.name }
                    }
                }
            }
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * Extension editor sheet
 * ---------------------------------------------------------------------------------------- */

internal fun extensionEditor(feature: CustomExtension): String? = when (feature) {
    CustomExtension.BLOCK_POPUP -> "popup"
    CustomExtension.BLOCK_CLIPBOARD_WRITE -> "clipboard"
    CustomExtension.FILE_STREAMS, CustomExtension.FILE_OPERATIONS -> "files"
    CustomExtension.JSON -> "json"
    CustomExtension.SPOOF_SIGNATURE -> "signatures"
    CustomExtension.HOT_FIX -> "patches"
    else -> null
}

internal fun extensionEditorTitle(section: String) = when (section) {
    "popup" -> "弹窗匹配规则"
    "clipboard" -> "剪贴板过滤规则"
    "files" -> "文件监听设置"
    "json" -> "JSON 记录范围"
    "signatures" -> "签名替换配置"
    "patches" -> "DEX 补丁配置"
    else -> "扩展记录设置"
}

/** One sheet identity per section, saveable drafts, explicit validation and durable-save acknowledgement. */
@Composable
private fun ExtensionEditorSheet(c: ManagerController, p: AppProfile, section: String, show: Boolean, dismiss: () -> Unit) {
    val initial = p.extensionSettings
    val record = initial.records
    val pkg = p.packageName
    var records by rememberSaveable(pkg, section) { mutableStateOf(record.enabled) }
    var values by rememberSaveable(pkg, section) { mutableStateOf(record.captureValues) }
    var stack by rememberSaveable(pkg, section) { mutableStateOf(record.stack) }
    var hex by rememberSaveable(pkg, section) { mutableStateOf(record.hex) }
    var base64 by rememberSaveable(pkg, section) { mutableStateOf(record.base64) }
    var regex by rememberSaveable(pkg, section) { mutableStateOf(initial.clipboardRegex) }
    var recordKb by rememberSaveable(pkg, section) { mutableStateOf(record.maxRecordKb.toString()) }
    var cacheMb by rememberSaveable(pkg, section) { mutableStateOf(record.maxCacheMb.toString()) }
    var events by rememberSaveable(pkg, section) { mutableStateOf(record.eventsPerSecond.toString()) }
    var jsonObjects by rememberSaveable(pkg, section) { mutableStateOf(initial.content.jsonObjects) }
    var jsonArrays by rememberSaveable(pkg, section) { mutableStateOf(initial.content.jsonArrays) }
    var fileCreate by rememberSaveable(pkg, section) { mutableStateOf(initial.content.fileCreate) }
    var fileDelete by rememberSaveable(pkg, section) { mutableStateOf(initial.content.fileDelete) }
    var fileInput by rememberSaveable(pkg, section) { mutableStateOf(initial.content.fileInput) }
    var fileOutput by rememberSaveable(pkg, section) { mutableStateOf(initial.content.fileOutput) }
    var fileAssets by rememberSaveable(pkg, section) { mutableStateOf(initial.content.fileAssets) }
    var preview by rememberSaveable(pkg, section) { mutableStateOf(initial.filePreviewBytes.toString()) }
    var first by rememberSaveable(pkg, section) { mutableStateOf(when (section) {
        "popup" -> initial.popupKeywords.joinToString("\n")
        "clipboard" -> initial.clipboardKeywords.joinToString("\n")
        "signatures" -> initial.signatures.joinToString("\n") { "${it.packageName}=${it.hex}" }
        "patches" -> initial.patches.joinToString("\n") { "${it.path}|${it.sha256}" }
        else -> ""
    }) }
    var second by rememberSaveable(pkg, section) { mutableStateOf(initial.popupIds.joinToString("\n")) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            c.importExtensionPatch(pkg, uri, first.lineSequence().map { it.substringBeforeLast('|').trim() }.toList()) { patch, error ->
                importing = false
                if (patch != null) {
                    val line = "${patch.path}|${patch.sha256}"
                    first = (first.lineSequence().filter(String::isNotBlank).toList() + line).distinct().joinToString("\n")
                    saveError = null
                } else saveError = error ?: "DEX 导入失败"
            }
        }
    }
    val editable = !saving && !importing && c.canEdit(pkg)
    val candidate = runCatching {
        fun lines(text: String) = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        fun number(text: String) = requireNotNull(text.toIntOrNull()) { "请填写有效整数" }
        when (section) {
            "popup" -> initial.copy(popupKeywords = lines(first), popupIds = lines(second))
            "clipboard" -> initial.copy(clipboardKeywords = lines(first), clipboardRegex = regex)
            "files" -> initial.copy(filePreviewBytes = number(preview), content = initial.content.copy(
                fileCreate = fileCreate, fileDelete = fileDelete, fileInput = fileInput, fileOutput = fileOutput, fileAssets = fileAssets))
            "json" -> initial.copy(content = initial.content.copy(jsonObjects = jsonObjects, jsonArrays = jsonArrays))
            "signatures" -> initial.copy(signatures = lines(first).map { line ->
                require('=' in line) { "每行格式：包名=完整证书十六进制" }
                ExtensionSignature(line.substringBefore('=').trim(), line.substringAfter('=').trim())
            })
            "patches" -> initial.copy(patches = lines(first).map { line ->
                require('|' in line) { "每行格式：目标可读绝对路径|SHA-256" }
                ExtensionPatch(line.substringBeforeLast('|').trim(), line.substringAfterLast('|').trim().lowercase())
            })
            else -> initial.copy(records = ExtensionRecordSettings(records, values, stack, hex, base64,
                number(recordKb), number(cacheMb), number(events)))
        }.also { it.validate() }
    }
    val close = { if (!saving && !importing) dismiss() }
    HSheet(show, extensionEditorTitle(section), close, dismissible = !saving && !importing) {
        when (section) {
            "popup" -> {
                HText("任一关键词或资源 ID 命中即拦截。空规则不会拦截；Dialog 在内容创建后检查，可能短暂显示。", size = 13, muted = true)
                HTextField("文字关键词（每行一条）", first, multiline = true, limit = 16448, enabled = editable) { first = it; saveError = null }
                HTextField("资源 ID（每行一条）", second, multiline = true, limit = 16448, enabled = editable,
                    help = "支持 package:id/name、name、十进制 ID、0x 十六进制 ID") { second = it; saveError = null }
            }
            "clipboard" -> {
                HText("空列表阻止所有写入和清空；非空列表按内容匹配。读取限制有独立开关。", size = 13, muted = true)
                HCard(color = HStyle.colors.inset) {
                    HSwitchItem("使用正则表达式", regex, enabled = editable,
                        summary = "采用线性时间 RE2，支持常用正则，不支持回溯引用与环视") { regex = it; saveError = null }
                }
                HTextField("匹配规则（每行一条）", first, multiline = true, limit = 16448, enabled = editable) { first = it; saveError = null }
            }
            "json" -> {
                HCard(color = HStyle.colors.inset) {
                    HSwitchItem("记录 JSONObject", jsonObjects, enabled = editable) { jsonObjects = it }
                    HSwitchItem("记录 JSONArray", jsonArrays, enabled = editable) { jsonArrays = it }
                }
                HText("解析器统计包含公共 JSONTokener 入口；详细结果按对象 / 数组筛选。", size = 13, muted = true)
            }
            "files" -> {
                HCard(color = HStyle.colors.inset) {
                    HSwitchItem("文件创建", fileCreate, enabled = editable) { fileCreate = it }
                    HSwitchItem("文件删除与重命名", fileDelete, enabled = editable) { fileDelete = it }
                    HSwitchItem("文件流读取", fileInput, enabled = editable) { fileInput = it }
                    HSwitchItem("文件流写入", fileOutput, enabled = editable) { fileOutput = it }
                    HSwitchItem("资源文件访问", fileAssets, enabled = editable) { fileAssets = it }
                }
                HTextField("每次文件读写预览字节数", preview, numeric = true, limit = 5, enabled = editable,
                    help = "0–65536；0 不读取内容。还需在记录设置中开启详细内容记录。") { preview = it; saveError = null }
            }
            "signatures" -> {
                HText("只影响目标进程中的 Java 查询，不改变系统安装校验。必须填写证书原始字节，不能填 SHA-256 / MD5 指纹。",
                    size = 13, color = HStyle.colors.warning)
                HButton(if (importing) "正在读取证书…" else "读取当前已安装应用的证书", enabled = editable, style = HButtonStyle.SECONDARY) {
                    importing = true
                    c.readExtensionSignature(pkg) { certificate, error ->
                        importing = false
                        if (certificate != null) {
                            first = (first.lineSequence().filter { it.isNotBlank() && !it.startsWith("$pkg=") }.toList() +
                                "$pkg=$certificate").joinToString("\n")
                            saveError = null
                        } else saveError = error ?: "读取证书失败"
                    }
                }
                HTextField("每行：包名=完整证书十六进制", first, multiline = true, limit = 100000, enabled = editable) {
                    first = it; saveError = null
                }
            }
            "patches" -> {
                HText("这是代码执行功能：只加载你信任的 DEX。可直接选择 DEX 导入，由受限的只读通道传给目标应用；也可手填目标可读路径。",
                    size = 13, color = HStyle.colors.warning)
                HText("按列表顺序前置；每个文件最多 16 MiB，总计 64 MiB，必须校验 SHA-256。已加载的类不会替换，关闭后需重启。",
                    size = 12, muted = true)
                HButton(if (importing) "正在校验并导入…" else "选择并导入 DEX", enabled = editable, style = HButtonStyle.SECONDARY) {
                    picker.launch(arrayOf("application/octet-stream", "application/vnd.android.dex", "*/*"))
                }
                HTextField("每行：路径|SHA-256", first, multiline = true, limit = 18000, enabled = editable,
                    help = "/data/user/0/目标包名/files/patch.dex|64位sha256") { first = it; saveError = null }
            }
            else -> {
                HCard(color = HStyle.colors.inset) {
                    HSwitchItem("保存扩展记录", records, enabled = editable, summary = "关闭统计和详细记录；不影响行为控制开关") { records = it }
                    HSwitchItem("记录详细内容", values, enabled = editable && records,
                        summary = "可能包含密钥、明文、URL、剪贴板等敏感数据；只对所选扩展记录，不输出到 Logcat") { values = it }
                    HSwitchItem("附带调用栈", stack, enabled = editable && records && values) { stack = it }
                    HSwitchItem("字节数组附带 HEX", hex, enabled = editable && records && values) { hex = it }
                    HSwitchItem("字节数组附带 Base64", base64, enabled = editable && records && values) { base64 = it }
                }
                HCard(color = HStyle.colors.inset) {
                    HSwitchItem("单条记录不设限", recordKb == "0", enabled = editable && records,
                        summary = "单条记录仍受一次日志传输的上限约束") { recordKb = if (it) "0" else "16"; saveError = null }
                    HSwitchItem("应用缓存不设限", cacheMb == "0", enabled = editable && records,
                        summary = "磁盘留存达到 1 GiB 后轮转") { cacheMb = if (it) "0" else "64"; saveError = null }
                    HSwitchItem("每秒记录数不设限", events == "0", enabled = editable && records && values,
                        summary = "仅受日志传输与缓冲上限约束") { events = if (it) "0" else "10"; saveError = null }
                }
                if (recordKb != "0") HTextField("单条记录上限（KiB）", recordKb, numeric = true, limit = 3, enabled = editable && records,
                    help = "1–256；超出部分截断") { recordKb = it; saveError = null }
                if (cacheMb != "0") HTextField("此应用记录缓存（MiB）", cacheMb, numeric = true, limit = 3, enabled = editable && records,
                    help = "1–128；满后轮转") { cacheMb = it; saveError = null }
                if (events != "0") HTextField("每秒最多详细记录数", events, numeric = true, limit = 2,
                    enabled = editable && records && values, help = "1–30；超出显示省略数量，不阻塞宿主") { events = it; saveError = null }
            }
        }
        (saveError ?: candidate.exceptionOrNull()?.message)?.let { HText(it, size = 13, color = HStyle.colors.danger) }
        HButtonRow("取消", close, if (saving) "保存中…" else "保存", {
            saving = true
            val accepted = c.saveExtensionSettings(candidate.getOrThrow()) { success ->
                saving = false
                if (success) dismiss() else saveError = "保存失败，草稿已保留，请重试"
            }
            if (!accepted) { saving = false; saveError = c.notice.takeIf(String::isNotBlank) ?: "当前无法保存，请重试" }
        }, primaryEnabled = editable && candidate.isSuccess, secondaryEnabled = !saving && !importing)
    }
}
