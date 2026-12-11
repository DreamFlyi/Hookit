package com.dreamfly.hookit.core

import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

data class PatchDexEntry(val name: String, val version: String, val size: Long, val sha256: String)

data class PatchReport(val format: String, val sha256: String, val entries: List<PatchDexEntry>)

/** Reads the selected bytes once. The caller owns the stream, including on validation failure. */
object PatchInspector {
    private const val BUFFER = 64 * 1024
    private const val MAX_ARCHIVE_ENTRIES = 32768
    private const val CENTRAL_LIMIT = 4 * 1024 * 1024
    private const val FOOTER_LIMIT = 22 + 65535
    private val dexName = Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")

    fun inspect(input: InputStream): PatchReport = inspect(input, DumpLimits.MAX_TOTAL, DumpLimits.MAX_TOTAL)

    internal fun inspect(input: InputStream, inputLimit: Long, inflatedLimit: Long): PatchReport {
        val source = input.buffered(BUFFER)
        source.mark(4)
        val magic = ByteArray(4)
        readFully(source, magic, 0, magic.size, "文件头不完整")
        source.reset()
        val buffer = ByteArray(BUFFER)
        if (magic.contentEquals("dex\n".toByteArray())) {
            val entry = inspectDex("classes.dex", source, minOf(inputLimit, DumpLimits.MAX_DEX), buffer)
            return PatchReport("DEX", entry.sha256, listOf(entry))
        }
        require(magic.contentEquals(byteArrayOf(0x50, 0x4b, 3, 4)) ||
            magic.contentEquals(byteArrayOf(0x50, 0x4b, 5, 6))) { "请选择标准 DEX 或包含 classes*.dex 的 APK/ZIP" }
        val raw = ArchiveInput(source, inputLimit)
        val results = linkedMapOf<String, PatchDexEntry>()
        val metadata = mutableMapOf<String, LocalDex>()
        var count = 0
        var paddingRecords = 0
        var remaining = inflatedLimit
        var nextLocal = 0L
        // ZipInputStream owns its inflater. ArchiveInput leaves the caller's stream open.
        ZipInputStream(raw).use { zip ->
            try {
                while (true) {
                    active()
                    val entry = zip.nextEntry ?: break
                    require(++count <= MAX_ARCHIVE_ENTRIES) { "ZIP 条目数量超限" }
                    val start = nextLocal
                    require(raw.littleEndian(start, 4) == 0x04034b50L) { "ZIP 本地条目位置无效" }
                    val descriptor = raw.littleEndian(start + 6, 2) and 8L != 0L
                    val dataStart = start + 30 + raw.littleEndian(start + 26, 2) + raw.littleEndian(start + 28, 2)
                    val name = entry.name
                    if (dexName.matches(name)) {
                        require(name !in results) { "ZIP 中存在重名 DEX：$name" }
                        require(results.size < DumpLimits.MAX_FILES) { "ZIP 中 DEX 数量超限" }
                        val result = inspectDex(name, zip, minOf(DumpLimits.MAX_DEX, remaining), buffer)
                        remaining -= result.size
                        results[name] = result
                        metadata[name] = LocalDex(entry.crc, entry.compressedSize, result.size, entry.method, start)
                    } else {
                        while (true) {
                            val n = readChunk(zip, buffer)
                            if (n < 0) break
                            remaining -= n
                            require(remaining >= 0) { "ZIP 解压总量超限" }
                        }
                    }
                    // Android's ZIP writer fills gaps with anonymous empty local records.
                    // These consume the physical-entry budget but have no central entry.
                    if (name.isEmpty()) {
                        require(entry.method == ZipEntry.STORED && entry.size == 0L && entry.compressedSize == 0L) {
                            "ZIP 匿名条目含有数据"
                        }
                        paddingRecords++
                    }
                    nextLocal = dataStart + entry.compressedSize
                    if (descriptor) {
                        nextLocal += if (raw.littleEndian(nextLocal, 4) == 0x08074b50L) 16 else 12
                    }
                }
                // A ZIP reader can stop before an APK signing block or the central directory.
                while (readChunk(raw, buffer) >= 0) { /* hash all remaining bytes */ }
            } catch (e: ZipException) {
                throw IllegalArgumentException("ZIP 条目损坏：${e.message.orEmpty()}", e)
            } catch (e: EOFException) {
                throw IllegalArgumentException("ZIP 条目数据不完整", e)
            }
        }
        verifyDirectory(raw, count - paddingRecords, metadata)
        require(results.isNotEmpty()) { "APK/ZIP 根目录没有标准 classes*.dex" }
        return PatchReport("APK/ZIP", raw.sha256.digest().hex(), results.values.toList())
    }

