package com.dreamfly.hookit.control

/** A deferred request is not acknowledged until a host window has actually been assigned. */
internal class HostPromptTracker {
    private val shown = mutableMapOf<String, String>()
    fun pending(pkg: String, session: String) = shown[pkg] != session
    fun acknowledge(pkg: String, session: String) { shown[pkg] = session }
    fun remove(pkg: String) { shown.remove(pkg) }
}
