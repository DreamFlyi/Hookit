package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class StealthViewFeatureTest {
    @Test fun loaderStatisticsAreOptionalButParticipateInJavaReconciliation() {
        val feature = StealthFeature.FILTER_CLASS_LOADER_COUNTS
        assertFalse(feature in StealthFeature.proactiveDefaults)
        assertTrue(feature in StealthFeature.javaHookFeatures)
        assertTrue(StealthPolicy(setOf(feature)).filterClassLoaderCounts)
        assertTrue(StealthPolicy(setOf(feature)).hardening)
        assertEquals(0, StealthPolicy(setOf(feature)).nativeMask)
        val global = GlobalStealthSettings(features = setOf(feature))
        assertEquals(global, GlobalStealthCodec.decode(GlobalStealthCodec.encode(global)))
    }
}
