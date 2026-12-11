package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class TopActivityTest {
    private class Record(val paused: Boolean, val stopped: Boolean, val isTopResumedActivity: Boolean = false)
    private class UnknownRecord

    @Test fun selectsTheResumedRecordInsteadOfTheFirstBackgroundActivity() {
        val background = Record(paused = true, stopped = true)
        val foreground = Record(paused = false, stopped = false)
        assertSame(foreground, TopActivity.resumedRecord(listOf(background, foreground)))
        assertNull(TopActivity.resumedRecord(listOf(background, UnknownRecord())))
    }

    @Test fun multiWindowUsesTheTopResumedRecordAndNeverGuessesWhenAmbiguous() {
        val resumed = Record(paused = false, stopped = false)
        val top = Record(paused = false, stopped = false, isTopResumedActivity = true)
        assertSame(top, TopActivity.resumedRecord(listOf(resumed, top)))
        assertNull(TopActivity.resumedRecord(listOf(resumed, Record(false, false))))
        assertNull(TopActivity.resumedRecord(listOf(top, Record(false, false, true))))
    }

    @Test fun aStaleTopFlagDoesNotReviveAPausedOrStoppedRecord() {
        assertNull(TopActivity.resumedRecord(listOf(Record(true, false, true))))
        assertNull(TopActivity.resumedRecord(listOf(Record(false, true, true))))
    }
}
