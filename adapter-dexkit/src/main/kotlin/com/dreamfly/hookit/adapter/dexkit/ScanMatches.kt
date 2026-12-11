package com.dreamfly.hookit.adapter.dexkit

/** All candidates passed the same reviewed policy; spelling is not a tie breaker. */
internal class ScanMatches {
    private val matches = linkedSetOf<String>()
    fun needs(): Boolean = matches.size < 2
    fun add(descriptor: String) {
        if (matches.size < 2) matches.add(descriptor)
    }
    fun candidates(): List<String> = matches.toList()
}