    private fun inspectDex(name: String, input: InputStream, limit: Long, buffer: ByteArray): PatchDexEntry {
        val header = ByteArray(DexHeader.CONTAINER_HEADER_SIZE)
        readFully(input, header, 0, DexHeader.SIZE, "$name：DEX 文件头不完整")
        val version = String(header, 4, 3, Charsets.US_ASCII)
        val headerSize = if (version == "041") DexHeader.CONTAINER_HEADER_SIZE else DexHeader.SIZE
        readFully(input, header, DexHeader.SIZE, headerSize - DexHeader.SIZE, "$name：DEX 041 文件头不完整")
        val expected = try {
            DexHeader.fileSize(header, limit).toLong()
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("$name：${e.message}", e)
        }
        val sha1 = MessageDigest.getInstance("SHA-1")
        val adler = Adler32()
        val sha256 = MessageDigest.getInstance("SHA-256")
        sha1.update(header, 32, headerSize - 32)
        adler.update(header, 12, headerSize - 12)
        sha256.update(header, 0, headerSize)
        var size = headerSize.toLong()
        while (true) {
            val n = readChunk(input, buffer)
            if (n < 0) break
            size += n
            require(size <= expected) { "$name：实际长度超过 DEX 文件头声明的 $expected 字节" }
            sha1.update(buffer, 0, n)
            adler.update(buffer, 0, n)
            sha256.update(buffer, 0, n)
        }
        require(size == expected) { "$name：DEX 不完整，声明 $expected 字节，实际 $size 字节" }
        require(sha1.digest().contentEquals(header.copyOfRange(12, 32))) { "$name：SHA-1 签名不匹配" }
        val stored = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(8)
        require(adler.value.toInt() == stored) { "$name：Adler-32 校验和不匹配" }
        return PatchDexEntry(name, version, size, sha256.digest().hex())
    }

    private data class LocalDex(val crc: Long, val compressed: Long, val size: Long, val method: Int, val offset: Long)

    /** ZipInputStream only checks local entries. Match the DEX listings used by ZIP-file readers. */
    private fun verifyDirectory(raw: ArchiveInput, localCount: Int, dex: Map<String, LocalDex>) {
        val tail = raw.tail()
        val view = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(index: Int) = view.getShort(index).toInt() and 0xffff
        fun u32(index: Int) = view.getInt(index).toLong() and 0xffff_ffffL
        val footer = (tail.size - 22 downTo maxOf(0, tail.size - FOOTER_LIMIT)).firstOrNull {
            view.getInt(it) == 0x06054b50 && it + 22 + u16(it + 20) == tail.size
        } ?: throw IllegalArgumentException("ZIP 中央目录结束记录缺失或不完整")
        require(u16(footer + 4) == 0 && u16(footer + 6) == 0) { "不支持分卷 ZIP" }
        require(u16(footer + 8) == localCount && u16(footer + 10) == localCount) { "ZIP 中央目录条目数量不匹配" }
        val length = u32(footer + 12)
        require(length <= CENTRAL_LIMIT) { "ZIP 中央目录超过 4 MiB 上限" }
        val directoryOffset = u32(footer + 16)
        require(directoryOffset + length == raw.size - (tail.size - footer)) { "ZIP 中央目录位置无效" }
        var pos = footer - length.toInt()
        val seen = HashSet<String>()
        repeat(localCount) {
            active()
            require(pos >= 0 && pos + 46 <= footer && view.getInt(pos) == 0x02014b50) { "ZIP 中央目录条目不完整" }
            val nameLength = u16(pos + 28)
            val end = pos + 46 + nameLength + u16(pos + 30) + u16(pos + 32)
            require(end <= footer) { "ZIP 中央目录条目越界" }
            val name = String(tail, pos + 46, nameLength, Charsets.UTF_8)
            if (dexName.matches(name)) {
                val local = dex[name]
                require(seen.add(name) && local != null && u16(pos + 10) == local.method &&
                    u32(pos + 16) == local.crc && u32(pos + 20) == local.compressed &&
                    u32(pos + 24) == local.size && u32(pos + 42) == local.offset) {
                    "$name：ZIP 中央目录与本地条目不一致"
                }
            }
            pos = end
        }
        require(pos == footer && seen == dex.keys) { "ZIP 中央目录与 DEX 条目不一致" }
    }

    /** Keeps just the bounded directory and EOCD window, including the optional archive comment. */
    private class ArchiveInput(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        val sha256 = MessageDigest.getInstance("SHA-256")
        var size = 0L
            private set
        private val ring = ByteArray(CENTRAL_LIMIT + FOOTER_LIMIT)
        private var next = 0
        private val single = ByteArray(1)

        override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

        override fun read(bytes: ByteArray, off: Int, len: Int): Int {
            active()
            val n = super.read(bytes, off, len)
            if (n <= 0) {
                require(n < 0 || len == 0) { "文件读取没有进展" }
                return n
            }
            size += n
            require(size <= limit) { "APK/ZIP 文件大小超限" }
            sha256.update(bytes, off, n)
            // The inspector's input buffers are smaller than the retention window.
            val first = minOf(n, ring.size - next)
            bytes.copyInto(ring, next, off, off + first)
            bytes.copyInto(ring, 0, off + first, off + n)
            next = (next + n) % ring.size
            return n
        }

        fun tail(): ByteArray {
            if (size < ring.size) return ring.copyOf(size.toInt())
            return ByteArray(ring.size).also {
                ring.copyInto(it, 0, next)
                ring.copyInto(it, ring.size - next, 0, next)
            }
        }

        fun littleEndian(offset: Long, width: Int): Long {
            require(offset >= maxOf(0L, size - ring.size) && offset + width <= size) { "ZIP 本地记录不完整" }
            var value = 0L
            for (i in 0 until width) {
                val index = ((offset + i) % ring.size).toInt()
                value = value or ((ring[index].toLong() and 255) shl (8 * i))
            }
            return value
        }

        override fun close() = Unit
    }

    private fun readFully(input: InputStream, bytes: ByteArray, start: Int, length: Int, failure: String) {
        var offset = start
        while (offset < start + length) {
            active()
            val n = input.read(bytes, offset, start + length - offset)
            require(n > 0) { failure }
            offset += n
        }
    }

    private fun readChunk(input: InputStream, buffer: ByteArray): Int {
        active()
        return input.read(buffer).also { require(it != 0) { "文件读取没有进展" } }
    }

    private fun active() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("补丁检查已取消")
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
}
