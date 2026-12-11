package com.dreamfly.hookit.runtime

import android.os.Process
import com.dreamfly.hookit.core.DexHeader
import com.dreamfly.hookit.core.DumpLimits
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal interface MemoryReader : AutoCloseable {
    fun read(address: Long, buffer: ByteArray, size: Int): Boolean
    override fun close() {}
}

internal class DexMemoryAccessDenied(cause: Exception) : IOException("宿主内存读取被系统拒绝", cause)

/** A readable mapping from `/proc/self/maps`, used to reject pointers that cannot hold an image. */
internal data class MemoryRegion(val start: Long, val end: Long, val readable: Boolean, val path: String)

internal object DexMemory {
    fun open(policy: com.dreamfly.hookit.core.StealthPolicy): MemoryReader {
        if (!NativeMemory.available) throw DexMemoryAccessDenied(IOException(
            "直接系统调用原生库不可用：${NativeMemory.failure.orEmpty()}"))
        return KernelMemoryReader(!policy.minimalProc, nativeAccess)
    }

    private val nativeAccess = object : KernelMemoryAccess {
        override fun copy(address: Long, output: ByteArray, size: Int) = NativeMemory.copy(address, output, size)
        override fun openProc() = NativeMemory.openProcMemory()
        override fun copyProc(fd: Int, address: Long, output: ByteArray, size: Int) = NativeMemory.copyProcMemory(fd, address, output, size)
        override fun closeProc(fd: Int) = NativeMemory.closeProcMemory(fd)
    }

    /** Sorted, merge-free snapshot of the readable mappings, newest kernel view. */
    fun regions(includeSystem: Boolean = false): List<MemoryRegion> =
        NativeMemory.readMaps().toString(Charsets.UTF_8).lineSequence().mapNotNull { line ->
            parseRegion(line)?.takeUnless { !includeSystem && it.isSystemImage() }
        }.sortedBy { it.start }.toList()

    internal fun parseRegion(line: String): MemoryRegion? {
        val fields = line.trim().split(WHITESPACE, limit = 6)
        if (fields.size < 5) return null
        val range = fields[0].split('-', limit = 2)
        if (range.size != 2) return null
        val start = range[0].toLongOrNull(16) ?: return null
        val end = range[1].toLongOrNull(16) ?: return null
        if (start < 0 || end <= start) return null
        return MemoryRegion(start, end, fields[1].startsWith('r'), fields.getOrNull(5).orEmpty())
    }

    private fun MemoryRegion.isSystemImage() = SYSTEM_PATHS.any(path::startsWith) ||
        path.contains("/${com.dreamfly.hookit.core.Contract.MANAGER_PACKAGE}-")
    private fun MemoryRegion.isHeap() = path.isEmpty() || path.startsWith("[anon:") || path == "[heap]"
    private val WHITESPACE = Regex("\\s+")
    private val SYSTEM_PATHS = listOf("/apex/", "/system/", "/vendor/", "/data/dalvik-cache/")
    internal const val SCAN_BYTES = 128L * 1024 * 1024

    /** Progress through one fixed mapping snapshot; byte-budget slices never wait for new loads. */
    class ScanCursor(var mappings: Long = 0, var heap: Long = 0) {
        val pending get() = mappings != 0L || heap != 0L
        var mappingsComplete = false
        var heapComplete = false
    }

