package com.dreamfly.hookit.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.BuildConfig
import com.dreamfly.hookit.R
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ConfigBackupCodec
import com.dreamfly.hookit.control.StagedConfigBackup
import com.dreamfly.hookit.control.ManagerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/* ------------------------------------------------------------------------------------------
 * 设置 tab
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun SettingsScreen(
    c: ManagerController, theme: () -> Unit, stealth: () -> Unit, dex: () -> Unit, logs: () -> Unit,
    configuration: () -> Unit, about: () -> Unit,
) {
    val stealthCount = c.globalStealth.features.size
    HPage("设置") {
        item(key = "look:title") { HSectionTitle("个性化") }
        item(key = "look") {
            HCard {
                HArrowItem("外观", "", HIcons.Theme, onClick = theme)
            }
        }
        item(key = "tools:title") { HSectionTitle("工具") }
        item(key = "tools") {
            HCard {
                HArrowItem("隐蔽性", "", HIcons.Shield,
                    value = if (stealthCount > 0) "已开启 $stealthCount 项" else "未开启", onClick = stealth)
                HArrowItem("DEX 提取", "", HIcons.Chip, onClick = dex)
                HArrowItem("日志", "", HIcons.History, onClick = logs)
            }
        }
        item(key = "backup:title") { HSectionTitle("数据") }
        item(key = "backup") {
            HCard {
                HArrowItem("配置", "", HIcons.Import, onClick = configuration)
            }
        }
        item(key = "about:title") { HSectionTitle("关于") }
        item(key = "about") {
            HCard {
                HArrowItem("关于", "", HIcons.Info,
                    value = BuildConfig.VERSION_NAME, onClick = about)
            }
        }
    }
}

@Composable
internal fun ConfigurationScreen(c: ManagerController, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<StagedConfigBackup?>(null) }
    val canBackup = c.canBackupConfiguration && !busy
    val canRestore = c.canRestoreConfiguration && !busy

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            operation = "正在备份"
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入备份文件")
                    output.use(c::writeConfigurationBackup)
                }
            }
            busy = false
            operation = null
            result.fold({ c.showNotice("配置备份已保存") }, {
                c.showNotice("备份失败：${it.message ?: it.javaClass.simpleName}")
            })
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            operation = "正在检查"
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: error("无法读取备份文件")
                    input.use { ConfigBackupCodec.stage(it, context.cacheDir) }
                }
            }
            busy = false
            operation = null
            result.onSuccess { staged ->
                pending?.dispose()
                pending = staged
            }.onFailure { c.showNotice("备份无效：${it.message ?: it.javaClass.simpleName}") }
        }
    }
    DisposableEffect(pending) {
        onDispose { pending?.dispose() }
    }

    HPage("配置", onBack = onBack) {
        item(key = "backup") {
            HCard {
                HArrowItem(
                    "备份配置", "保存全局设置", HIcons.Export,
                    value = operation?.takeIf { it == "正在备份" }, enabled = canBackup,
                    onClick = {
                        export.launch("Hookit-config-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.zip")
                    },
                )
                HArrowItem(
                    "还原配置", "本次还原不可恢复", HIcons.Import,
                    value = operation?.takeIf { it == "正在检查" || it == "正在还原" },
                    enabled = canRestore,
                    onClick = { restore.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                )
            }
        }
    }

    val archive = pending
    HDialog(
        show = archive != null,
        title = "确认还原配置",
        summary = "将替换当前的应用规则、全局隐蔽性设置和界面偏好。日志与设备专属导出目录会保留。",
        onDismiss = { if (!busy) pending = null },
    ) {
        if (archive != null) {
            HKeyValue("应用规则", "${archive.document.profileCount} 个应用")
            HKeyValue("已导入补丁", "${archive.document.patches.size} 个 DEX 文件")
            if (archive.document.externalPatchCount > 0) {
                HText(
                    "备份中有 ${archive.document.externalPatchCount} 条外部路径补丁引用，文件本身未包含。",
                    size = 13, color = HStyle.colors.warning,
                )
            }
            HButtonRow(
                secondary = "取消", onSecondary = { if (!busy) pending = null },
                primary = if (busy) "正在还原…" else "覆盖并还原",
                primaryEnabled = !busy, secondaryEnabled = !busy, danger = true,
                onPrimary = {
                    if (!busy) {
                        busy = true
                        operation = "正在还原"
                        c.restoreConfigurationBackup(archive) { completed ->
                            busy = false
                            operation = null
                            if (completed) pending = null
                        }
                    }
                },
            )
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * 外观与主题
 * ---------------------------------------------------------------------------------------- */

