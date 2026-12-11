package com.dreamfly.hookit.ui

import android.content.ActivityNotFoundException
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dreamfly.hookit.R
import com.dreamfly.hookit.adapter.miuix.*
import com.dreamfly.hookit.control.LogEntry
import com.dreamfly.hookit.control.LogExportModel
import com.dreamfly.hookit.control.LogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ViewerRow(val key: Long, val entry: LogEntry, val preview: LogPreview)
private data class ViewerFilter(val priority: LogPriority?, val query: String, val includeBody: Boolean)
private data class FilteredRows(val snapshotKey: Long, val filter: ViewerFilter, val rows: List<ViewerRow>)

/** Global runtime log, per-rule call log, or per-app extension records. */
@Composable
internal fun LogScreen(
    exporter: LogExportModel, onBack: () -> Unit, packageName: String? = null,
    ruleId: String? = null, ruleName: String? = null, extensionsOnly: Boolean = false,
) {
    key(packageName, ruleId, extensionsOnly) { LogContent(exporter, onBack, packageName, ruleId, ruleName, extensionsOnly) }
}

@Composable
private fun LogContent(
    exporter: LogExportModel, onBack: () -> Unit, packageName: String?, ruleId: String?, ruleName: String?,
    extensionsOnly: Boolean,
) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var level by rememberSaveable { mutableIntStateOf(0) }
    // Queries can contain private text: they, the selection and raw content stay out of saved state.
    var search by remember { mutableStateOf("") }
    var includeBody by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<ViewerRow>?>(null) }
    var selected by remember { mutableStateOf<ViewerRow?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var deleting by remember { mutableStateOf(false) }
    var readFailed by remember { mutableStateOf(false) }
    var clearFailed by remember { mutableStateOf(false) }
    var pickerFailed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) exporter.export(uri)
    }
    LaunchedEffect(refresh, config, resources) {
        loading = true
        readFailed = false
        selected = null
        try {
            val generation = refresh.toLong() shl 32
            rows = withContext(Dispatchers.IO) {
                LogStore.read(context, packageName, ruleId, extensionsOnly).mapIndexed { index, entry ->
                    // Persisted records have no unique ID. Use snapshot-scoped keys, not the filtered index.
                    ViewerRow(generation + index, entry, LogPreview.from(entry) { resources.getString(it) })
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readFailed = true
        } finally { loading = false }
    }
    val levels = listOf(null, LogPriority.INFO, LogPriority.WARN, LogPriority.ERROR)
    val chosen = levels.getOrNull(level)
    val query = search.trim()
    val isFiltered = chosen != null || query.isNotEmpty()
    val snapshot = rows.orEmpty()
    val filter = ViewerFilter(chosen, query, includeBody)
    // Keep visible rows through a normal refresh so the list doesn't lose its scroll position.
    var applied by remember(includeBody, config, resources) { mutableStateOf<FilteredRows?>(null) }
    LaunchedEffect(rows, filter, config, resources) {
        if (!isFiltered || snapshot.isEmpty()) {
            applied = null
            return@LaunchedEffect
        }
        val matches = withContext(Dispatchers.Default) {
            snapshot.filter { row ->
                ensureActive()
                (filter.priority == null || filter.priority == row.preview.level) &&
                    matchesLogQuery(row.entry, row.preview, filter.query, filter.includeBody)
            }
        }
        if (rows === snapshot) applied = FilteredRows(snapshot.first().key, filter, matches)
    }
    val filtering = isFiltered && snapshot.isNotEmpty() &&
        (applied?.filter != filter || applied?.snapshotKey != snapshot.first().key)
    val filtered = if (isFiltered && snapshot.isNotEmpty()) applied?.rows.orEmpty() else snapshot
    val timeFormat = remember(config) {
        val locale = config.locales[0]
        val skeleton = if (DateFormat.is24HourFormat(context)) "MMMdHms" else "MMMdhms"
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    }
    val global = packageName == null
    val title = stringResource(when {
        extensionsOnly -> R.string.log_page_extensions
        global -> R.string.log_page_global
        else -> R.string.log_page_calls
    })
    val statusModifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

    HPage(title, subtitle = ruleName ?: ruleId ?: packageName, onBack = onBack, actions = {
        HIconAction(HIcons.Refresh, stringResource(R.string.log_refresh), !loading && !deleting) { clearFailed = false; refresh++ }
        if (global) HIconAction(HIcons.Export, stringResource(R.string.log_export), !deleting && !exporter.busy) { exporting = true }
        if (global || extensionsOnly) HIconAction(HIcons.Delete,
            stringResource(if (extensionsOnly) R.string.log_clear_ext else R.string.log_clear),
            !loading && !deleting && !exporter.busy && snapshot.isNotEmpty()) { clearing = true }
    }) {
        item(key = "search") {
            HSearchBar(search, stringResource(R.string.log_search)) {
                search = it
                if (it.isBlank()) includeBody = false
            }
        }
        if (query.isNotEmpty()) item(key = "body") {
            HCard { HSwitchItem(stringResource(R.string.log_search_body), includeBody) { includeBody = it } }
        }
        item(key = "levels") {
            HFilterTabs(levels.map { stringResource(it?.label ?: R.string.log_all_levels) }, level) { level = it }
        }
        item(key = "status") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val status = when {
                    deleting -> stringResource(R.string.log_deleting)
                    loading -> stringResource(if (rows == null) R.string.log_loading else R.string.log_refreshing)
                    rows == null -> null
                    filtering -> stringResource(R.string.log_filtering)
                    isFiltered -> stringResource(R.string.log_filtered_count, filtered.size, snapshot.size)
                    else -> stringResource(R.string.log_count, snapshot.size)
                }
                status?.let { HText(it, statusModifier, size = 12, muted = true) }
                if (global && pickerFailed) {
                    HText(stringResource(R.string.log_picker_failed), statusModifier, size = 12, color = HStyle.colors.danger)
                } else if (global) exporter.message?.let {
                    HText(if (exporter.failed) stringResource(R.string.log_export_failed) else it, statusModifier, size = 12,
                        color = if (exporter.failed) HStyle.colors.danger else HStyle.colors.secondary)
                }
                if (clearFailed) HText(stringResource(R.string.log_delete_failed), statusModifier, size = 12, color = HStyle.colors.danger)
            }
        }
        if (readFailed) item(key = "failure") {
            HBanner(stringResource(if (rows == null) R.string.log_load_failed else R.string.log_refresh_failed), Tone.DANGER,
                action = stringResource(R.string.log_retry), onAction = { if (!loading && !deleting) refresh++ })
        }
        items(filtered, key = { it.key }, contentType = { "record" }) { row ->
            val time = remember(timeFormat, row.entry.time) { timeFormat.format(Date(row.entry.time)) }
            LogCard(row, time) { selected = row }
        }
        if (!loading && !readFailed && !filtering && filtered.isEmpty()) item(key = "empty") {
            val noMatch = snapshot.isNotEmpty() && isFiltered
            Column {
                HEmptyState(stringResource(when {
                    noMatch -> R.string.log_no_match
                    extensionsOnly -> R.string.log_empty_ext
                    global -> R.string.log_empty_global
                    else -> R.string.log_empty_calls
                }), if (noMatch) HIcons.Search else HIcons.History)
                if (noMatch) HButton(stringResource(R.string.log_reset_filters), style = HButtonStyle.SECONDARY) {
                    search = ""; includeBody = false; level = 0
                }
            }
        }
    }

    val shown = rememberLatest(selected)
    if (shown != null) LogDetails(selected != null, shown, timeFormat.format(Date(shown.entry.time))) { selected = null }
    HDialog(exporting, stringResource(R.string.log_export), { exporting = false },
        summary = stringResource(R.string.log_export_explanation)) {
        HButtonRow(stringResource(R.string.log_cancel), { exporting = false }, stringResource(R.string.log_export_choose), {
            exporting = false
            pickerFailed = false
            try {
                picker.launch("Hookit-logs-${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())}.zip")
            } catch (_: ActivityNotFoundException) {
                pickerFailed = true
            } catch (_: SecurityException) {
                pickerFailed = true
            }
        })
    }
    HDialog(clearing, stringResource(if (extensionsOnly) R.string.log_clear_ext else R.string.log_clear), { clearing = false },
        summary = stringResource(if (extensionsOnly) R.string.log_clear_ext_explanation else R.string.log_clear_explanation)) {
        HButtonRow(stringResource(R.string.log_cancel), { clearing = false },
            stringResource(if (extensionsOnly) R.string.log_clear_ext_confirm else R.string.log_clear_confirm), {
                clearing = false
                deleting = true
                clearFailed = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            if (extensionsOnly && packageName != null) LogStore.clearExtensions(context, packageName)
                            else LogStore.clear(context)
                        }
                        rows = emptyList()
                        applied = null
                        selected = null
                        refresh++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        clearFailed = true
                    } finally { deleting = false }
                }
            }, danger = true)
    }
}

