package com.dreamfly.hookit.runtime

import java.io.IOException

/** Separate the syscall transport from ART parsing and make fallback decisions explicit. */
internal interface KernelMemoryAccess {
    fun copy(address: Long, output: ByteArray, size: Int): Int
    fun openProc(): Int
    fun copyProc(fd: Int, address: Long, output: ByteArray, size: Int): Int
    fun closeProc(fd: Int)
}

/** Session-owned FD; all operations are synchronous and run on the extraction worker. */
internal class KernelMemoryReader(private val allowProc: Boolean, private val access: KernelMemoryAccess) : MemoryReader {
    private var proc = -1
    private var vmDenied: Int? = null
    private var closed = false

    override fun read(address: Long, buffer: ByteArray, size: Int): Boolean {
        check(!closed) { "内存读取器已关闭" }
        require(address > 0 && size in 1..65536 && size <= buffer.size)
        val result = vmDenied?.let { -it } ?: access.copy(address, buffer, size)
        if (result == size) return true
        if (!denied(-result)) return readableFailure("process_vm_readv", result, procMemory = false)
        vmDenied = -result // Do not repeat a denied process_vm_readv for every pointer/block.
        if (!allowProc) throw denial(-result)
        if (proc < 0) {
            val opened = access.openProc()
            if (opened < 0) {
                if (denied(-opened)) throw denial(-opened)
                throw IOException("直接打开 /proc/self/mem 失败（errno=${-opened}）")
            }
            proc = opened
        }
        val copied = access.copyProc(proc, address, buffer, size)
        if (copied == size) return true
        if (denied(-copied)) throw denial(-copied)
        return readableFailure("/proc/self/mem", copied, procMemory = true)
    }

    override fun close() {
        if (closed) return
        closed = true
        val fd = proc
        proc = -1
        if (fd >= 0) access.closeProc(fd)
    }

    private fun denial(errno: Int) = DexMemoryAccessDenied(IOException("直接系统调用读取内存被拒绝（errno=$errno）"))
    private fun readableFailure(operation: String, result: Int, procMemory: Boolean): Boolean {
        // An unmapped range is EFAULT for process_vm_readv and may be EIO for /proc/self/mem.
        // JNI also rejects ranges overflowing the process pointer width with EINVAL. Short
        // reads mean the candidate changed. Resource/descriptor failures describe the transport
        // and must reach the session's diagnostic instead.
        if (result >= 0 || result == -14 /* EFAULT */ || result == -22 /* EINVAL */ ||
            procMemory && result == -5 /* EIO */) return false
        throw IOException("$operation 读取内存失败（errno=${-result}）")
    }
    // Raw Linux errors are stable across both ARM ABIs; avoid an Android
    // runtime dependency in this transport state machine and its JVM regression tests.
    private fun denied(errno: Int) = errno == 13 /* EACCES */ || errno == 1 /* EPERM */ || errno == 38 /* ENOSYS */
}
