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
}
