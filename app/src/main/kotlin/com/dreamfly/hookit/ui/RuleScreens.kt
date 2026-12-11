package com.dreamfly.hookit.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dreamfly.hookit.R
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.core.*
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import java.util.UUID

internal val uiEventTemplates = listOf(
    "Dialog 显示" to MethodQuery("android.app.Dialog", "show"),
    "Dialog 关闭" to MethodQuery("android.app.Dialog", "dismiss"),
    "PopupWindow 定位显示" to MethodQuery("android.widget.PopupWindow", "showAtLocation",
        parameters = listOf("android.view.View", "int", "int", "int")),
    "PopupWindow 关闭" to MethodQuery("android.widget.PopupWindow", "dismiss"),
    "Toast 显示" to MethodQuery("android.widget.Toast", "show"),
)

/* ------------------------------------------------------------------------------------------
 * Rule list
 * ---------------------------------------------------------------------------------------- */

@Composable
internal fun RuleListScreen(
    c: ManagerController, pkg: String?, onBack: () -> Unit, edit: (AppRule?) -> Unit, viewLogs: (String?) -> Unit,
) {
    val title = stringResource(R.string.dir_rules)
    ProfileGate(c, pkg, title, onBack) { profile ->
        val editable = c.canEdit(profile.packageName)
        val rules = remember(profile.rules) { profile.rules.filter { it.presetId == null } }
        var search by rememberSaveable(profile.packageName) { mutableStateOf("") }
        var filter by rememberSaveable(profile.packageName) { mutableStateOf(RuleFilter.ALL) }
        var deletingId by rememberSaveable(profile.packageName) { mutableStateOf<String?>(null) }
        val visible = remember(rules, search, filter) { filterDirectoryRules(rules, search, filter) }
        val list = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val limit = AppProfile.MAX_CUSTOM_RULES
        val app = c.app(profile.packageName)
        HPage(title, subtitle = app?.directoryLabel ?: profile.packageName, onBack = onBack, listState = list, actions = {
            HIconAction(HIcons.Add, stringResource(R.string.dir_rules_add), enabled = editable && rules.size < limit) {
                focus.clearFocus(); edit(null)
            }
        }) {
            item(key = "summary") {
                HCard {
                    HInfoItem(stringResource(R.string.dir_rules_summary, rules.size, rules.count { it.enabled }),
                        if (rules.size >= limit) stringResource(R.string.dir_rules_limit, limit)
                        else "规则直接使用填写的签名，目标应用升级后请复核",
                        HIcons.Code)
                    HCardBody(Modifier.padding(top = 0.dp)) {
                        HButton(stringResource(R.string.dir_rules_add), enabled = editable && rules.size < limit) {
                            focus.clearFocus(); edit(null)
                        }
                    }
                }
            }
            if (rules.isNotEmpty()) {
                item(key = "search") { HSearchBar(search, stringResource(R.string.dir_rule_search)) { search = it } }
                item(key = "filter") {
                    HFilterTabs(listOf(stringResource(R.string.dir_rules_all), stringResource(R.string.dir_rules_on),
                        stringResource(R.string.dir_rules_off), stringResource(R.string.dir_rules_incomplete)), filter.ordinal) {
                        filter = RuleFilter.entries[it]; focus.clearFocus()
                    }
                }
                item(key = "count") { HSectionTitle(stringResource(R.string.dir_rules_count, visible.size)) }
            }
            if (visible.isEmpty()) item(key = "empty") {
                if (rules.isEmpty()) HEmptyState(stringResource(R.string.dir_rules_empty), HIcons.Code)
                else Column {
                    HEmptyState(stringResource(R.string.dir_rule_missing))
                    HButton(stringResource(R.string.dir_rule_clear), style = HButtonStyle.SECONDARY) {
                        search = ""; filter = RuleFilter.ALL; focus.clearFocus()
                        scope.launch { list.scrollToItem(0) }
                    }
                }
            }
            items(visible, key = { "rule:${it.id}" }, contentType = { "rule" }) { rule ->
                RuleCard(rule, editable, changeEnabled = { c.toggleRule(rule.id, it) },
                    edit = { focus.clearFocus(); edit(rule) }, logs = { focus.clearFocus(); viewLogs(rule.id) },
                    remove = { deletingId = rule.id }, notice = c::showNotice)
            }
        }
        val live = deletingId?.let { id -> rules.find { it.id == id } }
        val deleting = rememberLatest(live)
        if (deleting != null) HDialog(live != null, stringResource(R.string.dir_rule_confirm_delete, deleting.name),
            { deletingId = null }, summary = stringResource(R.string.dir_rule_confirm_help)) {
            HButtonRow(stringResource(R.string.dir_cancel), { deletingId = null },
                stringResource(R.string.dir_rule_delete), { c.deleteCustomRule(deleting.id); deletingId = null },
                primaryEnabled = editable, danger = true)
        }
    }
}

