package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class HostAdaptationActionsTest {
    @Test fun promptBackDismissMeansIgnoreAndRunningTaskDismissMeansCancel() {
        assertEquals("ignore", HostAdaptationActions.dismiss(true))
        assertEquals("cancel", HostAdaptationActions.dismiss(false))
    }

    @Test fun aMissingOrUnconfirmedProviderReplyNeverClosesThePrompt() {
        for (action in listOf("ignore", "never", "cancel")) {
            assertFalse(HostAdaptationActions.acceptedDismissal(action, false, null))
            assertFalse(HostAdaptationActions.acceptedDismissal(action, true, "still-pending"))
            assertFalse(HostAdaptationActions.acceptedDismissal(action, true, null))
            assertFalse(HostAdaptationActions.acceptedDismissal(action, true, null, dismissed = true, waiting = true))
            assertTrue(HostAdaptationActions.acceptedDismissal(action, true, null, dismissed = true))
        }
    }

    @Test fun startingAdaptationIsNeverMistakenForAcknowledgingADismissal() {
        for (action in listOf("apk", "dump", "unknown", ""))
            assertFalse(HostAdaptationActions.acceptedDismissal(action, true, null, dismissed = true))
    }
}
