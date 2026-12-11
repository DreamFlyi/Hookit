package com.dreamfly.hookit.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.BitSet
import java.util.zip.Adler32

/** Verifies a standalone standard DEX and normalizes its signature and checksum before deduplication. */
object DexImage {
    private val idWidths = intArrayOf(4, 4, 12, 8, 8, 32)

    /** A refill changes code, while the header layout, ID tables and string data stay stable. */
    fun layoutKey(file: File, limit: Long): String? = RandomAccessFile(file, "r").use { data ->
        val header = ByteArray(minOf(data.length(), DexHeader.CONTAINER_HEADER_SIZE.toLong()).toInt())
        data.readFully(header)
        DexHeader.fileSize(header, limit, data.length())
        val view = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        if (view.getInt(96) == 0 || view.getInt(56) == 0) return@use null
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(header, 32, view.getInt(36) - 32)
        val buffer = ByteArray(65536)
        for ((index, width) in idWidths.withIndex()) {
            val offset = 56 + index * 8
            data.seek(view.getInt(offset + 4).toLong())
            var remaining = view.getInt(offset).toLong() * width
            while (remaining > 0) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("校验已取消")
                val count = minOf(buffer.size.toLong(), remaining).toInt()
                data.readFully(buffer, 0, count); hash.update(buffer, 0, count); remaining -= count
            }
        }
        // Offsets alone do not distinguish same-sized DEX with different class/member names.
        val ids = Window(data)
        val strings = Window(data)
        val length = data.length()
        var stringBytes = 0L
        for (index in 0 until view.getInt(56)) {
            val entry = view.getInt(60).toLong() + index.toLong() * 4
            var offset = (0..3).fold(0L) { value, byte -> value or (ids.byteAt(entry + byte).toLong() shl (byte * 8)) }
            require(offset in view.getInt(108).toLong() until length) { "Dex 字符串偏移无效" }
            var prefix = 0
            do {
                val value = strings.byteAt(offset++); hash.update(value.toByte())
                require(++prefix <= 5) { "Dex 字符串长度无效" }
            } while (value and 0x80 != 0)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("校验已取消")
                val value = strings.byteAt(offset++); hash.update(value.toByte())
                require(++stringBytes <= length) { "Dex 字符串表超过校验预算" }
                if (value == 0) break
            }
        }
        hash.digest().joinToString("") { "%02x".format(it) }
    }

    private class Window(private val file: RandomAccessFile) {
        private val buffer = ByteArray(65536)
        private val length = file.length()
        private var start = -1L
        private var count = 0
        fun byteAt(offset: Long): Int {
            require(offset >= 0 && offset < length) { "Dex 字符串数据不完整" }
            if (offset < start || offset >= start + count) {
                start = offset / buffer.size * buffer.size
                file.seek(start)
                count = minOf(buffer.size.toLong(), length - start).toInt()
                file.readFully(buffer, 0, count)
            }
            return buffer[(offset - start).toInt()].toInt() and 0xff
        }
    }

    fun prepare(file: File, limit: Long): String {
        RandomAccessFile(file, "rw").use { data ->
            val header = ByteArray(minOf(data.length(), DexHeader.CONTAINER_HEADER_SIZE.toLong()).toInt())
            data.readFully(header)
            val size = DexHeader.fileSize(header, limit, data.length())
            validateMap(data, ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN), size)
            val sha1 = MessageDigest.getInstance("SHA-1")
            readFrom(data, 32) { bytes, n -> sha1.update(bytes, 0, n) }
            data.seek(12); data.write(sha1.digest())
            val adler = Adler32()
            readFrom(data, 12) { bytes, n -> adler.update(bytes, 0, n) }
            data.seek(8); data.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(adler.value.toInt()).array())
            return digest(data)
        }
    }

    private fun validateMap(data: RandomAccessFile, header: ByteBuffer, size: Int) {
        val mapOffset = header.getInt(52)
        if (mapOffset == 0) return // Keep accepting existing mapless snapshots.
        data.seek(mapOffset.toLong())
        val count = Integer.reverseBytes(data.readInt())
        // A map type is a ushort and each type appears at most once.
        require(count in 2..65536) { "DEX map 条目数无效" }
        val mapSize = 4 + count * 12
        val mapEnd = mapOffset.toLong() + mapSize
        require(mapEnd <= size) { "DEX map 不完整" }
        val headerSize = header.getInt(36)
        if (headerSize == DexHeader.SIZE) {
            val dataStart = header.getInt(108).toLong()
            require(mapOffset >= dataStart && mapEnd <= dataStart + header.getInt(104)) { "DEX map 超出数据区" }
        }
        val entries = ByteBuffer.allocate(count * 12).order(ByteOrder.LITTLE_ENDIAN)
        data.readFully(entries.array())
        val types = BitSet()
        var previousEnd = 0L
        for (index in 0 until count) {
            val entry = index * 12
            val type = entries.getShort(entry).toInt() and 0xffff
            val items = entries.getInt(entry + 4)
            val start = entries.getInt(entry + 8)
            require(!types[type] && items > 0 && start >= previousEnd) { "DEX map 条目重复、顺序错误或重叠" }
            types.set(type)
            val width = when (type) {
                0 -> {
                    require(items == 1 && start == 0) { "DEX map 文件头不匹配" }
                    headerSize
                }
                in 1..idWidths.size -> {
                    val field = 56 + (type - 1) * 8
                    require(items == header.getInt(field) && start == header.getInt(field + 4)) { "DEX map 索引表与文件头不匹配" }
                    idWidths[type - 1]
                }
                0x1000 -> {
                    require(items == 1 && start == mapOffset) { "DEX map 自引用无效" }
                    mapSize
                }
                else -> 1 // Minimum width for variable-length items.
            }
            previousEnd = start + items.toLong() * width
            require(previousEnd <= size) { "DEX map 条目越界" }
        }
        require(types[0] && types[0x1000]) { "DEX map 缺少文件头或 map 自引用" }
        for (index in idWidths.indices) {
            require(types[index + 1] || header.getInt(56 + index * 8) == 0) { "DEX map 缺少文件头声明的索引表" }
        }
    }

    private fun digest(data: RandomAccessFile): String {
        val sha256 = MessageDigest.getInstance("SHA-256")
        readFrom(data) { bytes, n -> sha256.update(bytes, 0, n) }
        return sha256.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readFrom(data: RandomAccessFile, offset: Long = 0, update: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(65536)
        data.seek(offset)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("校验已取消")
            val n = data.read(buffer); if (n < 0) break
            update(buffer, n)
        }
    }
}
