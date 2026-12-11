package com.dreamfly.hookit.core

object HookLog {
    private const val MAX_VALUE = 600
    private const val MAX_ARGUMENTS = 2200
    private const val MAX_ARRAY_ITEMS = 16
    private const val HEX = "0123456789abcdef"

    fun arguments(args: Array<Any?>): String = buildString {
        append("args=[")
        val count = minOf(args.size, 16)
        for (index in 0 until count) {
            if (length >= MAX_ARGUMENTS) break
            if (index > 0) append(", ")
            append(index).append('=').append(value(args[index]))
        }
        if (args.size > count) append(", …")
        append(']')
    }.let { truncate(it, MAX_ARGUMENTS) }

    /** Never call arbitrary host toString methods, traverse collections, or retain host objects. */
    fun value(value: Any?): String = buildString {
        appendValue(value, 0)
    }.let { truncate(it, MAX_VALUE) }

    private fun StringBuilder.appendValue(value: Any?, depth: Int) {
        when (value) {
            null -> append("null")
            is String -> appendQuoted(value, '"')
            is Char -> appendQuoted(value.toString(), '\'')
            is Byte, is Short, is Int, is Long, is Float, is Double, is Boolean -> append(value.toString())
            else -> when {
                depth < 2 && value is ByteArray -> appendBytes(value)
                depth < 2 && value.javaClass.isArray -> {
                    val size = java.lang.reflect.Array.getLength(value)
                    append('[')
                    for (index in 0 until minOf(size, MAX_ARRAY_ITEMS)) {
                        if (length >= MAX_VALUE) break
                        if (index > 0) append(", ")
                        appendValue(java.lang.reflect.Array.get(value, index), depth + 1)
                    }
                    if (size > MAX_ARRAY_ITEMS) append(", …")
                    append(']')
                }
                else -> append(value.javaClass.name).append('@').append(Integer.toHexString(System.identityHashCode(value)))
            }
        }
    }

    private fun StringBuilder.appendBytes(bytes: ByteArray) {
        append("byte[").append(bytes.size).append("] {")
        for (index in 0 until minOf(bytes.size, MAX_ARRAY_ITEMS)) {
            if (index > 0) append(' ')
            val value = bytes[index].toInt() and 0xff
            append(HEX[value ushr 4]).append(HEX[value and 0xf])
        }
        if (bytes.size > MAX_ARRAY_ITEMS) append(" …")
        append('}')
    }

    private fun StringBuilder.appendQuoted(text: String, quote: Char) {
        append(quote)
        for (char in truncate(text, 512)) {
            if (length >= MAX_VALUE - 2) { append('…'); break }
            when (char) {
                quote, '\\' -> append('\\').append(char)
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.isISOControl() || char == '\u2028' || char == '\u2029') {
                    append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else append(char)
            }
        }
        append(quote)
    }

    internal fun truncate(text: String, limit: Int): String {
        if (text.length <= limit) return text
        if (limit <= 1) return "…".take(limit)
        val end = if (text[limit - 2].isHighSurrogate()) limit - 2 else limit - 1
        return text.substring(0, end) + '…'
    }
}
