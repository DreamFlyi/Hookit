package com.dreamfly.hookit.core

import java.nio.ByteBuffer
import java.security.Key
import java.util.Base64

/** Never consumes buffers, calls an arbitrary object's toString(), or copies an unbounded array. */
class ExtensionValueFormatter(private val settings: ExtensionRecordSettings) {
    private val limit = settings.maxChars
    fun bytes(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): String {
        if (offset < 0 || length < 0 || offset > data.size || length > data.size - offset) return "<invalid range>"
        val count = minOf(length, maxOf(1, limit / 8))
        val copy = data.copyOfRange(offset, offset + count)
        return buildString {
            append("bytes[$length] UTF-8=").append(copy.toString(Charsets.UTF_8))
            if (settings.hex) append("\nHEX=").append(copy.joinToString("") { "%02x".format(it.toInt() and 255) })
            if (settings.base64) append("\nBase64=").append(Base64.getEncoder().encodeToString(copy))
            if (count < length) append("\n… truncated ${length - count} bytes")
        }.take(limit)
    }
    fun value(value: Any?): String = when (value) {
        null -> "null"
        is String -> value.take(limit)
        is Char -> value.toString()
        is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double -> value.toString()
        is ByteArray -> bytes(value)
        is CharArray -> String(value, 0, minOf(value.size, limit))
        is ByteBuffer -> {
            val duplicate = value.duplicate()
            val size = duplicate.remaining()
            val copy = ByteArray(minOf(size, maxOf(1, limit / 8)))
            duplicate.get(copy)
            "ByteBuffer remaining=$size ${bytes(copy)}"
        }
        is javax.crypto.spec.IvParameterSpec -> "IV=${bytes(value.iv)}"
        is javax.crypto.spec.GCMParameterSpec -> "tagBits=${value.tLen} IV=${bytes(value.iv)}"
        is javax.crypto.spec.PBEParameterSpec -> "iterations=${value.iterationCount} salt=${bytes(value.salt)}"
        is Key -> "${value.algorithm}/${value.format}\n${value.encoded?.let(::bytes) ?: "<non-exportable key>"}"
        is Array<*> -> value.take(16).joinToString(prefix = "[", postfix = "]") { shallow(it) }.take(limit)
        else -> "<${value.javaClass.name}>"
    }.take(limit)

    private fun shallow(value: Any?): String = when (value) {
        is Array<*> -> "<array[${value.size}]>"
        else -> value(value).take(minOf(limit, 512))
    }

    fun arguments(args: Array<Any?>): String = buildString {
        args.take(16).forEachIndexed { index, value ->
            if (length < limit) append("arg[$index]=").append(value(value).take(limit - length)).append('\n')
        }
    }.take(limit)
}

/** A bounded queue separate from the host and Binder threads. Overflow is visible, never blocking. */
class ExtensionRecordBuffer(private val settings: ExtensionRecordSettings,
    private val nanoTime: () -> Long = System::nanoTime) {
    data class Entry(val feature: CustomExtension, val text: String)
    private val entries = ArrayDeque<Entry>()
    private val dropped = linkedMapOf<CustomExtension, Long>()
    private var bytes = 0
    private var second = Long.MIN_VALUE
    private var count = 0
    private var closed = false
    private val maxBytes = if (settings.unlimitedCache) ExtensionRecordSettings.UNLIMITED_QUEUE_BYTES
        else minOf(settings.maxCacheMb * 1024 * 1024, ExtensionRecordSettings.UNLIMITED_QUEUE_BYTES)
    private val rate = if (settings.unlimitedRate) Int.MAX_VALUE else settings.eventsPerSecond
    private val maxEntries = if (settings.unlimitedRate) 4096 else 256
    val drainBatch get() = if (settings.unlimitedRate) 120 else 30

    @Synchronized fun acquire(feature: CustomExtension, content: Boolean = true): Boolean {
        if (closed || !settings.enabled || content && !settings.captureValues) return false
        val now = nanoTime() / 1_000_000_000L
        if (second != now) { second = now; count = 0 }
        if (++count > rate || entries.size >= maxEntries || bytes >= maxBytes) {
            dropped[feature] = (dropped[feature] ?: 0L).let { if (it == Long.MAX_VALUE) it else it + 1 }
            return false
        }
        return true
    }
    @Synchronized fun add(feature: CustomExtension, text: String) {
        if (closed || !settings.enabled) return
        val entry = Entry(feature, if (text.length <= settings.maxChars) text else text.take(settings.maxChars - 16) + "\n…内容已截断")
        val size = entry.text.toByteArray(Charsets.UTF_8).size
        if (entries.size >= maxEntries || bytes + size > maxBytes) {
            dropped[feature] = (dropped[feature] ?: 0) + 1
        } else { entries.addLast(entry); bytes += size }
    }
    @Synchronized fun drain(max: Int = 30): List<Entry> = buildList {
        require(max > 0)
        while (size < max && entries.isNotEmpty()) {
            val entry = entries.removeFirst()
            bytes -= entry.text.toByteArray(Charsets.UTF_8).size
            add(entry)
        }
        val iterator = dropped.iterator()
        while (size < max && iterator.hasNext()) {
            val item = iterator.next()
            add(Entry(item.key, "详细记录限流/队列已满，省略 ${item.value} 条；调用统计不受影响"))
            iterator.remove()
        }
    }
    @Synchronized fun close() { closed = true; entries.clear(); dropped.clear(); bytes = 0 }
}
