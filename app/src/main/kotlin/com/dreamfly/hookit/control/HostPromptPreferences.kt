package com.dreamfly.hookit.control

import android.content.SharedPreferences
import com.dreamfly.hookit.core.GlobalStealthSettings

/** Package-scoped reminder preference only; it never changes a profile or its verification. */
internal class HostPromptPreferences(private val prefs: SharedPreferences) {
    fun suppressed(): Set<String> = synchronized(prefs) { decode(prefs.all) }

    fun setSuppressed(pkg: String, suppressed: Boolean) {
        require(pkg.matches(GlobalStealthSettings.PACKAGE_NAME)) { "应用包名无效" }
        commitStoredText(prefs, "$PREFIX$pkg", if (suppressed) "1" else null)
    }

    companion object {
        private const val PREFIX = "host-adaptation-suppressed:"
        fun decode(values: Map<String, *>): Set<String> = values.entries.asSequence()
            .filter { (key, value) -> key.startsWith(PREFIX) && value == "1" }
            .map { it.key.removePrefix(PREFIX) }
            .filter { it.matches(GlobalStealthSettings.PACKAGE_NAME) }
            .toSet()
    }
}
