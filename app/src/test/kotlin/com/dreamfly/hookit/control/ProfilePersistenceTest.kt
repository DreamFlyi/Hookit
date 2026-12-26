package com.dreamfly.hookit.control

import android.content.SharedPreferences
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.ProfileCodec
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class ProfilePersistenceTest {
    private val initial = AppProfile("example.target", revision = 1)

    @Test fun migrationsAdvanceTheSavedRevisionEvenAfterClockRollback() {
        assertEquals(301L, nextProfileRevision(now = 100L, last = 200L, after = 300L))
        assertEquals(301L, nextProfileRevision(now = 100L, last = 300L, after = 200L))
        assertEquals(400L, nextProfileRevision(now = 400L, last = 200L, after = 300L))
    }

    @Test fun consecutiveFailedEditsRestoreTheLastDurableProfile() {
        val writes = ProfileWrites(mapOf(initial.packageName to initial))
        val first = initial.copy(revision = 2, diagnostics = false)
        val second = first.copy(revision = 3, delayMs = 500)
        var visible = mapOf(second.packageName to second)
        visible = writes.complete(visible, first, false)
        assertEquals(second, visible[initial.packageName])
        visible = writes.complete(visible, second, false)
        assertEquals(initial, visible[initial.packageName])
    }

    @Test fun failedNewerEditRestoresAnEarlierSuccessfulEdit() {
        val writes = ProfileWrites(mapOf(initial.packageName to initial))
        val first = initial.copy(revision = 2, diagnostics = false)
        val second = first.copy(revision = 3, delayMs = 500)
        var visible = mapOf(second.packageName to second)
        visible = writes.complete(visible, first, true)
        assertEquals(second, visible[initial.packageName])
        visible = writes.complete(visible, second, false)
        assertEquals(first, visible[initial.packageName])
    }

    @Test fun failedCreationDoesNotLeaveAnUnpersistedProfile() {
        val writes = ProfileWrites(emptyMap())
        val latest = initial.copy(revision = 2)
        var visible = mapOf(latest.packageName to latest)
        visible = writes.complete(visible, initial, false)
        visible = writes.complete(visible, latest, false)
        assertTrue(visible.isEmpty())
    }

    @Test fun storedProfilesPreserveRecordsAndIgnoreUnrelatedPreferences() {
        val decoded = decodeStoredProfiles(mapOf("profile:${initial.packageName}" to ProfileCodec.encode(initial), "appearance" to "SYSTEM"))
        assertEquals(mapOf(initial.packageName to initial), decoded)
    }

    @Test fun damagedProfilesFailInsteadOfDisappearing() {
        listOf<Any>("broken", 123, ProfileCodec.encode(initial.copy(packageName = "example.other"))).forEach { damaged ->
            val error = assertThrows(IllegalStateException::class.java) {
                decodeStoredProfiles(mapOf("profile:${initial.packageName}" to damaged))
            }
            assertTrue(error.message.orEmpty().contains(initial.packageName))
        }
    }

    @Test fun individualProfileReadsRejectAnotherPackagesValidPayload() {
        val encoded = ProfileCodec.encode(initial.copy(packageName = "example.other"))
        val error = assertThrows(IllegalStateException::class.java) {
            decodeStoredProfile(initial.packageName, encoded)
        }
        assertTrue(error.message.orEmpty().contains(initial.packageName))
        assertTrue(error.cause is IllegalArgumentException)
    }

    @Test fun individualProfileReadsAgreeWithStartupDecoding() {
        val encoded = ProfileCodec.encode(initial)
        assertEquals(initial, decodeStoredProfile(initial.packageName, encoded))
        assertEquals(decodeStoredProfile(initial.packageName, encoded),
            decodeStoredProfiles(mapOf("profile:${initial.packageName}" to encoded))[initial.packageName])
    }

    @Test fun failedCommitRestoresThePreviousInMemoryAndDiskValue() {
        val prefs = FailingPreferences(mutableMapOf("profile" to "old"), false, true)
        assertThrows(IllegalStateException::class.java) { commitStoredText(prefs, "profile", "new") }
        assertEquals("old", prefs.getString("profile", null))
        assertEquals("old", prefs.disk["profile"])
    }

    @Test fun failedCreationRemovesTheUncommittedInMemoryValue() {
        val prefs = FailingPreferences(mutableMapOf(), false, true)
        assertThrows(IllegalStateException::class.java) { commitStoredText(prefs, "profile", "new") }
        assertFalse(prefs.contains("profile"))
        assertFalse(prefs.disk.containsKey("profile"))
    }

    @Test fun failedDirectoryRemovalRestoresThePersistedSelection() {
        val prefs = FailingPreferences(mutableMapOf("dumpExportTree" to "content://old"), false, true)
        assertThrows(IllegalStateException::class.java) { commitStoredText(prefs, "dumpExportTree", null) }
        assertEquals("content://old", readStoredText(prefs, "dumpExportTree"))
        assertEquals("content://old", prefs.disk["dumpExportTree"])
    }

    @Test fun successfulDirectoryRemovalClearsMemoryAndDisk() {
        val prefs = FailingPreferences(mutableMapOf("dumpExportTree" to "content://old"), true)
        commitStoredText(prefs, "dumpExportTree", null)
        assertNull(readStoredText(prefs, "dumpExportTree"))
        assertFalse(prefs.disk.containsKey("dumpExportTree"))
    }

    @Test fun hostReminderSuppressionSurvivesStoreReopeningAndHasAnExplicitReset() {
        val prefs = FailingPreferences(mutableMapOf("profile:example.target" to ProfileCodec.encode(initial)), true, true)
        HostPromptPreferences(prefs).setSuppressed("example.target", true)
        assertEquals(setOf("example.target"), HostPromptPreferences(prefs).suppressed())
        assertEquals(ProfileCodec.encode(initial), prefs.disk["profile:example.target"])
        HostPromptPreferences(prefs).setSuppressed("example.target", false)
        assertTrue(HostPromptPreferences(prefs).suppressed().isEmpty())
        assertFalse(prefs.disk.containsKey("host-adaptation-suppressed:example.target"))
    }

    @Test fun failedReminderSuppressionDoesNotClaimTheChoiceWasSaved() {
        val prefs = FailingPreferences(mutableMapOf(), false, true)
        assertThrows(IllegalStateException::class.java) {
            HostPromptPreferences(prefs).setSuppressed("example.target", true)
        }
        assertTrue(HostPromptPreferences(prefs).suppressed().isEmpty())
        assertTrue(prefs.disk.isEmpty())
    }

    @Test fun failedReminderResetKeepsThePreviousDurableSuppression() {
        val key = "host-adaptation-suppressed:example.target"
        val prefs = FailingPreferences(mutableMapOf(key to "1"), false, true)
        assertThrows(IllegalStateException::class.java) {
            HostPromptPreferences(prefs).setSuppressed("example.target", false)
        }
        assertEquals(setOf("example.target"), HostPromptPreferences(prefs).suppressed())
        assertEquals("1", prefs.disk[key])
    }

    @Test fun reminderPreferencesIgnoreDamagedOrUnrelatedValues() {
        assertEquals(setOf("example.target"), HostPromptPreferences.decode(mapOf(
            "host-adaptation-suppressed:example.target" to "1",
            "host-adaptation-suppressed:example.other" to true,
            "host-adaptation-suppressed:example..broken" to "1",
            "host-adaptation-suppressed:example.no" to "0",
            "profile:example.target" to "1",
        )))
        val prefs = FailingPreferences(mutableMapOf())
        assertThrows(IllegalArgumentException::class.java) {
            HostPromptPreferences(prefs).setSuppressed("example..broken", true)
        }
        assertTrue(prefs.disk.isEmpty())
    }

    @Test fun aFailedRollbackStillRestoresMemoryAndExplicitlyReportsTheDiskFailure() {
        val prefs = FailingPreferences(mutableMapOf("profile" to "old"), false, false)
        val failure = assertThrows(IllegalStateException::class.java) { commitStoredText(prefs, "profile", "new") }
        assertEquals("old", prefs.getString("profile", null))
        assertTrue(failure.message.orEmpty().contains("无法确认"))
    }

    @Test fun concurrentReadersWaitForTheFailedWriteToRollBack() {
        val prefs = FailingPreferences(mutableMapOf("profile" to "old"), false, true)
        val writing = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        prefs.beforeCommit = {
            writing.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
        }
        val workers = Executors.newFixedThreadPool(2)
        try {
            val write = workers.submit {
                assertThrows(IllegalStateException::class.java) { commitStoredText(prefs, "profile", "new") }
            }
            assertTrue(writing.await(5, TimeUnit.SECONDS))
            val read = workers.submit<String?> {
                reading.countDown()
                readStoredText(prefs, "profile")
            }
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { read.get(100, TimeUnit.MILLISECONDS) }
            resume.countDown()
            write.get(5, TimeUnit.SECONDS)
            assertEquals("old", read.get(5, TimeUnit.SECONDS))
        } finally {
            resume.countDown()
            workers.shutdownNow()
        }
    }

    /** Models Android's commitToMemory-before-writeToDisk ordering, including failed disk writes. */
    private class FailingPreferences(private val values: MutableMap<String, String>, vararg outcomes: Boolean) : SharedPreferences {
        val disk = values.toMutableMap()
        var beforeCommit: (() -> Unit)? = null
        private val commits = ArrayDeque(outcomes.toList())
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] ?: defValue
        override fun contains(key: String?) = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, String?>()
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { pending[requireNotNull(key)] = value }
            override fun remove(key: String?): SharedPreferences.Editor = putString(key, null)
            override fun commit(): Boolean {
                pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                beforeCommit?.invoke()
                val success = commits.removeFirst()
                if (success) { disk.clear(); disk.putAll(values) }
                return success
            }
            override fun apply() { commit() }
            override fun clear(): SharedPreferences.Editor = apply { values.keys.forEach { pending[it] = null } }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = error("unused")
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = error("unused")
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = error("unused")
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = error("unused")
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = error("unused")
        }
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = error("unused")
        override fun getInt(key: String?, defValue: Int): Int = error("unused")
        override fun getLong(key: String?, defValue: Long): Long = error("unused")
        override fun getFloat(key: String?, defValue: Float): Float = error("unused")
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = error("unused")
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
