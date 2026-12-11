package com.dreamfly.hookit.ui

import com.dreamfly.hookit.R
import com.dreamfly.hookit.control.LogEntry
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.core.CustomExtension
import org.junit.Assert.*
import org.junit.Test

class LogPreviewTest {
    private val entry = LogEntry(8L, "INFO", Contract.EXTENSION_LOG_CATEGORY, "example.app",
        "example.app:worker", "not-for-the-list", extension = CustomExtension.CLICK)

    @Test fun previewOnlyContainsPublicLabelsAndConfirmedCounts() {
        val data = entry.copy(message = "View.performClick  调用 2 次，异常 1 次，平均 21 ns")
        val preview = LogPreview.from(data) { "label" }
        assertEquals(CustomExtension.CLICK.title, preview.title)
        assertEquals(LogCounts(2, 1, 0), preview.counts)
        val mixed = entry.copy(message = "${data.message}\n${entry.message}")
        val fallback = LogPreview.from(mixed) { "label" }
        assertNull(fallback.counts)
        assertFalse(fallback.toString().contains(entry.message))
        assertFalse(fallback.toString().contains("View.performClick"))
    }

    @Test fun unknownCategoryOrLevelDoesNotBecomeAPreviewSnippet() {
        val imported = entry.copy(extension = null, category = "private-category", level = "private-level")
        val preview = LogPreview.from(imported) { if (it == R.string.log_kind_other) "其他" else "未知" }
        assertEquals("其他", preview.title)
        assertEquals(LogPriority.OTHER, preview.level)
        assertFalse(preview.toString().contains("private-"))
    }

    @Test fun totalsIncludeBucketsAndKeepRequestsSeparateFromCompletedCalls() {
        val report = "Test.update\nOTHER  调用 3 次，异常 1 次，平均 11 ns\n" +
            "SM3  调用 5 次，异常 0 次，平均 9 ns\nOther.start  请求 4 次"
        assertEquals(LogCounts(8, 1, 4), LogCounts.fromReport(report))
    }

    @Test fun malformedTruncatedOrOverflowingReportsFallBackWithoutLeakingValues() {
        listOf("", "Test.method", "OTHER  调用 3 次，异常 2 次，平均 3 ns",
            "Test.method  调用 1 次，异常 2 次，平均 0 ns",
            "Test.method  请求 9223372036854775807 次\nTest.next  请求 1 次",
            "Test.method  调用 1 次，异常 0 次，平均 3 ns\npartial",
            "Test.method  请求 1 次" + "x".repeat(4000)).forEach {
            assertNull(LogCounts.fromReport(it))
        }
    }

    @Test fun privateTextIsSearchableOnlyWithExplicitOptIn() {
        val preview = LogPreview.from(entry) { "信息" }
        assertTrue(matchesLogQuery(entry, preview, " WORKER ", false))
        assertTrue(matchesLogQuery(entry, preview, CustomExtension.CLICK.title, false))
        assertTrue(matchesLogQuery(entry, preview, "信息", false))
        assertFalse(matchesLogQuery(entry, preview, entry.message, false))
        assertTrue(matchesLogQuery(entry, preview, entry.message, true))
        assertTrue(matchesLogQuery(entry, preview, "  ", false))
    }

    @Test fun recognizedEventsUseConstantHeadlinesWithoutPrivateSuffixes() {
        val privateText = "private-name:/data/path/value"
        val templates = listOf(
            Triple("Manager", "Hookit 管理端启动", R.string.log_event_started),
            Triple("Manager", "读取应用列表失败：$privateText", R.string.log_event_app_list_failed),
            Triple("Manager", "状态刷新失败：$privateText", R.string.log_event_refresh_failed),
            Triple("Rule", "保存规则 $privateText：替换内容", R.string.log_event_rule_saved),
            Triple("Export", "旧目录授权释放失败：$privateText", R.string.log_event_old_folder_permission),
        )
        for ((kind, body, expected) in templates) {
            val source = entry.copy(extension = null, category = kind, message = body)
            val preview = LogPreview.from(source) { it.toString() }
            assertEquals(expected.toString(), preview.title)
            assertNotNull(preview.group)
            assertFalse(preview.toString().contains(privateText))
            assertFalse(matchesLogQuery(source, preview, privateText, false))
        }
    }

    @Test fun unrecognizedOrWrongCategoryEventsOnlyShowTheirCategory() {
        for ((kind, body, expected) in listOf(
            Triple("Manager", "Hookit 管理端启动 extra", R.string.log_kind_manager),
            Triple("Rule", "状态刷新失败：private", R.string.log_kind_rule),
            Triple("DexKit", "private scan diagnostic", R.string.log_kind_scan),
            Triple("private", "保存规则 private", R.string.log_kind_other),
        )) {
            val preview = LogPreview.from(entry.copy(category = kind, extension = null, message = body)) { it.toString() }
            assertEquals(expected.toString(), preview.title)
            assertNull(preview.group)
            assertFalse(preview.toString().contains("private"))
        }
    }

    @Test fun longRawTextIsPagedWithoutSplittingSurrogatesOrChangingLineEndings() {
        val text = "a".repeat(2047) + "🙂" + "\r\n".repeat(80) + "尾".repeat(2000)
        val pages = rawLogPages(text)
        assertTrue(pages.size >= 3)
        assertEquals(text, pages.joinToString(""))
        assertTrue(pages.all { it.length <= 2049 && it.count { c -> c == '\n' } <= 48 })
        assertTrue(pages.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() || it.last() == '\r' })
    }

    @Test fun ordinaryTextThatLooksLikeAReportIsNotCountedOutsideTheExtensionCategories() {
        val other = entry.copy(extension = null, category = "Manager", message = "Test.run  请求 2 次")
        assertNull(LogPreview.from(other) { "label" }.counts)
    }
}
