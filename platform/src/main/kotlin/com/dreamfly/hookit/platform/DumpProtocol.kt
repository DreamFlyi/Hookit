package com.dreamfly.hookit.platform

import android.net.Uri
import com.dreamfly.hookit.core.DumpLimits

object DumpProtocol {
    const val AUTHORITY = "com.dreamfly.hookit.dump"
    val URI: Uri = Uri.parse("content://$AUTHORITY")
    const val MAX_DEX = DumpLimits.MAX_DEX
    const val MAX_TOTAL = DumpLimits.MAX_TOTAL
    const val MAX_FILES = DumpLimits.MAX_FILES
    /** Passive capture plus one optional capture after active invocation. */
    const val MAX_PASSES = DumpLimits.MAX_CAPTURE_PHASES
    const val MAX_ATTEMPTS = DumpLimits.MAX_ATTEMPTS
    const val MAX_TRANSFER_BYTES = DumpLimits.MAX_TRANSFER_BYTES
    const val TIMEOUT_MS = 120000L
    const val EXTRACT_TIMEOUT_MS = 60000L
    /** Manager-to-host, one-way cancellation; the session token is the sole Parcel payload. */
    const val CANCEL_TRANSACTION = android.os.IBinder.FIRST_CALL_TRANSACTION
}
