package com.dreamfly.hookit.runtime

import java.security.MessageDigest

/** Session-scoped content cache: addresses and DEX header checksums can stay unchanged on refill. */
internal class DexTransferCache(private val capacity: Int) {
    private val accepted = LinkedHashSet<String>()

    fun contains(hash: String) = hash in accepted
    fun remember(hash: String) {
        if (capacity <= 0) return
        if (accepted.add(hash) && accepted.size > capacity) accepted.remove(accepted.first())
    }

    fun digest(memory: MemoryReader, address: Long, size: Int, buffer: ByteArray, checkActive: () -> Unit): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        var offset = 0
        while (offset < size) {
            checkActive()
            val count = minOf(buffer.size, size - offset)
            if (!memory.read(address + offset, buffer, count)) return null
            update(digest, buffer, offset, count)
            offset += count
        }
        return key(digest.digest())
    }

    companion object {
        /** Signature/checksum are repaired by the receiver and do not identify distinct code. */
        fun update(digest: MessageDigest, buffer: ByteArray, offset: Int, count: Int) {
            val end = offset + count
            if (offset < 8) digest.update(buffer, 0, minOf(end, 8) - offset)
            if (end > 32) {
                val start = maxOf(offset, 32)
                digest.update(buffer, start - offset, end - start)
            }
        }
        fun key(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}
