package com.dreamfly.hookit.core

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BoundedLogFilesTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun byteBudgetKeepsACompleteLineAtTheStartOfTheWindow() {
        val file = directory.newFile().apply { writeText("old\n保留\nlast\n") }
        val budget = "保留\nlast\n".toByteArray(Charsets.UTF_8).size

        assertEquals(listOf("保留", "last"), BoundedLogFiles.recentLines(listOf(file), budget).toList())
        assertEquals(listOf("last"), BoundedLogFiles.recentLines(listOf(file), budget - 1).toList())
    }
}