private val accentPresets = listOf(
    AccentColor.DEFAULT to R.string.accent_blue, 0x007F70 to R.string.accent_teal,
    0x5C8435 to R.string.accent_green, 0x7856B6 to R.string.accent_violet,
    0xC23E71 to R.string.accent_rose, 0xC66C20 to R.string.accent_amber,
)
private val channels = listOf(R.string.accent_r to 16, R.string.accent_g to 8, R.string.accent_b to 0)

@Composable
internal fun ThemeScreen(c: ManagerController, accents: AccentPreference, onBack: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var session by rememberSaveable { mutableIntStateOf(0) }
    HPage("外观与主题", onBack = onBack) {
        item(key = "mode:title") { HSectionTitle("颜色") }
        item(key = "mode") {
            HCard {
                HDropdownItem("深浅模式", Appearance.entries.map { it.title }, c.appearance.ordinal,
                    summary = "默认跟随系统") { c.changeAppearance(Appearance.entries[it]) }
                val name = stringResource(accentPresets.find { it.first == accents.rgb }?.second ?: R.string.accent_custom)
                HArrowItem(stringResource(R.string.accent_title), name, HIcons.Theme,
                    value = AccentColor.format(accents.rgb), enabled = accents.ready,
                    onClick = { session++; editing = true })
                AccentQuickRow(accents)
            }
        }
        item(key = "motion:title") { HSectionTitle("界面与动画") }
        item(key = "motion") {
            HCard {
                HSwitchItem("悬浮底栏", c.floatingBar, summary = "底栏悬浮于页面之上", onChange = c::changeFloatingBar)
                HSwitchItem("液态玻璃", c.liquidGlass, enabled = c.floatingBar && !c.reduceMotion && Build.VERSION.SDK_INT >= 33,
                    summary = "Android 13 及以上可用；减少动态效果时使用静态样式", onChange = c::changeLiquidGlass)
                HSwitchItem("跟手返回动画", c.predictiveBack, enabled = !c.reduceMotion,
                    summary = "滑动返回时，页面随手势缩放移动", onChange = c::changePredictiveBack)
                HSwitchItem("减少动态效果", c.reduceMotion, summary = "关闭页面过渡与回弹，底栏使用静态样式") {
                    c.setReducedMotion(it)
                }
            }
        }
    }
    if (accents.ready) key(session) {
        AccentSheet(editing, accents.rgb, onDismiss = { editing = false }) { value ->
            accents.select(value); editing = false
        }
    }
}

/** One-tap preset accent swatches. */
@Composable
private fun AccentQuickRow(accents: AccentPreference) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.SpaceBetween) {
        accentPresets.forEach { (rgb, label) ->
            val title = stringResource(label)
            Swatch(rgb, accents.rgb == rgb, 36.dp, Modifier.selectable(accents.rgb == rgb, enabled = accents.ready,
                role = Role.RadioButton) { accents.select(rgb) }.semantics { contentDescription = title })
        }
    }
}

