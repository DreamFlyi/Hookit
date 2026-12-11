package com.dreamfly.hookit.core

/** Checks structure independently of checksums, which ART or a packer may leave stale. */
object DexHeader {
    const val SIZE = 112
    const val CONTAINER_HEADER_SIZE = 120
    const val COMPACT_HEADER_SIZE = 136
    // ART skips 036. Only interpret layouts for versions ART recognizes.
    private val VERSIONS = setOf("035", "037", "038", "039", "040", "041")
    private val TABLES = intArrayOf(44, 1, 56, 4, 64, 4, 72, 12, 80, 8, 88, 8, 96, 32, 104, 1)

    enum class Format { DEX, COMPACT_DEX, UNKNOWN }

    /**
     * `size` is always filled when the format is known. `strict` records whether the fixed part
     * and every table are internally consistent, and `why` explains a failure for the log.
     */
    data class Probe(val format: Format, val size: Int, val version: String, val strict: Boolean, val why: String?)

    fun fileSize(header: ByteArray, limit: Long, actualSize: Long? = null): Int {
        val probe = probe(header, limit)
        require(probe.format == Format.DEX) { probe.why ?: "不支持的 Dex 格式 ${probe.version}" }
        require(probe.size.toLong() in SIZE.toLong()..limit) { probe.why ?: "Dex 大小不完整或超限" }
        require(probe.strict) { probe.why ?: "Dex 头布局无效" }
        if (actualSize != null) require(probe.size.toLong() == actualSize) { "Dex 大小不完整或超限" }
        return probe.size
    }

    /** Never throws for a readable header: an unreadable one reports `size == 0`. */
    fun probe(header: ByteArray, limit: Long): Probe {
        if (header.size < SIZE) return Probe(Format.UNKNOWN, 0, "", false, "Dex 头不完整")
        val format = when {
            header[0] == 'd'.code.toByte() && header[1] == 'e'.code.toByte() && header[2] == 'x'.code.toByte() && header[3] == '\n'.code.toByte() -> Format.DEX
            header[0] == 'c'.code.toByte() && header[1] == 'd'.code.toByte() && header[2] == 'e'.code.toByte() && header[3] == 'x'.code.toByte() -> Format.COMPACT_DEX
            else -> return Probe(Format.UNKNOWN, 0, "", false, "无效 Dex 标识")
        }
        val version = String(header, 4, 3, Charsets.US_ASCII)
        if (header[7] != 0.toByte()) return Probe(format, 0, version, false, "无效 Dex 标识结尾")
        if (version !in VERSIONS && !version.all { it in '0'..'9' }) return Probe(format, 0, version, false, "无效 Dex 版本 $version")
        if (format == Format.DEX && version !in VERSIONS) return Probe(format, 0, version, false, "不支持的 Dex 版本 $version")
        if (format == Format.COMPACT_DEX && !version.all { it in '0'..'9' }) return Probe(format, 0, version, false, "无效 CompactDex 版本 $version")
        val size = word(header, 32)
        val headerSize = when {
            format == Format.COMPACT_DEX -> COMPACT_HEADER_SIZE
            version == "041" -> CONTAINER_HEADER_SIZE
            else -> SIZE
        }
        if (header.size < headerSize || size < headerSize || size.toLong() > limit) {
            return Probe(format, 0, version, false, "Dex 大小不完整或超限")
        }
        if (format == Format.COMPACT_DEX) {
            return Probe(format, size, version, false, "CompactDex 不能作为独立标准 DEX 导出")
        }
        val endian = word(header, 40)
        if (word(header, 36) != headerSize || endian != 0x12345678)
            return Probe(format, size, version, false, "无效 Dex 头布局")
        if (version == "041" && (word(header, 112) != size || word(header, 116) != 0)) {
            return Probe(format, size, version, false, "暂不支持多镜像 Dex 容器")
        }
        // Memory scanners probe many unrelated addresses. Keep the negative path allocation-light:
        // no ByteBuffer, Pair/list construction, or exception/stack trace for malformed tables.
        var index = 0
        while (index < TABLES.size) {
            val field = TABLES[index]
            val width = TABLES[index + 1]
            val count = word(header, field).toLong()
            val offset = word(header, field + 4).toLong()
            if (count < 0 || offset < 0 || (if (count == 0L) offset != 0L else offset < headerSize) ||
                offset + count * width > size || width != 1 && offset % 4 != 0L) {
                return Probe(format, size, version, false, "Dex 表越界或未对齐")
            }
            index += 2
        }
        val map = word(header, 52)
        if (map != 0 && (map < headerSize || map % 4 != 0 || map.toLong() + 4 > size)) {
            return Probe(format, size, version, false, "Dex map 越界")
        }
        return Probe(format, size, version, true, null)
    }

    private fun word(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or (bytes[offset + 3].toInt() shl 24)
}