    class Scanner(private val memory: MemoryReader, private val checkActive: () -> Unit,
        private val report: (String) -> Unit,
        /** Shared by the discovery strategies within one pass. */
        private val seen: MutableSet<Long> = mutableSetOf(),
        private val pointerWidth: () -> Int = { if (Process.is64Bit()) 8 else 4 },
        private val cursor: ScanCursor = ScanCursor()) {
        private val header = ByteArray(DexHeader.CONTAINER_HEADER_SIZE)
        private var pointerBudget = 400_000
        private var scanned = 0L
        private var scanBudget = SCAN_BYTES
        private var imageCount = 0
        // Cookie capture and class-name discovery do not need a broad-scan transfer buffer.
        private val block by lazy(LazyThreadSafetyMode.NONE) { ByteArray(BLOCK) }
        private val wordsBuffer = ByteArray(1024)
        private val wordsView = ByteBuffer.wrap(wordsBuffer).order(ByteOrder.LITTLE_ENDIAN)

        val images: Int get() = imageCount
        /** Continue the same snapshot with a fresh byte budget, retaining discovered addresses. */
        fun resetBudget(bytes: Long = SCAN_BYTES) { scanBudget = bytes.coerceIn(0, SCAN_BYTES); pointerBudget = 400_000; scanned = 0 }

        /**
         * mCookie[1..] contains art::DexFile*, not the image address. Inspect a bounded
         * prefix for adjacent Begin()/Size() fields, then validate the DEX header and size.
         * No SDK-specific offset, vtable call, maps dependency, or raw pointer dereference.
         * Unresolved owners alone may enter the explicitly enabled wrapper-graph fallback.
         */
        fun scanCookies(seeds: LongArray, consume: (MemoryReader, Long, Int) -> Unit): LongArray {
            val unresolved = ArrayList<Long>()
            val width = pointerWidth()
            for (index in 0 until minOf(seeds.size, ArtDexCookie.MAX_POINTERS)) {
                val cookie = seeds[index]
                checkActive()
                var bytes = 32 * width
                while (bytes >= 2 * width && !memory.read(cookie, wordsBuffer, bytes)) bytes = bytes / 2 / width * width
                var found = false
                if (bytes >= 2 * width) {
                    fun word(offset: Int) = if (width == 8) wordsView.getLong(offset) else wordsView.getInt(offset).toLong() and 0xffffffffL
                    for (offset in 0 until bytes - width step width) {
                        val address = ArtDexCookie.pointer(word(offset)) ?: continue
                        val size = word(offset + width)
                        if (size !in DexHeader.SIZE.toLong()..DumpLimits.MAX_DEX) continue
                        if (visit(address, null, consume, expectedSize = size)) found = true
                    }
                }
                if (!found) unresolved += cookie
            }
            return unresolved.toLongArray()
        }

        /** Optional bounded indirection search for mCookie owners without a valid Begin()/Size() pair. */
        fun scanObjectGraph(seeds: LongArray, regions: List<MemoryRegion>, consume: (MemoryReader, Long, Int) -> Unit) {
            val inside = lookup(regions)
            val second = LinkedHashSet<Long>(256)
            for (seedIndex in 0 until minOf(seeds.size, ArtDexCookie.MAX_POINTERS)) {
                val cookie = seeds[seedIndex]
                checkActive()
                val words = readWords(cookie, 1024)
                var added = 0
                for (index in words.indices) {
                    val value = words[index]
                    if (!inside(value)) continue
                    if (second.add(value)) added++
                    if (added >= 32 || second.size >= 16384) break
                }
                if (second.size >= 16384) break
            }
            for (address in second) {
                checkActive()
                // A changed ART layout may expose Begin() without an adjacent Size(). The
                // first pointer can already be an image, not another wrapper to dereference.
                if (visit(address, inside, consume)) continue
                val words = readWords(address, 512)
                for (index in words.indices) visit(words[index], inside, consume)
            }
        }

        /**
         * Mapping pass. File names are not trusted: packers rename or delete their mappings, so
         * every readable private or non-container mapping is streamed in large blocks and searched
         * for the DEX magic instead of probing a single header per region.
         */
        fun scanMappings(regions: List<MemoryRegion>, consume: (MemoryReader, Long, Int) -> Unit) {
            if (cursor.mappingsComplete) return
            cursor.mappings = scanRegions(regions.filter { it.readable && !it.isSystemImage() && !it.isHeap() }, cursor.mappings, consume)
            cursor.mappingsComplete = cursor.mappings == 0L
        }

        fun scanHeap(regions: List<MemoryRegion>, consume: (MemoryReader, Long, Int) -> Unit) {
            if (cursor.heapComplete) return
            cursor.heap = scanRegions(regions.filter { it.readable && it.isHeap() }, cursor.heap, consume)
            cursor.heapComplete = cursor.heap == 0L
        }

        private fun scanRegions(regions: List<MemoryRegion>, resume: Long, consume: (MemoryReader, Long, Int) -> Unit): Long {
            for (region in regions) {
                checkActive()
                if (region.end <= resume) continue
                val start = maxOf(region.start, resume)
                if (region.end - start < 4) continue
                if (scanBudget <= 0) return start
                val next = stream(region.copy(start = start), consume)
                if (next < region.end) return next
            }
            return 0
        }

        /** Streams one region in blocks and validates every DEX magic found inside a block. */
        private fun stream(region: MemoryRegion, consume: (MemoryReader, Long, Int) -> Unit): Long {
            var address = region.start
            var retryUntil = region.start
            var index = 0
            while (address < region.end && scanBudget > 0) {
                checkActive()
                val chunk = if (address < retryUntil) PAGE - address % PAGE else BLOCK.toLong()
                var size = minOf(chunk, region.end - address, scanBudget).toInt()
                scanBudget -= size
                if (!memory.read(address, block, size)) {
                    if (address < retryUntil) { address += size; continue }
                    retryUntil = address + size
                    // A failed block may still start with a valid DEX. Retry its first page
                    // before advancing; skipping it used to lose images preceding a hole.
                    size = minOf(size.toLong(), PAGE - address % PAGE, scanBudget).toInt()
                    if (size <= 0) return address
                    scanBudget -= size
                    if (!memory.read(address, block, size)) { address += size; continue }
                }
                scanned += size
                var offset = 0
                while (offset <= size - 4) {
                    if (isMagic(block, offset)) {
                        visit(address + offset, null, consume)
                        // A false magic must not hide a real header immediately after it.
                        offset += 4
                    } else offset += 4
                }
                address += size
                index++
                if (index % 32 == 0) report("深度扫描 ${scanned / 1048576} MiB")
            }
            return address
        }

        /** Reads [size] bytes of pointer-sized words; returns the plausible values in order. */
        private fun readWords(address: Long, size: Int): LongArray {
            if (address <= 0x10000 || pointerBudget <= 0) return EMPTY
            pointerBudget--
            val width = pointerWidth()
            var count = size.coerceAtMost(wordsBuffer.size)
            // ART objects near the end of a mapping may not have 512 readable bytes after them.
            while (!memory.read(address, wordsBuffer, count)) {
                count = count / 2 / width * width
                if (count < width) return EMPTY
            }
            val values = LongArray(count / width)
            var used = 0
            for (offset in 0 until count - width + 1 step width) {
                val value = if (width == 8) wordsView.getLong(offset) else wordsView.getInt(offset).toLong() and 0xffffffffL
                // Low addresses are never mapped and high ones cannot hold an ART object.
                ArtDexCookie.pointer(value)?.let { values[used++] = it }
            }
            return when (used) { 0 -> EMPTY; values.size -> values; else -> values.copyOf(used) }
        }

        private fun visit(address: Long, inside: ((Long) -> Boolean)?, consume: (MemoryReader, Long, Int) -> Unit,
            expectedSize: Long? = null): Boolean {
            if (address <= 0) return false
            if (address in seen && expectedSize == null) return true
            if (inside != null && !inside(address)) return false
            checkActive()
            if (!memory.read(address, header, header.size)) {
                // A legacy header can be the last readable bytes in a mapping.
                if (!memory.read(address, header, DexHeader.SIZE)) return false
                java.util.Arrays.fill(header, DexHeader.SIZE, header.size, 0.toByte())
            }
            val probe = DexHeader.probe(header, DumpLimits.MAX_DEX)
            if (probe.size <= 0 || !probe.strict || probe.format != DexHeader.Format.DEX) return false
            if (expectedSize != null && probe.size.toLong() != expectedSize) return false
            // A previously exported address alone does not validate another owner's Size() field.
            if (address in seen) return true
            if (address > Long.MAX_VALUE - probe.size) return false
            // Sample the tail and the middle so a region that is only half mapped is rejected
            // before the transfer starts writing a truncated image.
            val sampleSize = minOf(tail.size, probe.size)
            if (!memory.read(address + probe.size - sampleSize, tail, sampleSize)) return false
            if (probe.size > sampleSize * 2 && !memory.read(address + probe.size / 2, middle, sampleSize)) return false
            consume(memory, address, probe.size)
            if (seen.add(address)) imageCount++
            return true
        }

        private fun lookup(regions: List<MemoryRegion>): (Long) -> Boolean {
            if (regions.isEmpty()) return { true }
            return { address ->
                var low = 0
                var high = regions.size - 1
                var found = false
                while (low <= high) {
                    val middle = (low + high) ushr 1
                    val region = regions[middle]
                    when {
                        address < region.start -> high = middle - 1
                        address >= region.end -> low = middle + 1
                        else -> { found = region.readable; break }
                    }
                }
                found
            }
        }

        private fun isMagic(buffer: ByteArray, offset: Int): Boolean =
            (buffer[offset] == 'd'.code.toByte() && buffer[offset + 1] == 'e'.code.toByte() &&
                buffer[offset + 2] == 'x'.code.toByte() && buffer[offset + 3] == '\n'.code.toByte()) ||
                (buffer[offset] == 'c'.code.toByte() && buffer[offset + 1] == 'd'.code.toByte() &&
                    buffer[offset + 2] == 'e'.code.toByte() && buffer[offset + 3] == 'x'.code.toByte())

        private val tail = ByteArray(DexHeader.SIZE)
        private val middle = ByteArray(DexHeader.SIZE)

        private companion object {
            val EMPTY = LongArray(0)
            // Must not exceed NativeMemory.copy's JNI limit.
            const val BLOCK = 64 * 1024
            const val PAGE = 4096L
        }
    }
}

private val memoryPermissionPattern = Regex("\\b(?:EACCES|EPERM)\\b", RegexOption.IGNORE_CASE)
internal fun isMemoryPermissionDenied(error: Throwable): Boolean {
    val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = error
    while (current != null && visited.add(current)) {
        val message = current.message.orEmpty()
        if (memoryPermissionPattern.containsMatchIn(message) || message.contains("Permission denied", true) ||
            message.contains("Operation not permitted", true)) return true
        current = current.cause
    }
    return false
}
