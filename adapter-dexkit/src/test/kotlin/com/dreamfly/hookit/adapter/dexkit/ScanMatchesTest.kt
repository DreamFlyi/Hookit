package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.AdaptationPolicy
import org.junit.Assert.*
import org.junit.Test

class ScanMatchesTest {
    @Test fun anOldNameInALaterDexCannotOverrideTwoAnchoredCandidates() {
        val matches = ScanMatches()
        matches.add("Lhost/New;->a()Z")
        matches.add("Lhost/New;->b()Z")
        matches.add("Lhost/Old;->oldName()Z")
        assertNull(AdaptationPolicy.selectUnique(matches.candidates()))
    }
    @Test fun duplicateDescriptorsAcrossImagesStayUniqueButAmbiguityIsRetained() {
        val matches = ScanMatches()
        repeat(512) { matches.add("one") }
        assertEquals(listOf("one"), matches.candidates())
        assertTrue(matches.needs())
        matches.add("two"); matches.add("three")
        assertEquals(listOf("one", "two"), matches.candidates())
        assertFalse(matches.needs())
    }
    @Test fun changingInputOrderCannotTurnAnAmbiguousRoleIntoASuccess() {
        for (candidates in listOf(listOf("old", "renamed"), listOf("renamed", "old"))) {
            val matches = ScanMatches()
            candidates.forEach(matches::add)
            assertNull(AdaptationPolicy.selectUnique(matches.candidates()))
        }
    }
}
