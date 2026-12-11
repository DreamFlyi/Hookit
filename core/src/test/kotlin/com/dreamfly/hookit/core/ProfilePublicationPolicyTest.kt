package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class ProfilePublicationPolicyTest {
    private val profile = requireNotNull(PresetCatalog.defaults("com.tencent.androidqqmail"))
    private val fingerprint = Fingerprint(profile.packageName, 0, 123,
        listOf("a".repeat(64)), listOf(CodeSource("base", "b".repeat(64))))

    @Test fun disablingForcePublishesAStaleSnapshotWithoutCheckingTheHost() {
        val forced = AdaptationPolicy.forced(profile.copy(forcePresets = true))
        val suspended = forced.copy(forcePresets = false, fingerprint = null,
            rules = forced.rules.map { it.copy(descriptor = null) })
        val wire = ProfileCodec.encode(suspended)
        assertEquals(suspended, ProfileCodec.decode(wire))
        assertTrue(ProfilePublicationPolicy.fingerprintMatches(suspended) { error("A pause must not inspect the host") })
        assertFalse(suspended.forcePresets)
        assertNull(suspended.fingerprint)
        assertFalse(suspended.adapted)
        assertTrue(suspended.rules.none { it.descriptor != null })
    }

    @Test fun ordinaryAdaptedProfilesStillRequireTheirExactHostFingerprint() {
        val adapted = profile.copy(fingerprint = fingerprint)
        var received: Fingerprint? = null
        assertFalse(ProfilePublicationPolicy.fingerprintMatches(adapted) { received = it; false })
        assertEquals(fingerprint, received)
        assertTrue(ProfilePublicationPolicy.fingerprintMatches(adapted) { it == fingerprint })
    }

    @Test fun publishingOrdinaryUnadaptedProfilesDoesNotMarkThemAdapted() {
        assertTrue(ProfilePublicationPolicy.fingerprintMatches(profile) { error("No fingerprint was supplied") })
        assertFalse(profile.forcePresets)
        assertFalse(profile.adapted)
    }

    @Test fun forceBypassesFingerprintChecksEvenWhenAnOldFingerprintIsPresent() {
        assertTrue(ProfilePublicationPolicy.fingerprintMatches(profile.copy(forcePresets = true, fingerprint = fingerprint)) {
            error("Forced profiles must not inspect the host")
        })
    }
}