@Composable
private fun LogCard(row: ViewerRow, time: String, onClick: () -> Unit) {
    val preview = row.preview
    val tone = when (preview.level) {
        LogPriority.ERROR -> Tone.DANGER
        LogPriority.WARN -> Tone.WARNING
        LogPriority.INFO -> Tone.ACCENT
        LogPriority.OTHER -> Tone.NEUTRAL
    }
    HCard(onClick = onClick) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.matchParentSize().padding(vertical = 14.dp)) {
                Spacer(Modifier.width(4.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(topEnd = 2.dp, bottomEnd = 2.dp)).background(toneColor(tone)))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HText(preview.title, Modifier.weight(1f), size = 15, weight = FontWeight.Medium, maxLines = 1)
                    HTag(preview.levelText, tone)
                }
                preview.counts?.let { counts ->
                    val metrics = buildList {
                        if (counts.calls > 0) add(stringResource(R.string.log_count_calls, counts.calls, counts.errors))
                        if (counts.requests > 0) add(stringResource(R.string.log_count_requests, counts.requests))
                    }
                    HText(metrics.joinToString(" · "), size = 13)
                }
                HText(listOfNotNull(preview.group, time).joinToString(" · "), size = 12, muted = true, maxLines = 1)
                HText(row.entry.pkg, size = 12, muted = true, maxLines = 1)
            }
        }
    }
}

