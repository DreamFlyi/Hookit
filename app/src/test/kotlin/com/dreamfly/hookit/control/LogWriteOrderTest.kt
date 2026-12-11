package com.dreamfly.hookit.control

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogWriteOrderTest {
    @Test fun appClearInvalidatesOnlyPendingExtensionRecordsFromThatApp() {
        val writes = LogWriteOrder()
        val queued = writes.sequence
        writes.clearExtensions("example.first")

        assertFalse(writes.accepts(queued, "example.first"))
        assertTrue(writes.accepts(queued, "example.second"))
        assertTrue(writes.accepts(queued, null))
        assertTrue(writes.accepts(writes.sequence, "example.first"))
    }

    @Test fun fullClearInvalidatesEveryPendingRecord() {
        val writes = LogWriteOrder()
        writes.clearExtensions("example.first")
        val queued = writes.sequence
        writes.clearAll()

        assertFalse(writes.accepts(queued, "example.first"))
        assertFalse(writes.accepts(queued, "example.second"))
        assertFalse(writes.accepts(queued, null))
        assertTrue(writes.accepts(writes.sequence, "example.first"))
    }
}