@Composable
private fun RuleCard(
    rule: AppRule, editable: Boolean, changeEnabled: (Boolean) -> Unit, edit: () -> Unit, logs: () -> Unit,
    remove: () -> Unit, notice: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val copied = stringResource(R.string.dir_rule_copied)
    val palette = HStyle.colors
    HCard(onClick = if (editable) edit else null) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HText(rule.name, size = 16, weight = FontWeight.Medium, maxLines = 2)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HTag(rule.action.title, when (rule.action) {
                            HookAction.OBSERVE -> Tone.NEUTRAL
                            HookAction.BLOCK_EXECUTION -> Tone.DANGER
                            else -> Tone.ACCENT
                        })
                        if (rule.descriptor == null) HTag(stringResource(R.string.dir_rule_no_signature), Tone.WARNING)
                    }
                }
                Switch(checked = rule.enabled, onCheckedChange = changeEnabled, enabled = editable)
            }
            SelectionContainer {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(
                        rule.query.methodName.ifBlank { stringResource(R.string.dir_rule_no_method) } +
                            "(" + rule.query.parameters.joinToString(", ") + ")",
                        color = palette.ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    )
                    HText(rule.query.className.ifBlank { stringResource(R.string.dir_rule_no_class) } + " → " + rule.query.returnType,
                        size = 12, muted = true)
                }
            }
            rule.argumentEquals?.let {
                HText(stringResource(R.string.dir_rule_argument, rule.argumentIndex, it), size = 12, muted = true)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                HIconAction(HIcons.History, stringResource(R.string.dir_rule_log), tint = palette.secondary, onClick = logs)
                val signature = rule.descriptor
                HIconAction(HIcons.Copy, stringResource(R.string.dir_rule_copy), enabled = signature != null, tint = palette.secondary) {
                    if (signature != null) { clipboard.setText(AnnotatedString(signature)); notice(copied) }
                }
                HIconAction(HIcons.Edit, stringResource(R.string.dir_rule_edit), enabled = editable, tint = palette.secondary, onClick = edit)
                HIconAction(HIcons.Delete, stringResource(R.string.dir_rule_delete), enabled = editable, tint = palette.danger, onClick = remove)
            }
        }
    }
}

/* ------------------------------------------------------------------------------------------
 * Rule editor
 * ---------------------------------------------------------------------------------------- */

private fun failureTitle(policy: FailurePolicy) = when (policy) {
    FailurePolicy.SKIP_RULE -> "跳过本次调用"
    FailurePolicy.QUARANTINE_SESSION -> "隔离失败规则"
}

@Composable
internal fun RuleEditorScreen(c: ManagerController, pkg: String?, ruleId: String?, onBack: () -> Unit, done: () -> Unit) {
    val title = if (ruleId == null) "新建规则" else "编辑规则"
    ProfileGate(c, pkg, title, onBack) { profile ->
        val rule = ruleId?.let { id -> profile.rules.find { it.id == id && it.presetId == null } }
        if (ruleId != null && rule == null) {
            HPage(title, onBack = onBack) { item { HEmptyState("规则已不存在", HIcons.Code) } }
        } else RuleEditor(c, profile, rule, title, onBack, done)
    }
}

