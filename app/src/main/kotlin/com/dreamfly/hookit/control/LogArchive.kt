package com.dreamfly.hookit.control

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class LogSnapshot(val entries: List<LogEntry>, val jsonl: String, val unreadableLines: Int = 0,
    val extensionArchive: java.io.File? = null, val extensionCount: Int = 0) : AutoCloseable {
    val totalRecords get() = entries.size + extensionCount
    override fun close() { extensionArchive?.delete() }
}

/** A cancelled Future discards its return value, so retain ownership until the caller receives it. */
internal fun awaitLogSnapshot(worker: ExecutorService, timeoutMs: Long, create: () -> LogSnapshot): LogSnapshot {
    val deliveryLock = Any()
    var abandoned = false
    var completed: LogSnapshot? = null
    val task = worker.submit<LogSnapshot> {
        create().also { snapshot ->
            synchronized(deliveryLock) {
                if (abandoned) snapshot.close() else completed = snapshot
            }
        }
    }
    return try {
        task.get(timeoutMs, TimeUnit.MILLISECONDS).also {
            synchronized(deliveryLock) { completed = null }
        }
    } catch (error: Exception) {
        synchronized(deliveryLock) {
            abandoned = true
            completed?.close()
            completed = null
        }
        task.cancel(true)
        if (error is InterruptedException) Thread.currentThread().interrupt()
        throw error
    }
}

/** Portable UTF-8 archive; retention is independent of the page's 1,500-row display limit. */
internal object LogArchive {
    fun write(output: OutputStream, snapshot: LogSnapshot, environment: String,
        timeZone: TimeZone = TimeZone.getDefault()) {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT).apply { this.timeZone = timeZone }
        ZipOutputStream(output, Charsets.UTF_8).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("environment.txt", environment.trimEnd() + "\n" +
                "Records: ${snapshot.totalRecords}\nUnreadable lines: ${snapshot.unreadableLines}\n" +
                "Time zone: ${timeZone.id}\n" +
                "Scope: all retained manager and received host logs; screen filters do not apply.\n" +
                "Host logging is disabled while the reduce-runtime-records option is enabled.\n")
            entry("logs.jsonl", snapshot.jsonl)
            snapshot.extensionArchive?.inputStream()?.use { input ->
                java.util.zip.ZipInputStream(input).use { source ->
                    while (true) {
                        val item = source.nextEntry ?: break
                        zip.putNextEntry(ZipEntry(item.name)); source.copyTo(zip); zip.closeEntry()
                    }
                }
            }
            entry("runtime.txt", buildString {
                if (snapshot.entries.isEmpty() && snapshot.extensionCount == 0) append("暂无运行日志。\n")
                if (snapshot.extensionCount > 0) append("完整高级扩展记录见 extensions/ 目录，按应用分别保存。\n\n")
                snapshot.entries.forEach { log ->
                    append(format.format(Date(log.time))).append(" [").append(log.level).append("] [")
                        .append(log.category).append("] ").append(log.pkg).append(" (").append(log.process).append(")\n")
                        .append(log.message).append("\n\n")
                }
            })
        }
    }
}
