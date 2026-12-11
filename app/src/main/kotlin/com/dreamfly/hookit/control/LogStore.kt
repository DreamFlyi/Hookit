package com.dreamfly.hookit.control

import android.content.Context
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.core.CustomExtension
import com.dreamfly.hookit.core.ExtensionRecordSettings
import com.dreamfly.hookit.core.BoundedLogFiles
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

data class LogEntry(val time: Long, val level: String, val category: String, val pkg: String,
    val process: String, val message: String, val ruleId: String? = null, val extension: CustomExtension? = null) {
    private val isExtension get() = category == Contract.ALGORITHM_LOG_CATEGORY || category == Contract.EXTENSION_LOG_CATEGORY
    internal val extensionPackage get() = pkg.takeIf { isExtension }
    internal fun matchesFilter(packageName: String?, selectedRule: String?, extensionsOnly: Boolean = false): Boolean = when {
        extensionsOnly -> pkg == packageName && isExtension
        packageName == null -> true
        pkg != packageName -> false
        selectedRule != null -> selectedRule == ruleId
        else -> ruleId != null || isExtension
    }
}

/** Queue ordering has its own short-lived monitor so producers never wait for file I/O. */
internal class LogWriteOrder {
    var sequence = 0L
        private set
    private var clearedAll = 0L
    private val clearedPackages = mutableMapOf<String, Long>()

    fun clearAll() {
        clearedAll = ++sequence
        clearedPackages.clear()
    }

    fun clearExtensions(pkg: String) {
        clearedPackages[pkg] = ++sequence
    }

    fun accepts(sequence: Long, extensionPackage: String?): Boolean =
        sequence >= clearedAll && (extensionPackage == null || sequence >= (clearedPackages[extensionPackage] ?: 0L))
}

/** Rewrite a bounded manager segment in place, keeping its original order in recentLines. */
internal fun removeLogLines(file: File, matches: (String) -> Boolean) {
    val original = file.readText(Charsets.UTF_8)
    val retained = original.splitToSequence('\n').filterNot { it.isNotBlank() && matches(it) }.joinToString("\n")
    if (retained == original) return
    val temporary = File.createTempFile("clear-log-", ".tmp", file.parentFile)
    try {
        temporary.writeText(retained, Charsets.UTF_8)
        Files.setLastModifiedTime(temporary.toPath(), Files.getLastModifiedTime(file.toPath()))
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temporary.delete()
    }
}

