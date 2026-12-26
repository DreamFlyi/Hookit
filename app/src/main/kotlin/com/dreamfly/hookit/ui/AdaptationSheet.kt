package com.dreamfly.hookit.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.*

private fun phaseLabel(phase: ScanPhase) = when (phase) {
    ScanPhase.READY -> "准备就绪"
    ScanPhase.WAITING_HOST -> "等待宿主"
    ScanPhase.PREPARING -> "准备中"
    ScanPhase.PUBLISHING_REQUEST -> "正在提交"
    ScanPhase.DUMPING -> "提取中"
    ScanPhase.SCANNING -> "扫描中"
    ScanPhase.COMPLETE -> "已完成"
    ScanPhase.FAILED -> "未完成"
}

/**
 * Adaptation / Dex Extract task as a HyperOS bottom sheet. It cannot be swiped away while the
 * task runs; cancelling is an explicit action.
 */
@Composable
internal fun AdaptationSheet(c: ManagerController, launch: (String) -> Unit) {
    // Automatic prompts and their progress belong exclusively to the target Activity.
    val live = c.adaptation?.takeUnless { it.hostWindow }
    val state = rememberLatest(live) ?: return
    val complete = state.phase == ScanPhase.COMPLETE
    val failed = state.phase == ScanPhase.FAILED
    val tone = when { failed -> Tone.DANGER; complete -> Tone.SUCCESS; else -> Tone.ACCENT }
    val label = c.app(state.packageName)?.label ?: state.packageName
    HSheet(live != null, if (state.dumpOnly) "Dex Extract" else "规则适配", c::dismissAdaptation, dismissible = !state.running) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AppIcon(state.packageName, label, c.app(state.packageName)?.versionCode ?: 0, 48.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                HText(label, size = 17, weight = FontWeight.SemiBold, maxLines = 1)
                HText(state.reason, size = 13, muted = true, maxLines = 2)
            }
            if (state.running) HSpinner(size = 24.dp) else HTag(phaseLabel(state.phase), tone)
        }
        HCard(color = toneContainer(tone)) {
            HCardBody(spacing = 8.dp) {
                if (state.running) HText(phaseLabel(state.phase), weight = FontWeight.Medium, color = toneColor(tone))
                HText(state.detail.ifBlank { "选择适配方式后开始，完成后重新启动目标应用。" }, size = 14,
                    color = if (failed) HStyle.colors.danger else HStyle.colors.ink)
                state.hostLaunchError?.let { HText(it, size = 13, color = HStyle.colors.danger) }
                if (state.running || state.total > 0) {
                    HProgressBar(if (state.total > 0) state.progress.toFloat() / state.total else null)
                }
                val stats = buildList {
                    if (state.total > 0) add("${state.progress.coerceIn(0, state.total)} / ${state.total}")
                    if (state.mode != ScanMode.APK && (state.running || state.dexFiles > 0))
                        add("已接收 ${state.dexFiles} 个 DEX · ${"%.1f".format(state.dexBytes / 1048576.0)} MiB")
                    if (c.batchTotal > 0) add("预设总进度 ${c.batchCompleted} / ${c.batchTotal}")
                }
                if (stats.isNotEmpty()) HText(stats.joinToString("\n"), size = 12, muted = true)
            }
        }
        if (!state.running && !complete) {
            val advanced = state.mode != ScanMode.APK
            if (!state.dumpOnly) HFilterTabs(listOf("APK 扫描", "运行时 DEX"), if (advanced) 1 else 0) {
                c.setScanMode(if (it == 0) ScanMode.APK else ScanMode.DUMP)
            }
            HText(if (!advanced) "扫描已安装 APK 与拆分包。"
                else "一次提取当前已加载的 DEX 后扫描。新加载的内容需要重新提取。",
                Modifier.padding(horizontal = 4.dp), size = 13, muted = true)
            if (advanced) HCard(color = HStyle.colors.inset) {
                if (!state.dumpOnly) HSwitchItem(ACTIVE_INVOCATION_LABEL, state.invokeDump,
                    summary = ACTIVE_INVOCATION_DESCRIPTION, onChange = c::setInvokeDump)
                RootStatusRows(c)
                DumpExportRows(c, alwaysExport = state.dumpOnly)
            }
        }
        state.dumpWarning?.takeIf { it.isNotBlank() && !state.detail.contains(it) }?.let {
            HText("提取说明：$it", Modifier.padding(horizontal = 4.dp), size = 12, muted = true)
        }
        state.exportLocation?.let { HText("DEX 已导出：$it", Modifier.padding(horizontal = 4.dp), size = 12, muted = true) }
        when {
            state.running -> {
                if (state.phase == ScanPhase.WAITING_HOST) HButton("打开目标应用") { launch(state.packageName) }
                HButton(if (c.batchTotal > 0) "取消剩余适配" else "取消任务", style = HButtonStyle.DANGER,
                    onClick = c::cancelAdaptation)
            }
            complete -> {
                if (!state.dumpOnly) HText("适配结果已保存，请完全结束并重新启动目标应用。", Modifier.padding(horizontal = 4.dp),
                    size = 13, muted = true)
                HButton("完成", onClick = c::dismissAdaptation)
            }
            else -> HButtonRow(
                if (state.phase == ScanPhase.READY) "稍后" else "关闭", c::dismissAdaptation,
                when {
                    state.dumpOnly -> "开始提取"
                    c.batchTotal > 0 -> "重新适配当前应用"
                    failed -> "再次适配"
                    else -> "开始适配"
                }, c::beginAdaptation,
                primaryEnabled = c.canEdit(state.packageName) &&
                    (state.mode == ScanMode.APK || (!c.requestingRoot && !c.changingDumpExportDirectory)),
            )
        }
    }
}
