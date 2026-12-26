package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class NativeRefreshLoopTest {
    @Test fun unavailableNativeDoesNotLoadOrQueryAnything() {
        NativeRefreshLoop({ false }, { error("query") }, { error("refresh") },
            { error("report") }, { error("failure") }).tick()
    }

    @Test fun missingAndLateHandshakeSelectPollingThenPendingWithoutJavaHooks() {
        var notified = false
        val forced = mutableListOf<Boolean>()
        val loop = NativeRefreshLoop({ true }, { notified }, { forced += it; 1 }, {}, {})
        loop.tick(); notified = true; loop.tick(); loop.tick()
        assertEquals(listOf(true, false, false), forced)
    }

    @Test fun successfulPollingReportsAtMostOncePerThirtySeconds() {
        var time = 0L
        var reports = 0
        val loop = NativeRefreshLoop({ true }, { false }, { 1 }, { reports++ }, {}, { time })
        loop.tick()
        repeat(29) { time += 1000; loop.tick() }
        assertEquals(1, reports)
        time = 30000; loop.tick()
        assertEquals(2, reports)
    }

    @Test fun failuresAreImmediateDeduplicatedAndResettableEvenWithinReportWindow() {
        var status = 1
        var reports = 0
        val failures = mutableListOf<Int>()
        val loop = NativeRefreshLoop({ true }, { true }, { status }, { reports++ }, { failures += it }, { 0L })
        loop.tick(); status = -5; loop.tick(); loop.tick()
        assertEquals(listOf(-5), failures)
        assertEquals(2, reports)
        loop.reset(); loop.tick()
        assertEquals(listOf(-5, -5), failures)
    }

    @Test fun idleDoesNotReportAndExceptionalNativeStateIsVisible() {
        var status = 0
        var reports = 0
        val failures = mutableListOf<Int>()
        val loop = NativeRefreshLoop({ true }, { true }, { if (status == 2) throw UnsatisfiedLinkError("jni") else status },
            { reports++ }, { failures += it })
        loop.tick(); assertEquals(0, reports)
        status = 2; loop.tick()
        assertEquals(listOf(-1), failures)
        assertEquals(1, reports)
    }

    @Test fun reentrantTicksAndThrowingDiagnosticsCannotDuplicateRefreshOrStrandTheGuard() {
        var calls = 0
        lateinit var loop: NativeRefreshLoop
        loop = NativeRefreshLoop({ true }, { false }, { calls++; loop.tick(); 1 }, { error("logger") }, {})
        loop.tick(); loop.tick()
        assertEquals(2, calls)
    }
}
