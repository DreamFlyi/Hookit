package com.dreamfly.hookit.control

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Export verified images before ScanService consumes and deletes its temporary session. */
object DexExport {
    data class Result(val files: Int, val bytes: Long, val location: String)

    fun defaultDirectory(context: Context): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir, "dex-dump")

    internal fun export(context: Context, token: String, packageName: String, treeUri: String? = null,
        control: ExportControl = ExportControl()): Result {
        fun checkActive() = control.checkActive()
        checkActive()
        require(token.matches(Regex("[0-9a-f-]{36}"))) { "无效 Dump 会话" }
        require(packageName.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))) { "无效应用包名" }
        val sources = File(context.cacheDir, "dex-dump/$token").listFiles().orEmpty()
            .filter { it.isFile && it.name.matches(Regex("[0-9a-f]{64}\\.dex")) }.sortedBy { it.name }
        check(sources.isNotEmpty()) { "没有可导出的 Dex" }
        val folder = "${packageName}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())}_${token.take(8)}"
        val sizes = sources.associateWith { it.length() }
        val bytes = sizes.values.sum()
        if (treeUri.isNullOrBlank()) {
            val directory = exportLocal(defaultDirectory(context), folder, sizes, control)
            return Result(sources.size, bytes, directory.absolutePath)
        }
        val tree = Uri.parse(treeUri)
        require(DocumentsContract.isTreeUri(tree)) { "请通过目录选择器授权导出目录" }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        checkActive()
        val destination = requireNotNull(DocumentsContract.createDocument(context.contentResolver, parent,
            DocumentsContract.Document.MIME_TYPE_DIR, folder)) { "无法创建指定的导出目录" }
        try {
            sources.forEach { file ->
                checkActive()
                val outputUri = requireNotNull(DocumentsContract.createDocument(context.contentResolver,
                    destination, "application/octet-stream", file.name)) { "无法创建 Dex 导出文件" }
                val signal = android.os.CancellationSignal()
                control.onCancel { signal.cancel() }.use {
                    val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(outputUri, "w", signal)) {
                        "无法写入指定目录"
                    }
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                        copyVerified(file, output, sizes.getValue(file), control)
                    }
                }
            }
            checkActive()
            return Result(sources.size, bytes, destination.toString())
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }
            throw error
        }
    }

    /** Keep the batch under a temporary name until every image has been copied and verified. */
    internal fun exportLocal(parent: File, name: String, sizes: Map<File, Long>, control: ExportControl): File {
        control.checkActive()
        val parentPath = Files.createDirectories(parent.toPath())
        val staging = Files.createTempDirectory(parentPath, ".dex-export-")
        try {
            for ((file, size) in sizes) {
                control.checkActive()
                staging.resolve(file.name).toFile().outputStream().use { output ->
                    copyVerified(file, output, size, control)
                }
            }
            for (attempt in 0 until 1000) {
                control.checkActive()
                val destination = parentPath.resolve(if (attempt == 0) name else "${name}_$attempt")
                try {
                    return Files.move(staging, destination).toFile()
                } catch (error: FileSystemException) {
                    // Concurrent publishers can also get a nonempty-directory error on rename.
                    if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw error
                }
            }
            error("Dex 导出目录重名次数过多，请稍后重试")
        } finally {
            if (Files.exists(staging)) staging.toFile().deleteRecursively()
        }
    }

    private fun copyVerified(file: File, output: OutputStream, size: Long, control: ExportControl) {
        val hash = control.onCancel { output.close() }.use {
            file.inputStream().use { input -> copyExact(input, output, size, control::checkActive) }
        }
        check(hash == file.nameWithoutExtension) { "DEX 内容校验失败，请重新提取" }
    }

    internal fun copyExact(input: InputStream, output: OutputStream, expected: Long,
        checkActive: () -> Unit = ::checkActive): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var copied = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            check(count > 0) { "DEX 读取没有进展" }
            checkActive()
            check(copied + count <= expected) { "DEX 文件在导出期间发生变化" }
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            copied += count
        }
        check(copied == expected) { "DEX 文件不完整，请重新提取" }
        checkActive()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun checkActive() { check(!Thread.currentThread().isInterrupted) { "Dex 导出已取消" } }
}
