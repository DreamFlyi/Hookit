package com.dreamfly.hookit.runtime

import android.content.Context
import android.os.Bundle
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.dreamfly.hookit.platform.DumpProtocol

internal class DumpTransfer(private val context: Context, private val token: String, private val checkActive: () -> Unit,
    var received: Int, private val deadline: Long) {
    private var bytes = 0L
    private val buffer = ByteArray(65536)
    private val cache = DexTransferCache(DumpProtocol.MAX_FILES)
    var skipped = 0; private set
    var duplicates = 0; private set
    var lastStatus: Bundle? = null; private set
    fun status(): Bundle = (context.contentResolver.call(DumpProtocol.URI, "received", token, null)
        ?: error("提取已取消或结束")).also { lastStatus = it }
    fun awaitUpload(): Bundle = (context.contentResolver.call(DumpProtocol.URI, "await-upload", token, null)
        ?: error("提取已取消或结束")).also {
        lastStatus = it
        received = it.getInt("count").coerceAtLeast(received)
    }
    fun upload(memory: MemoryReader, address: Long, size: Int) {
        checkActive()
        val fingerprint = cache.digest(memory, address, size, buffer, checkActive)
        if (fingerprint == null) { skipped++; return }
        if (cache.contains(fingerprint)) { duplicates++; return }
        check(bytes + size <= DumpProtocol.MAX_TRANSFER_BYTES && received < DumpProtocol.MAX_ATTEMPTS) { "Dump 超过传输预算" }
        val uri = DumpProtocol.URI.buildUpon().appendPath(token).appendPath("dex").build()
        val pipe = requireNotNull(context.contentResolver.openFileDescriptor(uri, "w"))
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var changed = false
        var denied: DexMemoryAccessDenied? = null
        var uploadedHash: String? = null
        try {
            val fd = pipe.fileDescriptor
            Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
            var remaining = size
            while (remaining > 0) {
                checkActive()
                val count = minOf(buffer.size, remaining)
                val readable = try { memory.read(address + size - remaining, buffer, count) }
                catch (error: DexMemoryAccessDenied) { denied = error; false }
                if (!readable) {
                    changed = true
                    pipe.closeWithError("Candidate mapping changed")
                    break
                }
                DexTransferCache.update(digest, buffer, size - remaining, count)
                var offset = 0
                while (offset < count) {
                    checkActive()
                    try {
                        val written = Os.write(fd, buffer, offset, count - offset)
                        check(written > 0) { "Dex 传输中断" }
                        offset += written
                    } catch (error: ErrnoException) {
                        if (error.errno != OsConstants.EAGAIN && error.errno != OsConstants.EINTR) throw error
                        if (error.errno == OsConstants.EAGAIN) {
                            // Wait for actual pipe readiness, not a timed status probe.
                            // Provider cancellation/death closes the read end and wakes this wait.
                            val poll = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLOUT.toShort() }
                            val remainingMs = deadline - android.os.SystemClock.elapsedRealtime()
                            check(remainingMs > 0) { "Dex 传输超时" }
                            check(Os.poll(arrayOf(poll), remainingMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) > 0) {
                                "Dex 传输超时"
                            }
                            check(poll.revents.toInt() and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL) == 0) { "Dex 传输已关闭" }
                        }
                    }
                }
                remaining -= count
            }
            if (!changed) {
                uploadedHash = DexTransferCache.key(digest.digest())
                if (uploadedHash != fingerprint) {
                    changed = true
                    pipe.closeWithError("Candidate mapping changed")
                }
            }
        } catch (error: Exception) {
            runCatching { pipe.closeWithError("Transfer interrupted") }; throw error
        } finally { pipe.close() }
        bytes += size
        // One completion RPC waits on the provider's actual writer future, without polling.
        val status = awaitUpload()
        checkActive()
        if (!changed && status.getBoolean("accepted")) cache.remember(requireNotNull(uploadedHash))
        else skipped++
        denied?.let { throw it }
    }
}
