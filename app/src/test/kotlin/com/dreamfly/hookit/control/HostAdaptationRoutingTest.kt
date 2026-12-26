package com.dreamfly.hookit.control

import org.junit.Assert.*
import org.junit.Test

class HostAdaptationRoutingTest {
    @Test fun aPreviousProcessResultCannotMoveBackIntoTheManagerOrANameCollision() {
        val previous = AdaptationState("host", hostWindow = true, hostSession = "old", phase = ScanPhase.COMPLETE)
        assertFalse(hostAdaptationVisible("host", "new", previous))
        assertFalse(hostAdaptationVisible("other", "old", previous))
        assertTrue(hostAdaptationVisible("host", "old", previous))
    }

    @Test fun aManualTaskAndAnUnownedPromptAreNotRenderedInTheHost() {
        assertFalse(hostAdaptationVisible("host", "new", AdaptationState("host", hostWindow = false)))
        assertFalse(hostAdaptationVisible("host", "new", null))
    }
}
