package com.dreamfly.hookit.ui

internal enum class Destination {
    HOME, PRESETS, CUSTOM, SETTINGS,
    APP, CUSTOM_APP, CUSTOM_RULES, RULE, ADVANCED, APP_ADVANCED, THEME, DUMP_EXPORT, STEALTH, LOGS, CUSTOM_LOGS,
    CONFIGURATION,
    EXTENSIONS, EXTENSION_LOGS, PATCH_ENTRIES, ABOUT, COMPONENTS;

    val parent: Destination?
        get() = when (this) {
            COMPONENTS -> ABOUT
            CONFIGURATION -> SETTINGS
            RULE -> CUSTOM_RULES
            CUSTOM_RULES, ADVANCED, CUSTOM_LOGS, EXTENSIONS -> CUSTOM_APP
            EXTENSION_LOGS, PATCH_ENTRIES -> EXTENSIONS
            APP_ADVANCED -> APP
            else -> null
        }

    fun backTarget(ruleId: String?): Destination? =
        if (this == CUSTOM_LOGS && ruleId != null) CUSTOM_RULES else parent

    /** The tab pager is at depth zero. Rule logs can be opened from two different parents. */
    fun detailDepth(ruleId: String?): Int = 1 + (backTarget(ruleId)?.detailDepth(ruleId) ?: 0)

    val scopedToApp: Boolean get() = when (this) {
        APP, CUSTOM_APP, CUSTOM_RULES, RULE, ADVANCED, APP_ADVANCED, CUSTOM_LOGS,
        EXTENSIONS, EXTENSION_LOGS, PATCH_ENTRIES -> true
        else -> false
    }

    val transientEditor: Boolean get() = this in setOf(RULE, ADVANCED, APP_ADVANCED)

    fun stateKey(packageName: String?, editorSession: Int, ruleId: String? = null): String = when (this) {
        RULE, ADVANCED, APP_ADVANCED -> "$name:$packageName:$editorSession"
        CUSTOM_LOGS -> "$name:$packageName:$ruleId"
        APP, CUSTOM_APP, CUSTOM_RULES, EXTENSIONS, EXTENSION_LOGS, PATCH_ENTRIES -> "$name:$packageName"
        else -> name
    }

    companion object {
        fun tab(index: Int): Destination = when (index) {
            1 -> PRESETS
            2 -> CUSTOM
            3 -> SETTINGS
            else -> HOME
        }
    }
}
