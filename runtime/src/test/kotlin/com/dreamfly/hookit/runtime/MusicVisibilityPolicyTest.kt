package com.dreamfly.hookit.runtime

import android.view.View
import org.junit.Assert.*
import org.junit.Test

class MusicVisibilityPolicyTest {
    @Test fun eitherToolbarSwitchSelectsOnlyItsOwnChild() {
        fun selected(checkIn: Boolean, dress: Boolean) = listOf(1 to "签到", 2 to "装扮中心", 3 to "更多")
            .filter { (id, label) -> MusicVisibilityPolicy.toolbarSelected(id, 1, 2, label, checkIn, dress) }
            .map { it.first }

        assertEquals(emptyList<Int>(), selected(false, false))
        assertEquals(listOf(1), selected(true, false))
        assertEquals(listOf(2), selected(false, true))
        assertEquals(listOf(1, 2), selected(true, true))
        assertFalse(MusicVisibilityPolicy.toolbarSelected(2, 1, 2, "签到", true, false))
    }

    @Test fun aToolbarMaskPreservesTheConstraintSlotAndHostHiddenState() {
        val keepSlot = MusicVisibilityPolicy.Mode.KEEP_SLOT
        assertEquals(View.INVISIBLE, MusicVisibilityPolicy.apply(keepSlot, View.VISIBLE))
        assertEquals(View.INVISIBLE, MusicVisibilityPolicy.apply(keepSlot, View.INVISIBLE))
        assertEquals(View.GONE, MusicVisibilityPolicy.apply(keepSlot, View.GONE))
        assertEquals(View.GONE, MusicVisibilityPolicy.apply(MusicVisibilityPolicy.Mode.COLLAPSE_SLOT, View.VISIBLE))
    }
}