@Composable
private fun Swatch(rgb: Int, selected: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val palette = HStyle.colors
    Box(modifier.size(size).border(if (selected) 2.dp else 0.dp, if (selected) palette.ink else palette.line, CircleShape)
        .padding(if (selected) 4.dp else 0.dp).background(AccentColor.swatch(rgb), CircleShape),
        contentAlignment = Alignment.Center) {
        if (selected) Icon(HIcons.Check, null, Modifier.size(size * .42f), tint = AccentColor.swatch(AccentColor.onColor(rgb)))
    }
}

@Composable
private fun AccentSheet(show: Boolean, saved: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(AccentColor.format(saved)) }
    var preview by rememberSaveable { mutableIntStateOf(saved) }
    val parsed = AccentColor.parse(draft)
    fun choose(rgb: Int) { preview = rgb; draft = AccentColor.format(rgb) }
    HSheet(show, stringResource(R.string.accent_title), onDismiss) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
            accentPresets.forEach { (rgb, label) ->
                val title = stringResource(label)
                Column(Modifier.selectable(parsed == rgb, role = Role.RadioButton) { choose(rgb) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Swatch(rgb, parsed == rgb, 40.dp)
                    HText(title, size = 12, muted = parsed != rgb)
                }
            }
        }
        HCard(color = HStyle.colors.inset) {
            HCardBody {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Swatch(preview, false, 32.dp)
                    HText(stringResource(R.string.accent_mix), weight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    HText(AccentColor.format(preview), size = 13, muted = true)
                }
                channels.forEach { (id, shift) ->
                    val label = stringResource(id)
                    val channel = (preview shr shift) and 255
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        HText(label, size = 14)
                        HColorChannel(label, channel, Modifier.weight(1f)) { next ->
                            choose((preview and (255 shl shift).inv()) or (next shl shift))
                        }
                        HText(channel.toString(), Modifier.widthIn(min = 30.dp), size = 13, muted = true)
                    }
                }
            }
        }
        HTextField(stringResource(R.string.accent_hex), draft,
            error = if (parsed == null) stringResource(R.string.accent_error) else null,
            help = stringResource(R.string.accent_help), limit = 24) {
            draft = it
            AccentColor.parse(it)?.let { rgb -> preview = rgb }
        }
        HButtonRow(stringResource(R.string.accent_reset), { onApply(AccentColor.DEFAULT) },
            stringResource(R.string.accent_apply), { parsed?.let(onApply) }, primaryEnabled = parsed != null)
    }
}

/* ------------------------------------------------------------------------------------------
 * 关于
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun AboutScreen(onBack: () -> Unit, components: () -> Unit, licenses: () -> Unit) {
    HPage("关于", onBack = onBack) {
        item(key = "brand") {
            HCard {
                Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrandMark(Modifier.size(84.dp))
                    Spacer(Modifier.height(4.dp))
                    HText("Hookit", size = 28, weight = FontWeight.Bold)
                    HText("Realize What You Want", size = 14, muted = true)
                    HTag("${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}", Tone.ACCENT)
                }
            }
        }
        item(key = "links") {
            HCard {
                HArrowItem("开源组件", "相关开源项目", HIcons.Community, onClick = components)
                HArrowItem("开源许可", "GPLv3", HIcons.Notes, onClick = licenses)
            }
        }
    }
}

@Composable
internal fun ComponentsScreen(onBack: () -> Unit) {
    val uri = LocalUriHandler.current
    val items = listOf(
        Triple("DexKit", "2.2.0 · Dex 定位", "https://github.com/LuckyPray/DexKit"),
        Triple("YukiHook", "${BuildConfig.YUKI_VERSION} · Hook Runtime", "https://github.com/HighCapable/YukiHook"),
        Triple("Miuix", "${BuildConfig.MIUIX_VERSION} · HyperOS UI", "https://github.com/compose-miuix-ui/miuix"),
    )
    HPage("开源组件", onBack = onBack) {
        item(key = "list") {
            HCard {
                items.forEach { (name, description, url) ->
                    HArrowItem(name, description, HIcons.Link, onClick = { runCatching { uri.openUri(url) } })
                }
            }
        }
    }
}
