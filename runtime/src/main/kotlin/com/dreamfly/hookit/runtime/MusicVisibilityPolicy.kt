package com.dreamfly.hookit.runtime

import android.view.View

/** Host visibility requests and Hookit's local presentation remain separate. */
internal object MusicVisibilityPolicy {
    enum class Mode { KEEP_SLOT, COLLAPSE_SLOT }

    fun apply(mode: Mode, hostVisibility: Int): Int = when (mode) {
        Mode.KEEP_SLOT -> if (hostVisibility == View.VISIBLE) View.INVISIBLE else hostVisibility
        Mode.COLLAPSE_SLOT -> View.GONE
    }

    fun toolbarSelected(id: Int, checkInId: Int, dressId: Int, description: String?,
        checkIn: Boolean, dress: Boolean): Boolean = when {
        checkInId > 0 && id == checkInId -> checkIn
        dressId > 0 && id == dressId -> dress
        description == "签到" -> checkIn
        description == "装扮中心" -> dress
        else -> false
    }
}
