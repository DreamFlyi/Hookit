package com.dreamfly.hookit.ui

import com.dreamfly.hookit.control.InstalledApp
import java.util.Locale

internal fun stealthAppEntries(apps: List<InstalledApp>, blacklist: Set<String>, search: String = "",
    filter: Int = 1): List<InstalledApp> {
    val installed = apps.mapTo(HashSet()) { it.packageName }
    val missing = (blacklist - installed).map { InstalledApp(it, it, "", 0, false, installed = false) }
    return (apps + missing).filter {
        when (filter) {
            0 -> !it.system || it.packageName in blacklist
            2 -> it.packageName in blacklist
            else -> true
        }
    }.sortedWith(compareByDescending<InstalledApp> { it.packageName in blacklist }
        .thenBy { it.label.lowercase(Locale.ROOT) }.thenBy { it.packageName }).matchingApps(search)
}
