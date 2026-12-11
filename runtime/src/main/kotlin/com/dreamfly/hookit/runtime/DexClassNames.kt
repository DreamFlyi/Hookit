package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.DexHeader
import com.dreamfly.hookit.core.DumpLimits
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/** Reads class_def/type_id/string_id tables through the kernel, never through ART cookie JNI. */
internal class DexClassNames(private val memory: MemoryReader, private val checkActive: () -> Unit) {
    private var remainingBytes = 32L * 1024 * 1024
    private var remainingNames = MAX_NAMES

    fun read(address: Long, size: Int): List<String> {
        if (remainingNames <= 0) return emptyList()
        if (address <= 0 || size < DexHeader.SIZE || address > Long.MAX_VALUE - size) throw IOException("DEX 类名表地址无效")
        val image = Image(address, size)
        val header = ByteArray(minOf(size, DexHeader.CONTAINER_HEADER_SIZE)) { image.byte(it).toByte() }
        val probe = DexHeader.probe(header, DumpLimits.MAX_DEX)
        if (!probe.strict || probe.format != DexHeader.Format.DEX || probe.size != size)
            throw IOException("DEX 类名表头无效：${probe.why.orEmpty()}")
        val strings = image.word(56); val stringOffset = image.word(60)
        val types = image.word(64); val typeOffset = image.word(68)
        val classes = image.word(96); val classOffset = image.word(100)
        val output = LinkedHashSet<String>()
        repeat(minOf(classes, remainingNames)) { index ->
            checkActive()
            remainingNames--
            val type = image.word(classOffset + index * 32)
            if (type >= types) throw IOException("DEX class_idx 越界")
            val string = image.word(typeOffset + type * 4)
            if (string >= strings) throw IOException("DEX descriptor_idx 越界")
            val data = image.word(stringOffset + string * 4)
            image.descriptor(data)?.let(output::add)
        }
        return output.toList()
    }

    private inner class Image(private val address: Long, private val size: Int) {
        private val pages = LinkedHashMap<Int, ByteArray>(16, .75f, true)
        private val encoded = ByteArray(MAX_DESCRIPTOR_BYTES + 2)

        fun byte(offset: Int): Int {
            if (offset !in 0 until size) throw IOException("DEX 类名数据越界")
            val start = offset / PAGE * PAGE
            val page = pages[start] ?: run {
                checkActive()
                val count = minOf(PAGE, size - start)
                if (remainingBytes < count) throw IOException("DEX 类名读取达到 32 MiB 预算")
                remainingBytes -= count
                val bytes = ByteArray(count)
                if (!memory.read(address + start, bytes, count)) throw IOException("DEX 类名镜像已失效或不可读")
                if (pages.size >= 16) pages.remove(pages.keys.first())
                pages[start] = bytes
                bytes
            }
            return page[offset - start].toInt() and 0xff
        }

        fun word(offset: Int): Int {
            if (offset < 0 || offset.toLong() + 4 > size) throw IOException("DEX 类名索引越界")
            val result = byte(offset).toLong() or (byte(offset + 1).toLong() shl 8) or
                (byte(offset + 2).toLong() shl 16) or (byte(offset + 3).toLong() shl 24)
            if (result > Int.MAX_VALUE) throw IOException("DEX 类名索引超限")
            return result.toInt()
        }

        fun descriptor(offset: Int): String? {
            var position = offset
            var units = 0L
            var shift = 0
            while (true) {
                val value = byte(position++)
                units = units or ((value and 0x7f).toLong() shl shift)
                if (value and 0x80 == 0) break
                shift += 7
                if (shift >= 35) throw IOException("DEX 字符串 ULEB128 无效")
            }
            if (units !in 1..MAX_DESCRIPTOR_BYTES.toLong()) throw IOException("DEX 类名字符串超限")
            var length = 0
            while (true) {
                val value = byte(position++)
                if (value == 0) break
                if (length >= MAX_DESCRIPTOR_BYTES) throw IOException("DEX 类名字符串未终止或超限")
                encoded[2 + length++] = value.toByte()
            }
            encoded[0] = (length ushr 8).toByte(); encoded[1] = length.toByte()
            val descriptor = DataInputStream(ByteArrayInputStream(encoded, 0, length + 2)).readUTF()
            if (descriptor.length.toLong() != units) throw IOException("DEX 类名 UTF-16 长度不匹配")
            if (!descriptor.startsWith('L') || !descriptor.endsWith(';')) return null
            val body = descriptor.substring(1, descriptor.length - 1)
            if (body.isEmpty() || body.startsWith('/') || body.endsWith('/') || body.contains("//") ||
                body.any { it == '.' || it == ';' || it == '[' || it == '\u0000' }) return null
            return body.replace('/', '.')
        }
    }

    companion object {
        const val MAX_NAMES = 65_536
        private const val MAX_DESCRIPTOR_BYTES = 4096
        private const val PAGE = 4096
    }
}
