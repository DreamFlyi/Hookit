package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class WindowRetryPolicyTest {
    @Test fun visibleWindowNeverSchedulesARepaint() {
        for (attempt in 0..20) assertNull(WindowRetryPolicy.delay(attempt, true))
    }
    @Test fun absentWindowHasABoundedDiscoveryBudget() {
        val delays = (0..20).mapNotNull { WindowRetryPolicy.delay(it, false) }
        assertEquals(listOf(400L, 800L, 1600L, 3200L, 5000L, 5000L, 5000L, 5000L), delays)
        assertEquals(26000L, delays.sum())
    }
}
