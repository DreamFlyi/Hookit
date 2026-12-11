package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.DumpRequestSignal
import org.junit.Assert.*
import org.junit.Test

class DumpRequestGateTest {
    private val signal = DumpRequestSignal("one", 300_000)

    @Test fun mainClaimsImmediatelyAndRetriesRemainAvailableDuringProviderStartup() {
        val gate = DumpRequestGate()
        assertEquals(0L, gate.delay(signal, 100, false))
        repeat(10) { attempt ->
            val now = 100L + attempt * 1000
            gate.attempted(now)
            if (attempt < 9) {
                assertEquals(1000L, gate.delay(signal, now, false))
                assertEquals(0L, gate.delay(signal, now + 1000, false))
            }
        }
        assertEquals(0L, gate.delay(signal, 20_000, false))
    }

    @Test fun secondaryGivesMainAGracePeriodWithoutExtendingItOnDuplicateSignals() {
        val gate = DumpRequestGate()
        assertEquals(5000L, gate.delay(signal, 100, true))
        assertEquals(4000L, gate.delay(signal, 1100, true))
        assertEquals(0L, gate.delay(signal, 5100, true))
    }

    @Test fun acceptedTokenCannotRunAgainButNewTaskCan() {
        val gate = DumpRequestGate()
        gate.delay(signal, 100, false)
        gate.accepted()
        assertNull(gate.delay(signal, 200, false))
        assertEquals(0L, gate.delay(signal.copy(token = "two"), 200, false))
    }
}
