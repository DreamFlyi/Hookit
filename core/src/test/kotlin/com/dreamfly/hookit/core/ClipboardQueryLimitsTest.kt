package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class ClipboardQueryLimitsTest {
    @Test fun syncBudgetPreservesStickySubtractionAndDoesNotLeakToOtherQueries() {
        val limits = ClipboardQueryLimits()
        assertEquals(300, limits.adjust(300))
        limits.within(1000) {
            assertEquals(1000, limits.adjust(300))
            assertEquals(877, limits.adjust(177))
            assertEquals(700, limits.adjust(0))
            assertEquals(0, limits.adjust(-900))
        }
        assertEquals(177, limits.adjust(177))
        assertEquals(-1, limits.adjust(-1))
    }

    @Test fun nestedQueriesAndHostExceptionsRestoreThePreviousLimit() {
        val limits = ClipboardQueryLimits()
        val failure = IllegalStateException("host database")
        limits.within(2000) {
            assertEquals(2000, limits.adjust(300))
            assertSame(failure, assertThrows(IllegalStateException::class.java) {
                limits.within(1000) {
                    assertEquals(1000, limits.adjust(300))
                    throw failure
                }
            })
            assertEquals(2000, limits.adjust(300))
        }
        assertEquals(300, limits.adjust(300))
    }

    @Test fun concurrentDatabaseCallsRemainOutsideTheClipboardScope() {
        val limits = ClipboardQueryLimits()
        val executor = Executors.newSingleThreadExecutor()
        try {
            limits.within(1000) {
                assertEquals(300, executor.submit<Int> { limits.adjust(300) }.get())
                assertEquals(1000, limits.adjust(300))
            }
        } finally { executor.shutdownNow() }
    }
}
