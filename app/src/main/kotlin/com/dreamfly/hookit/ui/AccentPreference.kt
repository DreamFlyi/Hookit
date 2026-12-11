package com.dreamfly.hookit.ui

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.dreamfly.hookit.adapter.miuix.AccentColor
import com.dreamfly.hookit.control.LocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

private const val ACCENT_KEY = "manager-accent-rgb"

/** Same manager-private preference file as appearance. No profile/host setting is changed. */
@Stable
internal class AccentPreference {

    var rgb by mutableIntStateOf(AccentColor.DEFAULT)
        private set
    var ready by mutableStateOf(false)
        private set

    private var prefs: SharedPreferences? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
        if (key == ACCENT_KEY || key == null) read(store)
    }

    private fun read(store: SharedPreferences) {
        rgb = try {
            store.getInt(ACCENT_KEY, AccentColor.DEFAULT).takeIf(AccentColor::valid) ?: AccentColor.DEFAULT
        } catch (_: ClassCastException) { AccentColor.DEFAULT }
    }

    fun attach(store: SharedPreferences) {
        prefs = store
        store.registerOnSharedPreferenceChangeListener(listener)
        read(store)
        ready = true
    }

    fun detach() {
        prefs?.unregisterOnSharedPreferenceChangeListener(listener)
        prefs = null
        ready = false
    }

    fun select(value: Int) {
        val store = prefs ?: return
        if (!AccentColor.valid(value)) return
        val editor = store.edit()
        if (value == AccentColor.DEFAULT) editor.remove(ACCENT_KEY) else editor.putInt(ACCENT_KEY, value)
        editor.apply()
        rgb = value
    }
}

@Composable
internal fun rememberAccentPreference(): AccentPreference {
    val context = LocalContext.current.applicationContext
    val model = remember(context) { AccentPreference() }
    LaunchedEffect(model) {
        val prefs = withContext(Dispatchers.IO) {
            // SharedPreferences waits for its initial file read on first access.
            LocalStore(context).prefs.also { it.contains(ACCENT_KEY) }
        }
        model.attach(prefs)
        try { awaitCancellation() } finally { model.detach() }
    }
    return model
}
