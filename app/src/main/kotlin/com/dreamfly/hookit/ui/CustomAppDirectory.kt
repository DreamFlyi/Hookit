package com.dreamfly.hookit.ui

import com.dreamfly.hookit.control.InstalledApp
import com.dreamfly.hookit.core.AppRule

internal val InstalledApp.directoryLabel: String get() = label.ifBlank { packageName }

internal enum class DirectoryFilter { USER, SYSTEM, CONFIGURED }

internal data class AppDirectory(
    val configured: List<InstalledApp>,
    val remaining: List<InstalledApp>,
) {
    val isEmpty: Boolean get() = configured.isEmpty() && remaining.isEmpty()

    fun matching(search: String): AppDirectory =
        if (search.isBlank()) this else AppDirectory(configured.matchingApps(search), remaining.matchingApps(search))
}

internal fun List<InstalledApp>.matchingApps(search: String): List<InstalledApp> {
    val query = search.trim()
    if (query.isEmpty()) return this
    return filter { it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
}

/** Keep the repository's locale-aware order inside each group; no package lookups while typing. */
internal fun appDirectory(
    apps: List<InstalledApp>,
    configuredPackages: Set<String>,
    scopedPackages: Set<String>,
    filter: DirectoryFilter,
    search: String = "",
): AppDirectory {
    val (configured, remaining) = apps.filter { app ->
        app.installed && when (filter) {
            DirectoryFilter.USER -> !app.system
            DirectoryFilter.SYSTEM -> app.system
            DirectoryFilter.CONFIGURED -> app.packageName in configuredPackages
        }
    }.partition { it.packageName in configuredPackages }
    fun List<InstalledApp>.scopedFirst(): List<InstalledApp> {
        if (size < 2 || scopedPackages.isEmpty()) return this
        val (scoped, other) = partition { it.packageName in scopedPackages }
        return scoped + other
    }
    return AppDirectory(configured.scopedFirst(), remaining.scopedFirst()).matching(search)
}

internal enum class RuleFilter { ALL, ENABLED, DISABLED, INCOMPLETE }

internal fun filterDirectoryRules(rules: List<AppRule>, search: String, filter: RuleFilter): List<AppRule> {
    val query = search.trim()
    return rules.filter { rule ->
        rule.presetId == null && when (filter) {
            RuleFilter.ALL -> true
            RuleFilter.ENABLED -> rule.enabled
            RuleFilter.DISABLED -> !rule.enabled
            RuleFilter.INCOMPLETE -> rule.descriptor == null
        } && (query.isEmpty() || rule.name.contains(query, true) ||
            rule.query.className.contains(query, true) || rule.query.methodName.contains(query, true) ||
            rule.descriptor?.contains(query, true) == true)
    }
}
