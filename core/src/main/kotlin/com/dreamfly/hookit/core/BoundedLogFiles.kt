package com.dreamfly.hookit.core

import java.io.File

/** Called by one serialized owner. The total retained bytes never exceed the configured budget. */
object BoundedLogFiles {
    fun files(directory: File) = listOf(File(directory, "previous.jsonl"), File(directory, "current.jsonl")).filter(File::isFile)
    fun recentLines(files: List<File>, budgetBytes: Int = 8 * 1024 * 1024): Sequence<String> = sequence {
        require(budgetBytes > 0)
        var remaining = budgetBytes
        for (file in files.sortedByDescending { it.lastModified() }) {
            if (remaining <= 0) break
            val complete = java.io.RandomAccessFile(file, "r").use { input ->
                val length = input.length()
                val count = minOf(length, remaining.toLong()).toInt()
                val start = length - count
                val onBoundary = start == 0L || run {
                    input.seek(start - 1)
                    input.read() == '\n'.code
                }
                input.seek(start)
                val bytes = ByteArray(count)
                input.readFully(bytes)
                remaining -= count
                val text = bytes.toString(Charsets.UTF_8)
                if (onBoundary) text else text.substringAfter('\n', "")
            }
            yieldAll(complete.lineSequence().filter(String::isNotBlank))
        }
    }
    fun append(directory: File, line: String, maxBytes: Long) {
        require(maxBytes >= 4096)
        val encoded = (line.trimEnd('\n') + "\n").toByteArray(Charsets.UTF_8)
        val half = maxBytes / 2
        require(encoded.size <= half) { "单条日志超过留存分片上限" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建扩展日志目录" }
        val current = File(directory, "current.jsonl")
        val previous = File(directory, "previous.jsonl")
        if (previous.length() > half) check(previous.delete())
        if (current.length() + encoded.size > half) {
            check(!previous.exists() || previous.delete())
            if (current.length() > half) check(current.delete())
            else check(current.renameTo(previous))
        }
        current.appendBytes(encoded)
    }
}
