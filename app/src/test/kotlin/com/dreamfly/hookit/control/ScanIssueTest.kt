package com.dreamfly.hookit.control

import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.HookAction
import com.dreamfly.hookit.core.MethodQuery
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanIssueTest {
    private val preset = AppRule("preset", "预设", enabled = true,
        query = MethodQuery("example.Target", "run"), presetId = "preset")

    @Test fun unrelatedDescriptorsDoNotTurnZeroPresetMatchesIntoSuccess() {
        val disabled = preset.copy(id = "disabled", presetId = "disabled", enabled = false, descriptor = "Lexample/Target;->run()V")
        val custom = preset.copy(id = "custom", presetId = null, descriptor = "Lexample/Target;->run()V")
        val issue = requireNotNull(scanIssue(listOf(preset, disabled, custom), mapOf(preset.id to "匹配到多个方法")))
        assertTrue(issue.failed)
        assertTrue(issue.detail.contains("已保留原适配配置"))
        assertTrue(issue.detail.contains("匹配到多个方法"))
    }

    @Test fun partialScansKeepTheirResults() {
        val located = preset.copy(id = "located", presetId = "located", descriptor = "Lexample/Target;->run()V")
        val issue = requireNotNull(scanIssue(listOf(preset, located), emptyMap()))
        assertFalse(issue.failed)
        assertTrue(issue.detail.contains("1 项未适配"))
    }

    @Test fun auxiliaryAndDisabledRulesDoNotRequireScanResults() {
        val auxiliary = preset.copy(id = "aux", presetId = "aux", action = HookAction.PRESET_AUX)
        assertNull(scanIssue(listOf(auxiliary, preset.copy(enabled = false)), emptyMap()))
    }

    @Test fun anIncompleteRuntimeDumpExplainsThatItsBusinessImagesAreMissing() {
        val issue = requireNotNull(scanIssue(listOf(preset), emptyMap(), runtimeDump = true))
        assertTrue(issue.failed)
        assertTrue(issue.detail.contains("业务 DEX 未提取完整"))
        assertTrue(issue.detail.contains("内存映射扫描"))
    }
}