@Composable
private fun RuleEditor(c: ManagerController, profile: AppProfile, rule: AppRule?, title: String, onBack: () -> Unit, done: () -> Unit) {
    val id = rememberSaveable(profile.packageName, rule?.id) { rule?.id ?: "custom-${UUID.randomUUID()}" }
    var name by rememberSaveable(id) { mutableStateOf(rule?.name.orEmpty()) }
    var owner by rememberSaveable(id) { mutableStateOf(rule?.query?.className.orEmpty()) }
    var method by rememberSaveable(id) { mutableStateOf(rule?.query?.methodName.orEmpty()) }
    var returnType by rememberSaveable(id) { mutableStateOf(rule?.query?.returnType ?: "void") }
    var parameters by rememberSaveable(id) { mutableStateOf(rule?.query?.parameters?.joinToString(", ").orEmpty()) }
    var action by rememberSaveable(id) { mutableStateOf(rule?.action ?: HookAction.OBSERVE) }
    var value by rememberSaveable(id) { mutableStateOf(rule?.value.orEmpty()) }
    var enabled by rememberSaveable(id) { mutableStateOf(rule?.enabled ?: true) }
    var condition by rememberSaveable(id) { mutableStateOf(rule?.argumentEquals != null) }
    var argumentIndex by rememberSaveable(id) { mutableStateOf((rule?.argumentIndex ?: 0).toString()) }
    var argumentEquals by rememberSaveable(id) { mutableStateOf(rule?.argumentEquals.orEmpty()) }
    var priority by rememberSaveable(id) { mutableStateOf((rule?.priority ?: 50).toString()) }
    var failure by rememberSaveable(id) { mutableStateOf(rule?.failurePolicy ?: FailurePolicy.SKIP_RULE) }
    var logArguments by rememberSaveable(id) { mutableStateOf(rule?.logArguments ?: true) }
    var logResult by rememberSaveable(id) { mutableStateOf(rule?.logResult ?: true) }
    var importing by rememberSaveable(id) { mutableStateOf(false) }
    var choosingEvent by rememberSaveable(id) { mutableStateOf(false) }
    var signature by rememberSaveable(id) { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val type = returnType.trim()
    val returnValueError = if (action == HookAction.MODIFY_RETURN) when (type) {
        "" -> "请在上方填写方法的实际返回类型"
        "void" -> "不支持 void 方法"
        else -> runCatching { ReturnValue.parse(type, value) }.exceptionOrNull()?.message
    } else null
    fun selectAction(next: HookAction) {
        action = next
        if ((next == HookAction.RETURN_BOOLEAN || next == HookAction.MODIFY_RETURN && type == "boolean") &&
            value !in listOf("true", "false")) value = "false"
    }
    fun applyQuery(query: MethodQuery) {
        owner = query.className; method = query.methodName; returnType = query.returnType
        parameters = query.parameters.joinToString(", ")
        action = HookAction.OBSERVE; condition = false
    }
    val validation = runCatching {
        val paramTypes = if (parameters.isBlank()) emptyList() else parameters.split(',').map(String::trim)
        val query = MethodQuery(owner.trim(), method.trim(), type, paramTypes)
        val candidate = AppRule(id, name.trim().ifBlank { method.trim() }, enabled,
            priority.toIntOrNull() ?: kotlin.error("优先级必须为整数"), query, action, value,
            if (condition) argumentIndex.toIntOrNull() ?: kotlin.error("参数序号必须为整数") else 0,
            if (condition) argumentEquals else null, failure, logArguments = logArguments, logResult = logResult)
            .also(AppRule::validate)
        requireNotNull(AdaptationPolicy.configuredDescriptor(candidate)) { "请填写类名、方法名、返回类型及完整参数类型" }
        candidate
    }
    val candidate = validation.getOrNull()
    val canSave = !saving && c.canEdit(profile.packageName) && returnValueError == null && candidate != null
    fun save(draft: AppRule, notice: String) {
        saving = true
        val accepted = c.saveCustomRule(draft) { saved ->
            saving = false
            if (saved) { c.showNotice(notice); done() }
        }
        if (!accepted) saving = false
    }
    // Every HookAction this return type can carry; the three common ones also get a segmented control.
    val actions = HookAction.entries.filter { candidateAction ->
        when (candidateAction) {
            HookAction.OBSERVE, HookAction.MODIFY_RETURN, HookAction.BLOCK_EXECUTION -> true
            HookAction.RETURN_STRING -> type == "java.lang.String"
            HookAction.RETURN_BOOLEAN -> type == "boolean"
            HookAction.RETURN_INT -> type == "int"
            HookAction.RETURN_LONG -> type == "long"
            HookAction.SKIP_VOID -> type == "void"
            HookAction.RETURN_NULL -> type !in listOf("void", "boolean", "byte", "short", "int", "long", "float", "double", "char")
            HookAction.PRESET, HookAction.PRESET_AUX -> false
        }
    }.let { if (action in it) it else it + action }

    HPage(title, subtitle = c.app(profile.packageName)?.directoryLabel ?: profile.packageName, onBack = onBack, actions = {
        HIconAction(HIcons.Check, if (saving) "正在保存" else "保存规则", enabled = canSave) { candidate?.let { save(it, "规则已保存") } }
    }) {
        item(key = "import") {
            HCard {
                HArrowItem("导入方法签名", "粘贴 Smali 或 Java 签名，自动填写下方字段", HIcons.Import, onClick = { importing = true })
                if (rule == null) HArrowItem("界面事件模板", "Dialog · PopupWindow · Toast", HIcons.Notes,
                    onClick = { choosingEvent = true })
            }
        }
        item(key = "target:title") { HSectionTitle("目标方法") }
        item(key = "target") {
            HCard {
                HCardBody {
                    HTextField("规则名称", name, limit = 80, help = "留空时使用方法名") { name = it }
                    HTextField("完整类名", owner, limit = 240) { owner = it }
                    HTextField("方法名", method, limit = 120, help = "不支持构造方法") { method = it }
                    HTextField("返回类型", returnType, limit = 240) { returnType = it }
                    HTextField("参数类型", parameters, limit = 4000, help = "无参数时留空；多个参数用逗号分隔") { parameters = it }
                }
            }
        }
        item(key = "action:title") { HSectionTitle("Hook 动作") }
        item(key = "action") {
            HCard {
                val common = listOf(HookAction.OBSERVE, HookAction.MODIFY_RETURN, HookAction.BLOCK_EXECUTION)
                if (action in common) HCardBody {
                    HFilterTabs(listOf("记录调用", "修改返回", "拦截执行"), common.indexOf(action)) { selectAction(common[it]) }
                }
                HDropdownItem("全部动作", actions.map { it.title }, actions.indexOf(action),
                    summary = "返回固定值、跳过执行等按返回类型提供") { selectAction(actions[it]) }
                HCardBody(Modifier.padding(top = 0.dp)) {
                    when (action) {
                        HookAction.RETURN_BOOLEAN -> HFilterTabs(listOf("true", "false"), if (value == "true") 0 else 1) {
                            value = if (it == 0) "true" else "false"
                        }
                        HookAction.RETURN_STRING -> HTextField("返回文本", value, limit = 1024, multiline = true) { value = it }
                        HookAction.RETURN_INT, HookAction.RETURN_LONG -> HTextField("返回值", value, numeric = true, limit = 24) { value = it }
                        HookAction.MODIFY_RETURN -> {
                            HTextField("新的返回值", value, limit = 1024, multiline = type == "java.lang.String", error = returnValueError,
                                help = "按返回类型填写：boolean 为 true / false；数字直接填写；文本无需引号；其他对象或数组填写 null。") { value = it }
                            if (type in listOf("boolean", "java.lang.Boolean")) {
                                val values = if (type == "boolean") listOf("true", "false") else listOf("true", "false", "null")
                                HFilterTabs(values, values.indexOf(value).coerceAtLeast(0)) { value = values[it] }
                            }
                        }
                        HookAction.BLOCK_EXECUTION -> HText("不调用原方法。void 返回 null，基本类型返回 0 / false，引用类型返回 null。",
                            size = 13, muted = true)
                        HookAction.OBSERVE -> HText("保留原方法行为，按日志选项记录调用。", size = 13, muted = true)
                        else -> HText(action.title, size = 13, muted = true)
                    }
                }
                HSwitchItem("启用规则", enabled) { enabled = it }
            }
        }
        item(key = "log:title") { HSectionTitle("调用日志") }
        item(key = "log") {
            HCard {
                HSwitchItem("记录参数", logArguments) { logArguments = it }
                HSwitchItem("记录返回值与异常", logResult,
                    summary = if (action == HookAction.MODIFY_RETURN) "记录原返回值与替换后的返回值" else null) { logResult = it }
                if (logArguments || logResult) HCardBody(Modifier.padding(top = 0.dp)) {
                    HText("在调用日志或 Logcat 的 Hookit-Call 中查看。启用隐匿通信痕迹时暂停输出。", size = 12, muted = true)
                }
            }
        }
        item(key = "advanced:title") { HSectionTitle("条件与优先级") }
        item(key = "advanced") {
            HCard {
                HSwitchItem("仅当参数等于指定值", condition) { condition = it }
                if (condition) HCardBody(Modifier.padding(top = 0.dp)) {
                    HTextField("参数序号（从 0 开始）", argumentIndex, numeric = true, limit = 2) { argumentIndex = it }
                    HTextField("参数值", argumentEquals, limit = 256) { argumentEquals = it }
                }
                HCardBody(Modifier.padding(top = 0.dp)) {
                    HTextField("优先级", priority, limit = 5, help = "-1000 至 1000，数值越大越先执行") { priority = it }
                }
                HDropdownItem("失败策略", FailurePolicy.entries.map(::failureTitle), failure.ordinal) {
                    failure = FailurePolicy.entries[it]
                }
            }
        }
        item(key = "check") {
            val descriptor = candidate?.let(AdaptationPolicy::configuredDescriptor)
            HCard(color = toneContainer(if (descriptor != null) Tone.SUCCESS else Tone.WARNING)) {
                HCardBody(spacing = 6.dp) {
                    HText(if (descriptor != null) "配置已就绪" else "待完善配置", weight = FontWeight.SemiBold,
                        color = if (descriptor != null) HStyle.colors.success else HStyle.colors.warning)
                    if (descriptor != null) SelectionContainer { HText(descriptor, size = 12, muted = true) }
                    else HText(validation.exceptionOrNull()?.message ?: "请检查方法与动作配置", size = 12, muted = true)
                    HText("保存后同步配置，并重新启动目标应用。", size = 12, muted = true)
                }
            }
        }
        item(key = "save") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HButton(if (saving) "正在保存…" else "保存规则", enabled = canSave) { candidate?.let { save(it, "规则已保存") } }
                if (rule != null && profile.rules.count { it.presetId == null } < AppProfile.MAX_CUSTOM_RULES) {
                    HButton("另存为新规则", style = HButtonStyle.SECONDARY, enabled = canSave) {
                        val draft = candidate ?: return@HButton
                        save(draft.copy(id = "custom-${UUID.randomUUID()}", name = draft.name.take(76) + "（副本）", enabled = false),
                            "副本已保存，初始为停用")
                    }
                }
            }
        }
    }

    HDialog(choosingEvent, "选择界面事件", { choosingEvent = false }, summary = "模板默认观察调用并记录返回") {
        HCard(color = HStyle.colors.inset) {
            uiEventTemplates.forEach { (eventTitle, query) ->
                HArrowItem(eventTitle, query.methodName + "(" + query.parameters.joinToString(", ") + ")", onClick = {
                    applyQuery(query); name = eventTitle; logArguments = false; logResult = true; choosingEvent = false
                })
            }
        }
    }
    HDialog(importing, "导入方法签名", { importing = false },
        summary = "Lcom/example/Api;->check(Ljava/lang/String;)Z\nboolean com.example.Api.check(java.lang.String)") {
        HTextField("Smali / Java 方法签名", signature, limit = 8192, multiline = true, error = importError) {
            signature = it; importError = null
        }
        HButtonRow("取消", { importing = false }, "导入", {
            runCatching { MethodSignature.parse(signature) }.onSuccess {
                applyQuery(it)
                if (name.isBlank()) name = it.methodName
                importing = false
            }.onFailure { importError = it.message ?: "无法识别此签名" }
        }, primaryEnabled = signature.isNotBlank())
    }
}