@Composable
private fun LogDetails(show: Boolean, row: ViewerRow, time: String, close: () -> Unit) {
    var raw by remember(row.key) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) raw = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val entry = row.entry
    HSheet(show && !raw, stringResource(R.string.log_details), close) {
        HText(row.preview.title, size = 18, weight = FontWeight.SemiBold)
        HCard(color = HStyle.colors.inset) {
            HCardBody(spacing = 2.dp) {
                HKeyValue(stringResource(R.string.log_when), time)
                HKeyValue(stringResource(R.string.log_priority), row.preview.levelText)
                row.preview.group?.let { HKeyValue(stringResource(R.string.log_category), it) }
                HKeyValue(stringResource(R.string.log_package), entry.pkg)
                if (entry.process != entry.pkg) HKeyValue(stringResource(R.string.log_process), entry.process)
                entry.ruleId?.let { HKeyValue(stringResource(R.string.log_rule), it) }
            }
        }
        if (entry.message.isEmpty()) HText(stringResource(R.string.log_raw_empty), size = 13, muted = true)
        HButtonRow(stringResource(R.string.log_close), close, stringResource(R.string.log_raw_show), { raw = true },
            primaryEnabled = entry.message.isNotEmpty())
    }
    if (show && raw) RawText(row) { raw = false }
}

/** Only the raw-text window is protected from screenshots, not the Activity or unrelated screens. */
@Composable
private fun RawText(row: ViewerRow, close: () -> Unit) {
    val pages = remember(row.key) { rawLogPages(row.entry.message) }
    var page by remember(row.key) { mutableIntStateOf(0) }
    val palette = HStyle.colors
    Dialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn,
        usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = maxHeight)
                .clip(RoundedCornerShape(32.dp)).background(palette.surface).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                HText(stringResource(R.string.log_raw_title), Modifier.semantics { heading() }, size = 19, weight = FontWeight.SemiBold)
                key(page) {
                    Box(Modifier.weight(1f, fill = false).clip(RoundedCornerShape(16.dp)).background(palette.inset)
                        .verticalScroll(rememberScrollState()).padding(14.dp)) {
                        SelectionContainer {
                            Text(pages.getOrElse(page) { "" }, color = palette.ink, fontSize = 13.sp, lineHeight = 19.sp,
                                fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                if (pages.size > 1) {
                    HText(stringResource(R.string.log_raw_part, page + 1, pages.size), size = 12, muted = true)
                    HButtonRow(stringResource(R.string.log_raw_prev), { page-- }, stringResource(R.string.log_raw_next), { page++ },
                        primaryEnabled = page < pages.lastIndex, secondaryEnabled = page > 0)
                }
                HButton(stringResource(R.string.log_raw_hide), style = HButtonStyle.SECONDARY, onClick = close)
            }
        }
    }
}
