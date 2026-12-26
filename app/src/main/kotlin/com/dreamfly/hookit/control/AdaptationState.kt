package com.dreamfly.hookit.control

internal const val HOST_RESPONSE_TIMEOUT = "等待宿主应答超时。请检查 LSPosed 作用域，以及隐藏应用列表是否对宿主隐藏了 Hookit，然后重新打开目标应用。"

/**
 * The scanner exposes two user-facing strategies: the regular APK scan and the
 * runtime Dex dump scan.  The old INVOKE_DUMP value is retained for source and
 * state compatibility; new adaptations use [AdaptationState.invokeDump] as a
 * switch inside the single Advanced strategy.
 */
enum class ScanMode(val title: String) { APK("普通"), DUMP("高级"), INVOKE_DUMP("高级") }
enum class ScanPhase { READY, PREPARING, PUBLISHING_REQUEST, WAITING_HOST, DUMPING, SCANNING, COMPLETE, FAILED }
data class AdaptationState(val packageName: String, val reason: String = "重新定位方法",
    val mode: ScanMode = ScanMode.APK, val phase: ScanPhase = ScanPhase.READY,
    /** Opt in to timed class preparation and eligible construction after the first passive snapshot. */
    val invokeDump: Boolean = false,
    val detail: String = "", val progress: Int = 0, val total: Int = 0,
    val dexFiles: Int = 0, val dexBytes: Long = 0, val dumpWarning: String? = null,
    val exportLocation: String? = null, val dumpOnly: Boolean = false, val deepScan: Boolean = false,
    val hostWindow: Boolean = false, val hostToken: String = java.util.UUID.randomUUID().toString(),
    val hostSession: String? = null,
    val hostLaunchError: String? = null) {
    val running get() = phase in setOf(ScanPhase.PREPARING, ScanPhase.PUBLISHING_REQUEST,
        ScanPhase.WAITING_HOST, ScanPhase.DUMPING, ScanPhase.SCANNING)
}

internal data class DumpUpdate(val detail: String, val done: Int = 0, val total: Int = 0,
    val files: Int = 0, val bytes: Long = 0, val complete: Boolean = false, val error: String? = null,
    val warning: String? = null)
