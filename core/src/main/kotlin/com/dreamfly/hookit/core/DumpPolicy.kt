package com.dreamfly.hookit.core

/**
 * Per-app DEX extraction strategy. The manager clamps user input, the host re-clamps it, and
 * [DumpLimits] is the single place both sides read the bounds from.
 */
data class DumpPolicy(
    /** Legacy wire field retained for profile compatibility; the runtime now completes automatically. */
    val passes: Int = 3,
    /** Stream readable mappings and private anonymous memory looking for a DEX header. */
    val heapScan: Boolean = false,
    /** Follow unresolved mCookie DexFile wrappers after the bounded Begin()/Size() extraction. */
    val objectScan: Boolean = true,
    /** Opt in to bounded public no-argument construction of eligible ordinary objects. */
    val forceRefill: Boolean = false,
    /** Legacy wire field retained for compatibility; extraction uses a finite snapshot pipeline. */
    val stopWhenStable: Boolean = true,
) {
    fun validate() {
        require(passes in DumpLimits.MIN_PASSES..DumpLimits.MAX_PASSES) {
            "扫描轮次需为 ${DumpLimits.MIN_PASSES} 至 ${DumpLimits.MAX_PASSES}"
        }
    }
    fun clamped() = copy(passes = passes.coerceIn(DumpLimits.MIN_PASSES, DumpLimits.MAX_PASSES))
}

/** Shared bounds. The manager clamps user input; the host re-clamps so a stale profile cannot exceed them. */
object DumpLimits {
    const val MIN_PASSES = 1
    const val MAX_PASSES = 8
    /** Current image and, when active invocation is requested, one final capture. */
    const val MAX_CAPTURE_PHASES = 2
    const val MAX_DEX = 128L * 1024 * 1024
    const val MAX_TOTAL = 1024L * 1024 * 1024
    const val MAX_FILES = 512
    const val MAX_ATTEMPTS = 8192
    const val MAX_TRANSFER_BYTES = MAX_TOTAL * 2
}

