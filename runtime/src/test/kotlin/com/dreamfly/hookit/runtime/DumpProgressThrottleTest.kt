package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class DumpProgressThrottleTest {
    @Test fun burstUpdatesAreBoundedButCompletionIsImmediate() {
        val throttle = DumpProgressThrottle()
        assertTrue(throttle.allow(0, 0, 1000))
        for (time in 1L until 150) assertFalse(throttle.allow(time, time.toInt(), 1000))
        assertTrue(throttle.allow(150, 150, 1000))
        assertTrue(throttle.allow(151, 1000, 1000))
        assertFalse(throttle.allow(152, 0, 0))
        assertTrue(throttle.allow(301, 0, 0))
    }
}
