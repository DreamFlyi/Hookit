package com.dreamfly.hookit.runtime

import android.os.SystemClock
import com.dreamfly.hookit.platform.DiagnosticLog

object RuntimeLog {
    private var second = 0L
    private var count = 0
    @Synchronized fun write(text: String, ruleId: String? = null) {
        if (DiagnosticLog.quiet) return
        val now = SystemClock.elapsedRealtime() / 1000
        if (now != second) { second = now; count = 0 }
        if (count++ < 40) DiagnosticLog.write("Call", text.take(4000), ruleId = ruleId)
        else if (count == 41) DiagnosticLog.write("Call", "调用日志过多，本秒后续记录已省略", "WARN")
    }
}
