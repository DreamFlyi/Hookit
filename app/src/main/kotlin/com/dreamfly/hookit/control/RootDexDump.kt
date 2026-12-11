package com.dreamfly.hookit.control

import android.content.Context
import android.os.SystemClock
import com.dreamfly.hookit.platform.DumpProtocol
import com.dreamfly.hookit.platform.RootAccess
import com.dreamfly.hookit.platform.RootDexReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.BufferedOutputStream
import java.io.File

/** The provider supplies the authenticated calling PID, never a host-controlled PID. */
internal object RootDexDump {
    fun read(context: Context, pid: Int, uid: Int, packageName: String, width: Int, cookies: LongArray, deadline: Long, deepScan: Boolean,
        active: () -> Unit, consume: (File) -> Unit, directory: File,
        started: (RootAccess.Command) -> Unit) {
        require(pid > 0 && (width == 4 || width == 8) && cookies.size in 0..8192)
        val remaining = deadline - SystemClock.elapsedRealtime()
        check(remaining > 0) { "ROOT Dump 已超时" }
        val arguments = listOf(pid.toString(), uid.toString(), packageName, width.toString(), deadline.toString(), if (deepScan) "1" else "0")
        // exec avoids leaving an extra shell between the timeout watchdog and app_process.
        val script = "export CLASSPATH=${RootAccess.quote(context.applicationInfo.sourceDir)}; " +
            "exec /system/bin/app_process /system/bin ${RootDexReader::class.java.name} " + arguments.joinToString(" ", transform = RootAccess::quote)
        RootAccess.command(script, remaining).use { command ->
            try {
                started(command)
                active()
                // Binary stdin keeps large cookie lists below Linux's per-argument limit.
                DataOutputStream(BufferedOutputStream(command.process.outputStream, 65536)).apply {
                    writeInt(RootDexReader.MAGIC); writeInt(cookies.size)
                    cookies.forEach(::writeLong)
                    flush()
                }
                DataInputStream(command.process.inputStream.buffered(65536)).use { input ->
                    check(input.readInt() == RootDexReader.MAGIC) { "ROOT Dump 响应无效" }
                    var total = 0L
                    var files = 0
                    val buffer = ByteArray(65536)
                    val temporary = File(directory, "root-incoming.part")
                    while (true) {
                        active()
                        val size = input.readInt()
                        if (size == 0) break
                        check(size.toLong() in 112L..DumpProtocol.MAX_DEX && ++files <= DumpProtocol.MAX_FILES &&
                            total + size <= DumpProtocol.MAX_TOTAL) { "ROOT Dump 超过预算" }
                        try {
                            temporary.outputStream().buffered().use { output ->
                                var left = size
                                while (left > 0) {
                                    active()
                                    val count = minOf(left, buffer.size)
                                    input.readFully(buffer, 0, count)
                                    output.write(buffer, 0, count)
                                    left -= count
                                }
                            }
                            consume(temporary)
                        } finally { temporary.delete() }
                        total += size
                    }
                }
                check(command.process.waitFor() == 0) { "ROOT 无法读取宿主内存：${command.errorText()}" }
            } catch (error: Exception) {
                if (error is InterruptedException) Thread.currentThread().interrupt()
                val diagnostic = command.errorText()
                throw IllegalStateException(if (diagnostic.isBlank()) "ROOT 读取失败或被 SELinux 拒绝：${error.message.orEmpty()}"
                    else "ROOT 读取失败：$diagnostic", error)
            }
        }
    }
}
