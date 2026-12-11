package com.dreamfly.hookit.ui

import android.content.SharedPreferences
import com.dreamfly.hookit.adapter.miuix.AccentColor
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class AccentPreferenceTest {
    @Test fun customColorSurvivesReopeningAndResetActuallyRemovesTheKey() {
        val file = PreferenceFile()
        val first = AccentPreference()
        first.attach(file.prefs)
        assertTrue(first.ready)
        assertEquals(AccentColor.DEFAULT, first.rgb)
        first.select(0)
        assertEquals(mapOf("manager-accent-rgb" to 0), file.values)
        first.detach()

        val reopened = AccentPreference()
        reopened.attach(file.prefs)
        assertEquals(0, reopened.rgb) // Black is a valid choice, not an unset sentinel.
        reopened.select(AccentColor.DEFAULT)
        assertTrue(file.values.isEmpty())
        assertEquals(AccentColor.DEFAULT, reopened.rgb)
        reopened.detach()
        assertFalse(reopened.ready)
    }

    @Test fun damagedStorageFallsBackAndInvalidSelectionsDoNotGetWritten() {
        for (invalid in listOf(-1, 0x1000000, "invalid")) {
            val file = PreferenceFile()
            file.values["manager-accent-rgb"] = invalid
            val model = AccentPreference()
            model.attach(file.prefs)
            assertEquals(AccentColor.DEFAULT, model.rgb)
            model.select(-1)
            assertEquals(invalid, file.values["manager-accent-rgb"])
            model.select(0x24436F)
            assertEquals(0x24436F, file.values["manager-accent-rgb"])
            model.detach()
        }
    }

    @Test fun liveWindowsShareChangesAndDetachedWindowsStopObserving() {
        val file = PreferenceFile()
        val manager = AccentPreference().apply { attach(file.prefs) }
        val reader = AccentPreference().apply { attach(file.prefs) }
        manager.select(0xAA3344)
        assertEquals(manager.rgb, reader.rgb)
        reader.detach()
        manager.select(0xAABBCC)
        assertEquals(0xAA3344, reader.rgb)
        manager.detach()
    }

    /** In-memory double for the SharedPreferences operations the UI actually uses.
     * Edits are private to each editor until apply; unexpected platform calls fail the test. */
    private class PreferenceFile {
        val values = mutableMapOf<String, Any>()
        private val observers = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
        val prefs: SharedPreferences = stub { method, args ->
            when (method) {
                "getInt" -> (values[args[0] as String] ?: args[1]) as Int
                "registerOnSharedPreferenceChangeListener" -> {
                    observers += args[0] as SharedPreferences.OnSharedPreferenceChangeListener; null
                }
                "unregisterOnSharedPreferenceChangeListener" -> {
                    observers -= args[0] as SharedPreferences.OnSharedPreferenceChangeListener; null
                }
                "edit" -> newEditor()
                else -> error(method)
            }
        }

        private fun newEditor(): SharedPreferences.Editor {
            val pending = mutableMapOf<String, Int?>()
            lateinit var editor: SharedPreferences.Editor
            editor = stub { method, args ->
                when (method) {
                    "putInt" -> editor.also { pending[args[0] as String] = args[1] as Int }
                    "remove" -> editor.also { pending[args[0] as String] = null }
                    "apply" -> {
                        for ((key, value) in pending) {
                            if (value == null) values.remove(key) else values[key] = value
                            observers.toList().forEach { it.onSharedPreferenceChanged(prefs, key) }
                        }
                        null
                    }
                    else -> error(method)
                }
            }
            return editor
        }
    }
}

private inline fun <reified T : Any> stub(crossinline handle: (String, Array<out Any?>) -> Any?): T =
    checkNotNull(T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        handle(method.name, args ?: emptyArray())
    }))
