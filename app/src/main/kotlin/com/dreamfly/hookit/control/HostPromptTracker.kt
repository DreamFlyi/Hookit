package com.dreamfly.hookit.control

/** Ignoring retires one process session; persistent suppression is kept in separate preferences. */
internal class HostPromptTracker {
    private val shown = mutableMapOf<String, String>()
    private val offered = mutableMapOf<String, String>()
    private val ignored = mutableSetOf<String>()
    fun pending(pkg: String, session: String, suppressed: Set<String> = emptySet()) =
        pkg !in suppressed && pkg !in ignored && shown[pkg] != session
    fun acknowledge(pkg: String, session: String) { shown[pkg] = session }
    fun ignore(pkg: String) { ignored += pkg }
    fun offered(pkg: String, session: String) { offered[pkg] = session }
    fun mayPrepare(pkg: String, suppressed: Set<String> = emptySet()) = pkg !in suppressed &&
        pkg !in ignored &&
        (shown[pkg] == null || shown[pkg] != offered[pkg])
    fun remove(pkg: String) {
        shown.remove(pkg)
        ignored.remove(pkg)
    }
}
