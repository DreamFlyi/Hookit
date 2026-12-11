package com.dreamfly.hookit.ui

import com.dreamfly.hookit.R
import com.dreamfly.hookit.control.LogEntry
import com.dreamfly.hookit.core.Contract

internal enum class LogPriority(val wire: String?, val label: Int) {
    INFO("INFO", R.string.log_info), WARN("WARN", R.string.log_warn),
    ERROR("ERROR", R.string.log_error), OTHER(null, R.string.log_other_level);

    companion object {
        fun of(value: String) = entries.firstOrNull { it.wire == value } ?: OTHER
    }
}

private fun categoryLabel(category: String) = when (category) {
    Contract.ALGORITHM_LOG_CATEGORY -> R.string.log_kind_algorithm
    Contract.EXTENSION_LOG_CATEGORY -> R.string.log_kind_extension
    "Call" -> R.string.log_kind_call
    "Manager" -> R.string.log_kind_manager
    "Rule" -> R.string.log_kind_rule
    "DexKit" -> R.string.log_kind_scan
    "Adaptation", "Adapt" -> R.string.log_kind_adaptation
    "Dump" -> R.string.log_kind_dump
    "Export" -> R.string.log_kind_export
    else -> R.string.log_kind_other
}

// Recognize producer templates, not text to display: dynamic suffixes are deliberately never extracted.
private fun fixedEventLabel(entry: LogEntry): Int? = when (entry.category) {
    "Manager" -> when {
        entry.message == "Hookit 管理端启动" -> R.string.log_event_started
        entry.message.startsWith("读取应用列表失败：") -> R.string.log_event_app_list_failed
        entry.message.startsWith("状态刷新失败：") -> R.string.log_event_refresh_failed
        else -> null
    }
    "Rule" -> if (entry.message.startsWith("保存规则 ")) R.string.log_event_rule_saved else null
    "Export" -> if (entry.message.startsWith("旧目录授权释放失败：")) R.string.log_event_old_folder_permission else null
    else -> null
}

/** Snapshot metadata only. In particular, no message fragment is ever copied into the list. */
internal data class LogPreview(
    val title: String,
    val group: String?,
    val level: LogPriority,
    val levelText: String,
    val counts: LogCounts?,
) {
    companion object {
        fun from(entry: LogEntry, label: (Int) -> String): LogPreview {
            val level = LogPriority.of(entry.level)
            val extension = entry.extension
            val isExtension = entry.category == Contract.EXTENSION_LOG_CATEGORY ||
                entry.category == Contract.ALGORITHM_LOG_CATEGORY
            val event = if (extension == null) fixedEventLabel(entry) else null
            val category = label(categoryLabel(entry.category))
            return LogPreview(extension?.title ?: event?.let(label) ?: category,
                extension?.group ?: category.takeIf { event != null }, level, label(level.label),
                if (isExtension) LogCounts.fromReport(entry.message) else null)
        }
    }
}

internal fun matchesLogQuery(entry: LogEntry, preview: LogPreview, query: String, includeBody: Boolean): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    fun String?.matches() = this?.contains(q, ignoreCase = true) == true
    return preview.title.matches() || preview.group.matches() || preview.levelText.matches() ||
        entry.pkg.matches() || entry.process.matches() || entry.ruleId.matches() ||
        entry.level.matches() || entry.category.matches() || (includeBody && entry.message.matches())
}

/** Bound both line layout and character count. Joining the pages reproduces the original exactly. */
internal fun rawLogPages(text: String): List<String> = buildList {
    var offset = 0
    while (offset < text.length) {
        val start = offset
        var breaks = 0
        while (offset < text.length && offset - start < 2048 && breaks < 48) {
            val c = text[offset++]
            if (c == '\n' || c == '\r') breaks++
            if (offset < text.length && (
                    (c.isHighSurrogate() && text[offset].isLowSurrogate()) ||
                    (c == '\r' && text[offset] == '\n'))) offset++
        }
        add(text.substring(start, offset))
    }
}

/** Only accept a whole statistics report. Never surface labels, method names or arbitrary numbers from a payload. */
internal data class LogCounts(val calls: Long, val errors: Long, val requests: Long) {
    companion object {
        private val method = Regex("""[A-Za-z][A-Za-z0-9_$]{0,80}\.[A-Za-z_$][A-Za-z0-9_$]{0,80}""")
        private val counts = Regex("""调用 ([0-9]{1,19}) 次，异常 ([0-9]{1,19}) 次，平均 [0-9]{1,19} ns""")
        private val requests = Regex("""请求 ([0-9]{1,19}) 次""")
        private val bucket = Regex("""[A-Za-z0-9][A-Za-z0-9-]{0,48}|其他""")

        fun fromReport(text: String): LogCounts? {
            // Current aggregate producer splits reports before 4 KiB; longer/free-form messages stay private.
            if (text.length !in 1..4000) return null
            var calls = 0L
            var errors = 0L
            var asked = 0L
            var hasMethod = false
            var pending = false
            for (line in text.lineSequence()) {
                val start = line.indexOf("  ")
                val label = if (start < 0) line else line.substring(0, start)
                val isMethod = method.matches(label)
                if (isMethod) {
                    if (pending) return null
                    hasMethod = true
                    pending = true
                } else if (!hasMethod || !bucket.matches(label)) return null
                if (start < 0) {
                    if (!isMethod) return null
                    continue
                }
                val metric = line.substring(start + 2)
                val completed = counts.matchEntire(metric)
                if (completed != null) {
                    val n = completed.groupValues[1].toLongOrNull() ?: return null
                    val failures = completed.groupValues[2].toLongOrNull() ?: return null
                    if (n <= 0 || failures > n || n > Long.MAX_VALUE - calls) return null
                    calls += n
                    errors += failures
                } else {
                    val n = requests.matchEntire(metric)?.groupValues?.get(1)?.toLongOrNull() ?: return null
                    if (n <= 0 || n > Long.MAX_VALUE - asked) return null
                    asked += n
                }
                pending = false
            }
            return if (pending || (calls == 0L && asked == 0L)) null else LogCounts(calls, errors, asked)
        }
    }
}
