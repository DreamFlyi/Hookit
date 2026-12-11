package com.dreamfly.hookit.platform

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class RootState { UNAVAILABLE, AVAILABLE, GRANTED, DENIED, ERROR }

data class RootStatus(val state: RootState, val detail: String) {
    val granted: Boolean get() = state == RootState.GRANTED
}

/** Authorization is verified by executing su on a worker, never inferred from its path. */
object RootAccess {
    private val watchdog = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "Hookit-root-timeout").apply { isDaemon = true }
    }

    fun detect(): RootStatus = checkAuthorization(4_000).let {
        if (it.state == RootState.ERROR && it.detail == TIMEOUT_DETAIL)
            RootStatus(RootState.AVAILABLE, "尚未确认 ROOT 授权，可点击申请 ROOT 继续检查")
        else it
    }

    /** Blocking: callers must use a worker, including while a root manager shows its prompt. */
    fun request(): RootStatus = checkAuthorization(30_000)

    internal fun checkAuthorization(timeoutMs: Long, launch: (String, Long) -> Command = ::command): RootStatus {
        return try {
            launch("id -u", timeoutMs).use { command ->
                val output = OutputCapture(command.process.inputStream, "Hookit-root-stdout")
                val exited = command.process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (exited) command.completed() else command.cancel()
                val captured = output.await(1_000)
                if (exited && !captured && output.text().isBlank())
                    return RootStatus(RootState.ERROR, "ROOT 授权输出尚未就绪，请重试")
                authorizationResult(if (exited) command.process.exitValue() else -1,
                    output.text(), command.errorText(), !exited || command.timedOut)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            RootStatus(RootState.ERROR, "ROOT 授权检查已取消")
        } catch (_: MissingSu) {
            RootStatus(RootState.UNAVAILABLE, "无法执行 su，请检查 ROOT 管理器及应用授权设置")
        } catch (error: Exception) {
            RootStatus(RootState.ERROR, error.message?.take(160) ?: "ROOT 授权检查失败")
        }
    }

    /** Shell arguments remain data, including APK paths containing whitespace or quotes. */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun command(script: String, timeoutMs: Long): Command {
        require(timeoutMs > 0)
        // Executing by PATH works even when stat/access checks are hidden by the root manager.
        var failure: IOException? = null
        for (binary in (listOfNotNull(suBinary()) + "su" + directories.map { "$it/su" }).distinct()) {
            try { return Command(ProcessBuilder(binary, "-c", script).start(), timeoutMs) }
            catch (error: IOException) { failure = error }
        }
        throw MissingSu(failure)
    }

    internal fun authorizationResult(code: Int, output: String, error: String, timedOut: Boolean): RootStatus = when {
        timedOut -> RootStatus(RootState.ERROR, TIMEOUT_DETAIL)
        code == 0 && output.lineSequence().any { it.trim() == "0" || Regex("^uid=0(?:\\D|$)").containsMatchIn(it.trim()) } ->
            RootStatus(RootState.GRANTED, "ROOT 已授权")
        else -> RootStatus(RootState.DENIED, "ROOT 未授权或授权已被拒绝" + error.takeIf(String::isNotBlank)?.take(120)?.let { "：$it" }.orEmpty())
    }

    private class MissingSu(cause: IOException?) : IOException("无法执行 su", cause)

    private class OutputCapture(input: InputStream, name: String) {
        private val value = StringBuilder()
        private val finished = CountDownLatch(1)
        init { Thread({
            try { input.bufferedReader().use { reader ->
                val buffer = CharArray(1024)
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    synchronized(value) { if (value.length < 8192) value.append(buffer, 0, minOf(n, 8192 - value.length)) }
                }
            } } catch (_: IOException) { } finally { finished.countDown() }
        }, name).apply { isDaemon = true; start() } }
        fun await(ms: Long): Boolean = finished.await(ms, TimeUnit.MILLISECONDS)
        fun text(): String = synchronized(value) { value.toString().trim() }
    }

    class Command internal constructor(val process: Process, timeoutMs: Long) : AutoCloseable {
        private val cancelled = AtomicBoolean()
        private val closed = AtomicBoolean()
        @Volatile var timedOut: Boolean = false
            private set
        private val error = OutputCapture(process.errorStream, "Hookit-root-stderr")
        private val expiry = watchdog.schedule({ timedOut = true; cancel() }, timeoutMs, TimeUnit.MILLISECONDS)
        internal fun completed() { expiry.cancel(false) }
        fun errorText(): String = error.text().take(400)
        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            // RootDexReader watches stdin EOF, so cancellation also stops the privileged
            // child when a su implementation keeps it alive after its client exits.
            runCatching { process.destroyForcibly() }
            Thread({ runCatching { process.outputStream.close() } }, "Hookit-root-stdin-close")
                .apply { isDaemon = true; start() }
        }
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            expiry.cancel(false)
            cancel()
            // An inherited pipe can stay open after su exits. Never block the caller on close.
            Thread({
                runCatching { process.inputStream.close() }
                runCatching { process.errorStream.close() }
            }, "Hookit-root-close").apply { isDaemon = true; start() }
        }
    }

    private fun suBinary(): String? {
        // Magisk and KernelSU may keep su outside the traditional system paths.
        return directories.map { File(it, "su") }.firstOrNull { it.isFile && it.canExecute() }?.absolutePath
    }

    private val directories = (System.getenv("PATH").orEmpty().split(':').filter { it.startsWith('/') } +
        listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/debug_ramdisk",
            "/data/adb/magisk", "/data/adb/ksu/bin", "/data/adb/ap/bin")).distinct()

    private const val TIMEOUT_DETAIL = "ROOT 授权等待超时，请重新申请"
}
