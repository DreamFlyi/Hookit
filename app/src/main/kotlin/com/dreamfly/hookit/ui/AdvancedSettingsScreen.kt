package com.dreamfly.hookit.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController

internal const val ACTIVE_INVOCATION_LABEL = "主动调用"
internal const val ACTIVE_INVOCATION_DESCRIPTION = "可能显著增加 Dump 时间并引起目标应用崩溃"

/** Per-app runtime options. Drafts survive rotation; nothing is written until 保存. */
@Composable
internal fun AdvancedSettingsScreen(c: ManagerController, pkg: String?, onBack: () -> Unit, done: () -> Unit) {
    ProfileGate(c, pkg, "高级设置", onBack) { p ->
        var subprocesses by rememberSaveable(p.packageName) { mutableStateOf(p.subprocesses) }
        var delay by rememberSaveable(p.packageName) { mutableStateOf(p.delayMs.toString()) }
        var retries by rememberSaveable(p.packageName) { mutableStateOf(p.retryCount.toString()) }
        var diagnostics by rememberSaveable(p.packageName) { mutableStateOf(p.diagnostics) }
        var heapScan by rememberSaveable(p.packageName) { mutableStateOf(p.dump.heapScan) }
        var objectScan by rememberSaveable(p.packageName) { mutableStateOf(p.dump.objectScan) }
        var forceRefill by rememberSaveable(p.packageName) { mutableStateOf(p.dump.forceRefill) }
        var saving by remember { mutableStateOf(false) }
        val editable = c.canEdit(p.packageName)
        val delayValue = delay.toIntOrNull()
        val retryValue = retries.toIntOrNull()
        val hasPresetRules = p.rules.any { it.presetId != null }
        val valid = !saving && editable && delayValue != null && delayValue in 0..30000 &&
            retryValue != null && retryValue in 0..10
        fun save() {
            saving = true
            val dump = if (hasPresetRules) p.dump.copy(heapScan = heapScan, objectScan = objectScan, forceRefill = forceRefill) else p.dump
            val accepted = c.saveAdvanced(subprocesses, requireNotNull(delayValue), requireNotNull(retryValue), diagnostics, dump) { saved ->
                saving = false
                if (saved) { c.showNotice("高级设置已保存"); done() }
            }
            if (!accepted) saving = false
        }
        HPage("高级设置", subtitle = c.app(p.packageName)?.directoryLabel ?: p.packageName, onBack = onBack, actions = {
            HIconAction(HIcons.Check, "保存设置", enabled = valid, onClick = ::save)
        }) {
            item(key = "run:title") { HSectionTitle("运行方式") }
            item(key = "run") {
                HCard {
                    HSwitchItem("包含应用子进程", subprocesses, summary = "在目标应用的所有进程中生效", enabled = editable) {
                        subprocesses = it
                    }
                    HCardBody {
                        HTextField("延迟生效（毫秒）", delay, numeric = true, limit = 5, enabled = editable,
                            error = if (delayValue == null || delayValue !in 0..30000) "范围为 0 至 30000 毫秒" else null) { delay = it }
                        HTextField("等待代码加载的重试次数", retries, numeric = true, limit = 2, enabled = editable,
                            help = "目标代码尚未加载时继续尝试",
                            error = if (retryValue == null || retryValue !in 0..10) "范围为 0 至 10 次" else null) { retries = it }
                    }
                }
            }
            item(key = "diag:title") { HSectionTitle("诊断") }
            item(key = "diag") {
                HCard {
                    HSwitchItem("回传运行结果", diagnostics, enabled = editable,
                        summary = "在应用详情页显示成功或失败状态；隐藏通信痕迹时暂停") { diagnostics = it }
                    HSwitchItem("应用内适配提醒", c.hostAdaptationPromptsEnabled(p.packageName),
                        enabled = c.canEditHostAdaptationPrompts(p.packageName),
                        summary = "在目标应用中提醒版本变化；关闭后持续不再提示，可在此重新开启。版本检查和规则暂停不受影响") {
                        c.setHostAdaptationPrompts(p.packageName, it)
                    }
                }
            }
            if (hasPresetRules) {
                item(key = "compat:title") { HSectionTitle("兼容性") }
                item(key = "compat") {
                    HCard {
                        HSwitchItem("强制启用预设", p.forcePresets, enabled = editable,
                            summary = "使用固定的方法签名 Hook，跳过扫描与版本检查", onChange = c::setForcePresets)
                    }
                }
                item(key = "dex:title") { HSectionTitle("DEX 提取") }
                item(key = "dex") {
                    HCard {
                        HSwitchItem("兼容更多 ClassLoader", objectScan, enabled = editable,
                            summary = "常规提取失败时，检查其他包装对象") { objectScan = it }
                        HSwitchItem("深度扫描", heapScan, enabled = editable, summary = "扩大内存扫描范围") { heapScan = it }
                        HSwitchItem(ACTIVE_INVOCATION_LABEL, forceRefill, enabled = editable,
                            summary = ACTIVE_INVOCATION_DESCRIPTION) { forceRefill = it }
                    }
                }
            }
            item(key = "footer") {
                HText("配置修改后，重新启动目标应用生效。", size = 12, muted = true,
                    modifier = Modifier.padding(horizontal = 16.dp))
            }
            item(key = "save") { HButton(if (saving) "正在保存…" else "保存设置", enabled = valid, onClick = ::save) }
        }
    }
}
