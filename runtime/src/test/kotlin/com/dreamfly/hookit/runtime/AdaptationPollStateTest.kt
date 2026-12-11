package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class AdaptationPollStateTest {
    @Test fun terminalResponseCannotRetireConcurrentUserRetry() {
        val state = AdaptationPollState()
        assertNull(state.pending())
        state.request()
        val old = state.pending()!!
        state.request() // The UI clicks retry while an old terminal response is in flight.
        state.complete(old)
        val retry = state.pending()!!
        assertTrue(retry > old)
        state.complete(retry)
        assertNull(state.pending())
    }
}
