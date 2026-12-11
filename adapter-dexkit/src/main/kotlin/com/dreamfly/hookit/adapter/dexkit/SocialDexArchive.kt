package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.DumpLimits
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A single DexKit input makes declarations and callers in other DEX files visible. */
internal object SocialDexArchive {
    // Bound native input payloads as well as temporary disk use. DexKit's indexes are additional
    // native allocations; these are not a claim about its total RSS. Copy/output buffers use 128 KiB.
    const val MAX_BYTES = 512L * 1024 * 1024
    const val MAX_IMAGES = DumpLimits.MAX_FILES
    private const val BUFFER_BYTES = 64 * 1024
    private val dexEntry = Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")

    private data class Image(val file: File, val entry: String?, val size: Long) {
        fun <T> read(block: (InputStream) -> T): T = if (entry == null) {
            file.inputStream().use(block)
        } else ZipFile(file).use { zip ->
            zip.getInputStream(requireNotNull(zip.getEntry(entry))).use(block)
        }
    }

    private data class Fingerprint(val sha256: String, val crc: Long)

    fun <T> use(paths: List<String>, scratchDir: File?, checkActive: () -> Unit,
        block: (String) -> T): T? {
        val images = mutableListOf<Image>()
        var total = 0L
        val distinctPaths = paths.distinct()
        var reusableApk = distinctPaths.singleOrNull()?.takeUnless { it.endsWith(".dex") }
        fun add(image: Image, input: InputStream) {
            checkActive()
            val compatible = DexScanner.scanCompatible(input, image.size, checkActive)
            if (!compatible) { reusableApk = null; return }
            checkBudget(images.size, total, image.size)
            images += image
            total += image.size
        }
        distinctPaths.forEach { path ->
            checkActive()
            val file = File(path)
            if (path.endsWith(".dex")) {
                val image = Image(file, null, file.length())
                file.inputStream().use { add(image, it) }
            } else ZipFile(file).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    checkActive()
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && dexEntry.matches(entry.name))
                        zip.getInputStream(entry).use { add(Image(file, entry.name, entry.size), it) }
                }
            }
        }
        if (images.isEmpty()) return null
        // A normal single APK already contains its complete DEX graph; avoid rebuilding it.
        reusableApk?.let { checkActive(); return block(it) }
        val directory = requireNotNull(scratchDir) { "合并 Dex 缺少扫描缓存目录" }
        require(directory.isDirectory || directory.mkdirs()) { "无法创建 Dex 扫描缓存目录" }
        val archive = File.createTempFile("social-", ".apk", directory)
        try {
            val buffer = ByteArray(BUFFER_BYTES)
            val seen = hashSetOf<String>()
            var index = 0
            ZipOutputStream(archive.outputStream().buffered(BUFFER_BYTES)).use { output ->
                for (image in images) {
                    checkActive()
                    // APK + runtime dumps often contain the same image. A repeated parser must
                    // not turn a unique dependency into an ambiguous role in the shared bridge.
                    val fingerprint = fingerprint(image, buffer, checkActive)
                    if (!seen.add(fingerprint.sha256)) continue
                    val name = if (index++ == 0) "classes.dex" else "classes$index.dex"
                    output.putNextEntry(ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = image.size
                        compressedSize = image.size
                        crc = fingerprint.crc
                    })
                    image.read { input -> copy(input, image.size, buffer, checkActive) { count -> output.write(buffer, 0, count) } }
                    output.closeEntry()
                }
            }
            checkActive()
            return block(archive.absolutePath)
        } finally {
            // The callback closes its bridge before the archive is removed, including cancellation.
            archive.delete()
        }
    }

    internal fun checkBudget(imageCount: Int, totalBytes: Long, nextBytes: Long) {
        require(imageCount >= 0 && totalBytes in 0..MAX_BYTES && nextBytes >= 0) { "无效 Dex 输入预算" }
        require(imageCount < MAX_IMAGES) { "结构扫描超过 $MAX_IMAGES 个 Dex 的预算" }
        require(nextBytes <= MAX_BYTES - totalBytes) { "结构扫描超过 512 MiB Dex 输入预算" }
    }

    private fun fingerprint(image: Image, buffer: ByteArray, checkActive: () -> Unit): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        image.read { input -> copy(input, image.size, buffer, checkActive) { count ->
            digest.update(buffer, 0, count)
            crc.update(buffer, 0, count)
        } }
        return Fingerprint(digest.digest().joinToString("") { "%02x".format(it) }, crc.value)
    }

    private fun copy(input: InputStream, size: Long, buffer: ByteArray, checkActive: () -> Unit,
        consume: (Int) -> Unit) {
        var copied = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) throw java.io.IOException("Dex 读取没有进展")
            require(count.toLong() <= size - copied) { "Dex 在扫描期间大小发生变化" }
            consume(count)
            copied += count
        }
        require(copied == size) { "Dex 在扫描期间被截断" }
    }
}
