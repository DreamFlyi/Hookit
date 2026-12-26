package com.dreamfly.hookit.ui

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.LogExportModel
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.control.PatchInspection
import com.dreamfly.hookit.control.PatchInspectionModel
import com.dreamfly.hookit.core.AppRule
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAB_COUNT = 4
private val PageEasing = CubicBezierEasing(0.2f, 0.9f, 0.1f, 1f)

/**
 * Manager shell. Four swipeable top-level pages (首页 / 预设 / 应用 / 设置) share a HyperOS bottom
 * bar; detail pages slide over them from the trailing edge and return with the predictive back
 * gesture. Routes stay a flat [Destination] with a parent map, so state restoration is unchanged.
 */
@Composable
internal fun HookitApp(
    c: ManagerController, accents: AccentPreference, logExporter: LogExportModel,
    patchInspector: PatchInspectionModel, onLaunchHost: (String) -> Unit, onLicenses: () -> Unit,
) {
    var route by rememberSaveable { mutableStateOf<Destination?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var customEditingId by rememberSaveable { mutableStateOf<String?>(null) }
    var logRuleId by rememberSaveable { mutableStateOf<String?>(null) }
    var editorSession by rememberSaveable { mutableIntStateOf(0) }
    val savedPages = rememberSaveableStateHolder()
    val appPages = key(selected) { rememberSaveableStateHolder() }
    val reduced = c.reduceMotion || !ValueAnimator.areAnimatorsEnabled()
    val accessibility = LocalAccessibilityManager.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { TAB_COUNT }
    val backProgress = remember { Animatable(0f) }
    val backEdge = remember { mutableFloatStateOf(1f) }

    fun go(next: Destination) { route = next }
    fun selectTab(index: Int) {
        scope.launch {
            if (reduced || kotlin.math.abs(pager.currentPage - index) > 1) pager.scrollToPage(index)
            else pager.animateScrollToPage(index, animationSpec = tween(280, easing = PageEasing))
        }
    }
    val navigateBack: () -> Unit = {
        if (route != null) route = route?.backTarget(logRuleId) else selectTab(0)
    }

    CompositionLocalProvider(LocalHookitReducedMotion provides reduced) { AdaptationSheet(c, onLaunchHost) }

    // Restore the selected package after recreation; normal taps already selected it. Only the
    // focused window may reclaim its package, so two manager windows never fight over selection.
    val page = route
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(selected, page?.scopedToApp, focused, c.selectedPackage, c.initializing, c.appsLoaded) {
        if (!focused || page?.scopedToApp != true) return@LaunchedEffect
        selected?.takeIf { c.selectedPackage != it || (!c.busy && c.isInstalled(it) && c.profile == null) }
            ?.let(c::select)
    }
    LaunchedEffect(c.notice) {
        if (c.notice.isNotBlank()) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(4500, containsIcons = true, containsText = true,
                containsControls = true) ?: 4500)
            c.dismissNotice()
        }
    }

    val canBack = route != null || pager.currentPage != 0
    BackHandler(canBack && !c.predictiveBack, navigateBack)
    PredictiveBackHandler(canBack && c.predictiveBack) { events ->
        var committed = false
        try {
            events.collect { event ->
                backEdge.floatValue = if (event.swipeEdge == 0) 1f else -1f
                backProgress.snapTo(if (reduced) 0f else event.progress.coerceIn(0f, 1f))
            }
            committed = true
            navigateBack()
        } finally {
            withContext(NonCancellable) {
                if (committed || reduced) backProgress.snapTo(0f)
                else backProgress.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            }
        }
    }

    val openPreset: (String) -> Unit = { selected = it; c.select(it); go(Destination.APP) }
    val openApp: (String) -> Unit = { selected = it; c.select(it); go(Destination.CUSTOM_APP) }
    val openEditor: (Destination) -> Unit = { editorSession++; go(it) }
    val editRule: (AppRule?) -> Unit = { customEditingId = it?.id; editorSession++; go(Destination.RULE) }
    val viewRuleLogs: (String?) -> Unit = { logRuleId = it; go(Destination.CUSTOM_LOGS) }

    @Composable
    fun Screen(dest: Destination) {
        // An outgoing page can still receive a tap until its exit animation finishes.
        val back: () -> Unit = { if (route == dest) navigateBack() }
        when (dest) {
            Destination.HOME -> HomeScreen(c, presets = { selectTab(1) }, apps = { selectTab(2) },
                logs = { go(Destination.LOGS) }, dex = { go(Destination.DUMP_EXPORT) }, stealth = { go(Destination.STEALTH) })
            Destination.PRESETS -> PresetListScreen(c, openPreset)
            Destination.CUSTOM -> AppListScreen(c, openApp)
            Destination.SETTINGS -> SettingsScreen(c,
                theme = { go(Destination.THEME) }, stealth = { go(Destination.STEALTH) },
                dex = { go(Destination.DUMP_EXPORT) }, logs = { go(Destination.LOGS) },
                configuration = { go(Destination.CONFIGURATION) }, about = { go(Destination.ABOUT) })
            Destination.APP -> PresetDetailScreen(c, selected, back, onLaunchHost,
                edit = { editingId = it.id }, advanced = { openEditor(Destination.APP_ADVANCED) })
            Destination.CUSTOM_APP -> AppDetailScreen(c, selected, back, onLaunchHost,
                rules = { go(Destination.CUSTOM_RULES) }, logs = viewRuleLogs,
                extensions = { go(Destination.EXTENSIONS) }, advanced = { openEditor(Destination.ADVANCED) })
            Destination.CUSTOM_RULES -> RuleListScreen(c, selected, back, editRule, viewRuleLogs)
            Destination.RULE -> {
                val session = editorSession
                val pkg = selected
                RuleEditorScreen(c, selected, customEditingId, back) {
                    if (route == Destination.RULE && selected == pkg && editorSession == session) back()
                }
            }
            Destination.ADVANCED, Destination.APP_ADVANCED -> {
                val session = editorSession
                val pkg = selected
                AdvancedSettingsScreen(c, selected, back) {
                    if (route == dest && selected == pkg && editorSession == session) back()
                }
            }
            Destination.EXTENSIONS -> ExtensionsScreen(c, selected, patchInspector, back,
                logs = { go(Destination.EXTENSION_LOGS) }, patchEntries = { go(Destination.PATCH_ENTRIES) })
            Destination.PATCH_ENTRIES ->
                PatchEntriesScreen(selected?.let(patchInspector::result) as? PatchInspection.Complete, back)
            Destination.EXTENSION_LOGS -> LogScreen(logExporter, back, packageName = selected, extensionsOnly = true)
            Destination.CUSTOM_LOGS -> {
                val ruleName = selected?.let { c.profiles[it] }?.rules?.firstOrNull { it.id == logRuleId }?.name
                LogScreen(logExporter, back, packageName = selected, ruleId = logRuleId, ruleName = ruleName)
            }
            Destination.LOGS -> LogScreen(logExporter, back)
            Destination.THEME -> ThemeScreen(c, accents, back)
            Destination.DUMP_EXPORT -> DexExtractScreen(c, back, onLaunchHost)
            Destination.STEALTH -> StealthScreen(c, back)
            Destination.ABOUT -> AboutScreen(back, components = { go(Destination.COMPONENTS) }, licenses = onLicenses)
            Destination.COMPONENTS -> ComponentsScreen(back)
            Destination.CONFIGURATION -> ConfigurationScreen(c, back)
        }
    }

    HookitFrame(
        tab = pager.targetPage, onTab = ::selectTab, showNavigation = route == null,
        reduceMotion = reduced, liquidGlass = c.liquidGlass, floatingBar = c.floatingBar,
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val progress = backProgress.value
                translationX = progress * 48.dp.toPx() * backEdge.floatValue
                scaleX = 1f - progress * .08f; scaleY = scaleX
                shape = RoundedCornerShape(32.dp)
                clip = progress > 0f
            }) {
                AnimatedContent(
                    targetState = route,
                    transitionSpec = {
                        val depth = targetState?.detailDepth(logRuleId) ?: 0
                        val forward = depth > (initialState?.detailDepth(logRuleId) ?: 0)
                        val direction = if (forward) SlideDirection.Start else SlideDirection.End
                        val spec = tween<IntOffset>(if (forward) 280 else 230, easing = PageEasing)
                        ContentTransform(
                            if (reduced) EnterTransition.None else slideIntoContainer(direction, spec) {
                                if (forward) it else it / 4
                            },
                            if (reduced) ExitTransition.None else slideOutOfContainer(direction, spec) {
                                if (forward) it / 4 else it
                            },
                            targetContentZIndex = depth.toFloat(), sizeTransform = null,
                        )
                    },
                    label = "route",
                ) { target ->
                    if (target == null) {
                        savedPages.SaveableStateProvider("tabs") {
                            // Pager items keep their own saveable state (scroll positions, filters).
                            HorizontalPager(state = pager, beyondViewportPageCount = 0, key = { it }) { index ->
                                Screen(Destination.tab(index))
                            }
                        }
                    } else {
                        val stateKey = target.stateKey(selected, editorSession, logRuleId)
                        when {
                            // One-off editors and log filters survive rotation while open. Closed
                            // sessions do not accumulate in the Activity's saved-state Bundle.
                            target.transientEditor || target == Destination.CUSTOM_LOGS ||
                                target == Destination.EXTENSION_LOGS -> key(stateKey) { Screen(target) }
                            target.scopedToApp -> appPages.SaveableStateProvider(stateKey) { Screen(target) }
                            else -> savedPages.SaveableStateProvider(stateKey) { Screen(target) }
                        }
                    }
                }
            }
            NoticeHost(c.notice, c::dismissNotice)
        }
    }

    PresetValueDialog(c, selected, editingId) { editingId = null }
}

