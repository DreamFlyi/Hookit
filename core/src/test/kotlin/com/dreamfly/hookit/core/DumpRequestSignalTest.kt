package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class DumpRequestSignalTest {
    private val token = "12345678-1234-1234-1234-123456789abc"
    @Test fun liveSignalRoundTripsForAColdStartedHost() {
        val signal = DumpRequestSignal(token, 301000)
        assertEquals(signal, DumpRequestSignal.decode(signal.encode(), 1000))
        assertEquals(signal, DumpRequestSignal.decode(signal.encode(), 300999))
    }
    @Test fun expiredAndImplausiblyDistantSignalsCannotWakeTheHost() {
        for (expiry in listOf(999L, 1000L, 601001L, Long.MAX_VALUE, Long.MIN_VALUE)) {
            assertNull(DumpRequestSignal.decode(DumpRequestSignal(token, expiry).encode(), 1000))
        }
        assertNull(DumpRequestSignal.decode(DumpRequestSignal(token, Long.MAX_VALUE).encode(), -1))
    }
    @Test fun malformedSignalsAreIgnored() {
        for (value in listOf(null, "", "$token", "$token:3000:extra", "$token:overflow", "invalid:3000", "a".repeat(65))) {
            assertNull(DumpRequestSignal.decode(value, 1000))
        }
    }
}