object LogStore {
    private val worker = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue(256))
    private var dropped = 0L
    private val lock = Any()
    private val writes = LogWriteOrder()
    private fun directory(context: Context) = File(context.filesDir, "logs")
    fun record(context: Context, category: String, message: String, level: String = "INFO",
        pkg: String = context.packageName, process: String = context.packageName, ruleId: String? = null,
        extension: CustomExtension? = null, recordSettings: ExtensionRecordSettings? = null) {
        val entry = LogEntry(System.currentTimeMillis(), level, category, pkg, process, message.take(recordSettings?.let {
            minOf(it.maxChars, ((it.cacheBytes / 2 - 2048) / 6).coerceAtLeast(1).toInt())
        } ?: 4000), ruleId, extension)
        val sequence = synchronized(writes) { writes.sequence }
        try {
            worker.execute {
                runCatching {
                    synchronized(lock) {
                        val skipped = synchronized(writes) {
                            if (!writes.accepts(sequence, entry.extensionPackage)) return@runCatching
                            dropped
                        }
                        append(context, entry, recordSettings)
                        if (skipped > 0L) {
                            append(context, entry.copy(level = "WARN", category = "Manager", extension = null,
                                ruleId = null, message = "日志写入队列已满，省略 $skipped 条记录"), null)
                            synchronized(writes) { dropped -= skipped }
                        }
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            synchronized(writes) { if (writes.accepts(sequence, entry.extensionPackage)) dropped++ }
        }
    }
    private fun append(context: Context, entry: LogEntry, recordSettings: ExtensionRecordSettings?) {
        val directory = directory(context).apply { mkdirs() }
        val current = File(directory, "current.jsonl")
        if (entry.extension == null && current.length() >= 512 * 1024) {
            val previous = File(directory, "previous.jsonl")
            check(!previous.exists() || previous.delete())
            check(current.renameTo(previous))
        }
        val json = JSONObject().put("time", entry.time).put("level", entry.level).put("category", entry.category)
            .put("package", entry.pkg).put("process", entry.process).put("message", entry.message)
        entry.ruleId?.let { json.put("ruleId", it) }
        entry.extension?.let { json.put("extension", it.name) }
        if (entry.extension != null) BoundedLogFiles.append(File(directory, "extensions/${entry.pkg}"),
            json.toString(), recordSettings?.cacheBytes ?: 64L * 1024 * 1024)
        else current.appendText(json.toString() + "\n", Charsets.UTF_8)
    }
    fun read(context: Context, packageName: String? = null, ruleId: String? = null, extensionsOnly: Boolean = false): List<LogEntry> = synchronized(lock) {
        val latest = java.util.PriorityQueue<LogEntry>(compareBy { it.time })
        var chars = 0
        fun accept(entry: LogEntry) {
            if (!entry.matchesFilter(packageName, ruleId, extensionsOnly)) return
            latest.add(entry); chars += entry.message.length
            while (latest.size > 1500 || chars > 4 * 1024 * 1024) chars -= latest.remove().message.length
        }
        val root = directory(context)
        val files = BoundedLogFiles.files(root) + extensionFiles(context, packageName)
        BoundedLogFiles.recentLines(files).forEach { line -> runCatching { decode(line) }.getOrNull()?.let(::accept) }
        latest.sortedByDescending { it.time }
    }
    /** Queue behind pending appends; release the lock before storage-provider I/O. */
    internal fun snapshot(context: Context): LogSnapshot =
        awaitLogSnapshot(worker, 50_000) { synchronized(lock) { snapshotLocked(context) } }

    private fun snapshotLocked(context: Context): LogSnapshot {
        val jsonl = buildString {
            listOf("previous.jsonl", "current.jsonl").forEach { name ->
                val file = File(directory(context), name)
                if (file.isFile) {
                    val text = file.readText(Charsets.UTF_8)
                    append(text)
                    if (text.isNotEmpty() && !text.endsWith('\n')) append('\n')
                }
            }
        }
        var unreadable = 0
        val entries = jsonl.lineSequence().filter(String::isNotBlank).mapNotNull { line ->
            runCatching { decode(line) }.getOrElse { unreadable++; null }
        }.toList()
        val extensionFiles = extensionFiles(context)
        var count = 0
        val archive = if (extensionFiles.isEmpty()) null else File.createTempFile("extension-logs-", ".zip", context.cacheDir).also { target ->
            try {
                java.util.zip.ZipOutputStream(target.outputStream()).use { zip ->
                    extensionFiles.forEach { file ->
                        zip.putNextEntry(java.util.zip.ZipEntry("extensions/${file.parentFile!!.name}/${file.name}"))
                        file.bufferedReader(Charsets.UTF_8).useLines { lines -> lines.forEach { line ->
                            if (Thread.currentThread().isInterrupted) throw InterruptedException("日志快照已取消")
                            zip.write((line + "\n").toByteArray(Charsets.UTF_8)); count++
                        } }
                        zip.closeEntry()
                    }
                }
            } catch (error: Throwable) { target.delete(); throw error }
        }
        return LogSnapshot(entries, jsonl, unreadable, archive, count)
    }
    private fun extensionFiles(context: Context, pkg: String? = null): List<File> {
        val root = File(directory(context), "extensions")
        return if (pkg != null) BoundedLogFiles.files(File(root, pkg))
        else root.listFiles().orEmpty().filter(File::isDirectory).flatMap(BoundedLogFiles::files)
    }
    private fun decode(line: String): LogEntry {
        val json = JSONObject(line)
        return LogEntry(json.getLong("time"), json.getString("level"), json.getString("category"),
            json.getString("package"), json.getString("process"), json.getString("message"),
            json.optString("ruleId").takeIf(String::isNotEmpty), CustomExtension.fromWire(json.optString("extension")))
    }
    fun clear(context: Context) = synchronized(lock) {
        synchronized(writes) {
            writes.clearAll()
            dropped = 0L
        }
        extensionFiles(context).forEach { check(it.delete()) { "扩展记录清空失败" } }
        listOf("previous.jsonl", "current.jsonl").forEach { name ->
            val file = File(directory(context), name)
            check(!file.exists() || file.delete()) { "日志清空失败" }
        }
    }

    /** Clears one app's extension records; manager-wide and other apps' records are kept. */
    fun clearExtensions(context: Context, pkg: String) = synchronized(lock) {
        require(pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) { "应用包名无效" }
        synchronized(writes) { writes.clearExtensions(pkg) }
        extensionFiles(context, pkg).forEach { check(it.delete()) { "扩展记录清空失败" } }
        // Older hosts wrote algorithm summaries into the two shared manager log files.
        BoundedLogFiles.files(directory(context)).forEach { file ->
            removeLogLines(file) { line ->
                try { decode(line).extensionPackage == pkg } catch (_: Exception) { false }
            }
        }
    }
}
