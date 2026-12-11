package com.dreamfly.hookit.runtime

/** ART Android 12+ cookie ABI (minSdk 31): [OatFile*, DexFile*, ...]. */
internal object ArtDexCookie {
    const val MAX_POINTERS = 8192

    /** Salvage valid slots from partially closed cookies using fault-tolerant memory probes only. */
    fun pointers(vararg values: Any?): LongArray {
        val result = LinkedHashSet<Long>()
        for (value in values) {
            val cookie = value as? LongArray ?: continue
            for (index in 1 until minOf(cookie.size, MAX_POINTERS + 1)) {
                pointer(cookie[index])?.let(result::add)
                if (result.size >= MAX_POINTERS) return result.toLongArray()
            }
        }
        return result.toLongArray()
    }

    /** mCookie is authoritative while live; consult mInternalCookie only when it has no usable slots. */
    fun dexFiles(cookie: Any?, internal: Any?): LongArray =
        pointers(cookie).takeIf { it.isNotEmpty() } ?: pointers(internal)

    /** Strip the AArch64 allocation tag for kernel reads; never pass cookies back to ART JNI. */
    fun pointer(value: Long): Long? {
        val address = value and 0x00ff_ffff_ffff_ffffL
        return address.takeIf { it in 0x10000L..0x0000_ffff_ffff_ffffL && it and 3L == 0L }
    }
}
