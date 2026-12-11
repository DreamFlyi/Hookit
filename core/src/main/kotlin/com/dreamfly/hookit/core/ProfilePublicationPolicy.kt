package com.dreamfly.hookit.core

/** Publishing an unresolved profile revokes old hooks; it does not make the profile installable. */
object ProfilePublicationPolicy {
    fun fingerprintMatches(profile: AppProfile, verify: (Fingerprint) -> Boolean): Boolean {
        if (profile.forcePresets) return true
        // The runtime keeps ordinary profiles without a fingerprint in STALE and installs no rules.
        val fingerprint = profile.fingerprint ?: return true
        return verify(fingerprint)
    }
}