/** Adjust a customizable preset value (clipboard count / length). */
@Composable
private fun PresetValueDialog(c: ManagerController, pkg: String?, ruleId: String?, close: () -> Unit) {
    val live = c.profileFor(pkg)?.rules?.find { it.id == ruleId }
    val rule = rememberLatest(live) ?: return
    var value by rememberSaveable(rule.id) { mutableStateOf(rule.value) }
    var saving by remember(rule.id) { mutableStateOf(false) }
    val count = rule.id == "clipboard-count"
    val range = if (count) 300..10000 else 7000..100000
    val valid = value.toIntOrNull() in range
    HDialog(live != null, rule.name, { if (!saving) close() }, summary = "可设置范围 ${range.first} – ${range.last}") {
        HTextField(if (count) "条数" else "字数", value, numeric = true, limit = 6, enabled = !saving,
            error = if (value.isNotEmpty() && !valid) "请输入 ${range.first} 至 ${range.last} 之间的整数" else null,
            onChange = { value = it.filter(Char::isDigit) })
        HButtonRow("取消", { if (!saving) close() }, if (saving) "正在保存…" else "保存",
            onPrimary = {
                saving = true
                val accepted = c.setRuleValue(rule.id, value) { saved ->
                    saving = false
                    if (saved && c.profile?.packageName == pkg) close()
                }
                if (!accepted) saving = false
            },
            primaryEnabled = !saving && valid && pkg?.let(c::canEdit) == true, secondaryEnabled = !saving)
    }
}
