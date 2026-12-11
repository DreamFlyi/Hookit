package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class RuleMonitorCadenceTest {
    @Test fun stableAndUnresolvedChecksBackOffToBoundedDiscoveryLatency() {
        val cadence = RuleMonitorCadence()
        assertEquals(listOf(5000L, 10000L, 20000L, 30000L, 30000L), List(5) { cadence.next(false) })
    }
    @Test fun installationProgressAndConfigChangesRestoreFastChecks() {
        val cadence = RuleMonitorCadence()
        repeat(8) { cadence.next(false) }
        assertEquals(5000L, cadence.next(true))
        assertEquals(10000L, cadence.next(false))
        cadence.reset()
        assertEquals(5000L, cadence.next(false))
    }
}
