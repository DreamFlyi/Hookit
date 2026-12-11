package com.dreamfly.hookit.ui

import com.dreamfly.hookit.control.InstalledApp
import org.junit.Assert.*
import org.junit.Test

class StealthAppListTest {
    private val installed = InstalledApp("example.installed", "Target", "1", 1, false)

    @Test fun uninstalledAndManualEntriesRemainVisibleForRemoval() {
        val entries = stealthAppEntries(listOf(installed), setOf("example.removed"), "")
        assertEquals(listOf("example.removed", installed.packageName), entries.map { it.packageName })
        assertFalse(entries.first().installed)
    }

    @Test fun installedBlacklistedEntryIsNotDuplicated() {
        assertEquals(listOf(installed), stealthAppEntries(listOf(installed), setOf(installed.packageName), ""))
    }

    @Test fun searchIncludesMissingPackagesAndInstalledLabels() {
        assertEquals("example.removed", stealthAppEntries(listOf(installed), setOf("example.removed"), "REMOVED").single().packageName)
        assertEquals(installed, stealthAppEntries(listOf(installed), emptySet(), "target").single())
        assertTrue(stealthAppEntries(listOf(installed), emptySet(), "none").isEmpty())
    }

    @Test fun selectedFilterShowsListMembershipIncludingMissingAndSystemApps() {
        val system = InstalledApp("example.system", "System", "1", 1, true)
        val selected = setOf(system.packageName, "example.removed")
        val entries = stealthAppEntries(listOf(installed, system), selected, "", filter = 2)
        assertEquals(selected, entries.map { it.packageName }.toSet())
        assertTrue(stealthAppEntries(listOf(installed, system), emptySet(), "", filter = 2).isEmpty())
    }

    @Test fun userFilterKeepsSelectedSystemAppsAvailableForRemoval() {
        val selected = InstalledApp("example.selected", "Selected system", "1", 1, true)
        val other = InstalledApp("example.other", "Other system", "1", 1, true)
        val entries = stealthAppEntries(listOf(installed, selected, other), setOf(selected.packageName), "", filter = 0)
        assertEquals(listOf(selected, installed), entries)
        assertEquals(listOf(other, selected, installed),
            stealthAppEntries(listOf(installed, selected, other), emptySet(), "", filter = 1))
    }
}
