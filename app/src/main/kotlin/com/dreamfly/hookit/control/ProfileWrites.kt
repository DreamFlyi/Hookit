package com.dreamfly.hookit.control

import com.dreamfly.hookit.core.AppProfile

/** Main-thread confirmations arrive in the same order as the single writer's disk writes. */
internal class ProfileWrites(initial: Map<String, AppProfile>) {
    private val committed = initial.toMutableMap()

    fun complete(current: Map<String, AppProfile>, written: AppProfile, success: Boolean): Map<String, AppProfile> {
        val pkg = written.packageName
        if (success) {
            committed[pkg] = written
            return current
        }
        // An obsolete failure must not undo a newer edit. A current failure rolls back to the
        // last confirmed disk state, including when several consecutive optimistic writes fail.
        if (current[pkg]?.revision != written.revision) return current
        val durable = committed[pkg]
        return if (durable == null) current - pkg else current + (pkg to durable)
    }
}
