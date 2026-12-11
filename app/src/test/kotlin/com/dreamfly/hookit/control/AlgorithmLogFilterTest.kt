package com.dreamfly.hookit.control

import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.core.CustomExtension
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlgorithmLogFilterTest {
    @Test fun appCallLogIncludesItsAlgorithmSummariesWhileRuleViewStaysScoped() {
        val pkg = "example.target"
        val summary = LogEntry(1, "INFO", Contract.ALGORITHM_LOG_CATEGORY, pkg, pkg, "SHA-256")
        assertTrue(summary.matchesFilter(pkg, null))
        assertFalse(summary.matchesFilter("example.other", null))
        assertFalse(summary.matchesFilter(pkg, "observe"))
        assertFalse(summary.copy(category = "Manager").matchesFilter(pkg, null))
        assertTrue(summary.copy(category = "Call", ruleId = "observe").matchesFilter(pkg, "observe"))
    }
    @Test fun clearingRowsInASharedSegmentKeepsUnrelatedAndUnreadableLinesAndItsAge() {
        val file = Files.createTempFile("shared-log", ".jsonl").toFile()
        try {
            file.writeText("unreadable record\r\nold-app-summary\nother app\ncall\n")
            val stamp = Files.getLastModifiedTime(file.toPath())
            removeLogLines(file) { it == "old-app-summary" }
            assertEquals("unreadable record\r\nother app\ncall\n", file.readText())
            assertEquals(stamp.toMillis(), Files.getLastModifiedTime(file.toPath()).toMillis())
        } finally { file.delete() }
    }

    @Test fun extensionLogIncludesLegacyAndNewSummariesButExcludesRulesAndOtherPackages() {
        val pkg = "example.target"
        val legacy = LogEntry(1, "INFO", Contract.ALGORITHM_LOG_CATEGORY, pkg, pkg, "SHA-256")
        val web = legacy.copy(category = Contract.EXTENSION_LOG_CATEGORY, extension = CustomExtension.WEBVIEW_NAVIGATION)
        assertEquals(pkg, legacy.extensionPackage)
        assertEquals(null, legacy.copy(category = "Call").extensionPackage)
        assertTrue(legacy.matchesFilter(pkg, null, extensionsOnly = true))
        assertTrue(web.matchesFilter(pkg, null, extensionsOnly = true))
        assertFalse(web.copy(pkg = "other.app").matchesFilter(pkg, null, extensionsOnly = true))
        assertFalse(web.copy(category = "Call", ruleId = "my-rule").matchesFilter(pkg, null, extensionsOnly = true))
    }
}
