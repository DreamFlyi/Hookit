package com.dreamfly.hookit.control

import org.junit.Assert.*
import org.junit.Test

class HostPromptTrackerTest {
    @Test fun aQueuedPromptRemainsPendingUntilAWindowIsAssigned() {
        val tracker = HostPromptTracker()
        assertTrue(tracker.pending("music", "process-1"))
        assertTrue(tracker.pending("music", "process-1"))
        tracker.acknowledge("music", "process-1")
        assertFalse(tracker.pending("music", "process-1"))
    }

    @Test fun restartingAnUnadaptedHostCanPromptAgain() {
        val tracker = HostPromptTracker()
        tracker.acknowledge("music", "process-1")
        assertTrue(tracker.pending("music", "process-2"))
        assertTrue(tracker.pending("mail", "process-1"))
        tracker.remove("music")
        assertTrue(tracker.pending("music", "process-1"))
    }

    @Test fun suppressionAppliesAcrossProcessesAndDoesNotChangeOtherPackages() {
        val tracker = HostPromptTracker()
        val suppressed = setOf("music")
        assertFalse(tracker.pending("music", "process-1", suppressed))
        assertFalse(tracker.pending("music", "process-2", suppressed))
        assertTrue(tracker.pending("mail", "process-1", suppressed))
        assertTrue(tracker.pending("music", "process-1", emptySet()))
    }

    @Test fun ignoringKeepsTheCurrentSessionQuietUntilExplicitlyReset() {
        val tracker = HostPromptTracker()
        tracker.offered("music", "process-1")
        tracker.acknowledge("music", "process-1")
        assertFalse(tracker.pending("music", "process-1"))
        assertFalse(tracker.mayPrepare("music"))
        assertTrue(tracker.pending("music", "process-2"))
        tracker.offered("music", "process-2")
        assertTrue(tracker.mayPrepare("music"))
        tracker.remove("music")
        assertTrue(tracker.pending("music", "process-1"))
    }

    @Test fun ignoreSuppressesEveryLaterSessionUntilAResolvedAdaptationResetsIt() {
        val tracker = HostPromptTracker()
        tracker.offered("music", "process-1")
        tracker.ignore("music")
        assertFalse(tracker.pending("music", "process-1"))
        assertFalse(tracker.pending("music", "process-2"))
        assertFalse(tracker.mayPrepare("music"))
        assertTrue(tracker.pending("mail", "process-1"))
        tracker.remove("music")
        assertTrue(tracker.pending("music", "process-2"))
        assertTrue(tracker.mayPrepare("music"))
    }
}
