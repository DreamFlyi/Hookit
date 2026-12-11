package com.dreamfly.hookit.ui

import com.dreamfly.hookit.control.InstalledApp
import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.HookAction
import com.dreamfly.hookit.core.MethodQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomAppDirectoryTest {
    private fun app(pkg: String, label: String, system: Boolean = false) = InstalledApp(pkg, label, "", 1, system)
    private val clock = app("org.example.clock", "时钟", true)
    private val maps = app("org.example.maps", "地图")
    private val note = app("org.example.note", "笔记")
    private val recorder = app("org.example.recorder", "录音机")
    private val obsolete = app("org.example.old", "已卸载").copy(installed = false)
    private val apps = listOf(clock, maps, note, recorder, obsolete)
    private val configured = setOf(clock.packageName, note.packageName, obsolete.packageName)
    private val scoped = setOf(recorder.packageName)

    @Test fun categoriesKeepInstalledAppsAndNeverDuplicateConfiguredRows() {
        val users = appDirectory(apps, configured, scoped, DirectoryFilter.USER, "")
        assertEquals(listOf(note), users.configured)
        assertEquals(listOf(recorder, maps), users.remaining)
        assertEquals(listOf(clock), appDirectory(apps, configured, scoped, DirectoryFilter.SYSTEM, "").configured)
        val selected = appDirectory(apps, configured, scoped, DirectoryFilter.CONFIGURED, "")
        assertEquals(listOf(clock, note), selected.configured)
        assertTrue(selected.remaining.isEmpty())
    }

    @Test fun blankAppLabelsUseThePackageAsAReadableAccessibleFallback() {
        assertEquals("org.example.maps", maps.copy(label = "   ").directoryLabel)
        assertEquals("地图", maps.directoryLabel)
    }

    @Test fun searchMatchesTheNameOrPackageInTheCurrentCategory() {
        assertEquals(listOf(note), appDirectory(apps, configured, scoped, DirectoryFilter.USER, "  .NOTE  ").configured)
        assertEquals(listOf(recorder), appDirectory(apps, configured, scoped, DirectoryFilter.USER, "录").remaining)
        assertTrue(appDirectory(apps, configured, scoped, DirectoryFilter.SYSTEM, "录").isEmpty)
    }

    @Test fun localeAwareRepositoryOrderIsPreservedWithinScopeGroups() {
        // Chinese collation is supplied by the repository; do not reorder these by raw Unicode.
        val original = listOf(recorder, maps, note)
        assertEquals(original, appDirectory(original, emptySet(), emptySet(), DirectoryFilter.USER, "  ").remaining)
    }

    private val first = AppRule("custom-a", "Record", true, 50,
        MethodQuery("example.Demo", "onStart", "void", emptyList()), HookAction.OBSERVE,
        descriptor = "Lexample/Demo;->onStart()V")
    private val second = first.copy(id = "custom-b", name = "Next", enabled = false, descriptor = null)
    private val preset = first.copy(id = "preset-a", presetId = "preset-default")
    private val rules = listOf(first, second, preset)

    @Test fun ruleFiltersNeverIncludePresetsAndCanCombineWithAQuery() {
        assertEquals(listOf(first, second), filterDirectoryRules(rules, "  START ", RuleFilter.ALL))
        assertEquals(listOf(first), filterDirectoryRules(rules, "LEXAMPLE/", RuleFilter.ENABLED))
        assertEquals(listOf(second), filterDirectoryRules(rules, "example.demo", RuleFilter.DISABLED))
        assertEquals(listOf(second), filterDirectoryRules(rules, "", RuleFilter.INCOMPLETE))
        assertTrue(filterDirectoryRules(rules, "absent", RuleFilter.ALL).isEmpty())
    }
}
