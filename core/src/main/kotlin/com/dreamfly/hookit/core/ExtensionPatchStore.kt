package com.dreamfly.hookit.core

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Content-addressed, app-private patch imports. Virtual paths are resolved only by our provider. */
object ExtensionPatchStore {
    const val PREFIX = "/@hookit/"
    const val MAX_BYTES = 16 * 1024 * 1024
    fun hash(path: String): String? = path.removePrefix(PREFIX).removeSuffix(".dex")
        .takeIf { path == "$PREFIX$it.dex" && it.matches(Regex("[0-9a-f]{64}")) }
    fun pruneUnused(directory: File, retainedPaths: Set<String>): Int {
        val keep = retainedPaths.mapNotNull(::hash).toSet()
        val parent = directory.canonicalFile
        var removed = 0
        directory.listFiles().orEmpty().filter { it.name.matches(Regex("[0-9a-f]{64}\\.dex")) }.forEach { file ->
            if (file.nameWithoutExtension !in keep && file.canonicalFile.parentFile == parent) {
                check(file.delete()) { "无法清理未引用补丁" }; removed++
            }
        }
        return removed
    }
    fun import(directory: File, source: InputStream): ExtensionPatch {
        check(directory.isDirectory || directory.mkdirs()) { "无法创建补丁目录" }
        val temporary = File.createTempFile("import-", ".tmp", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val header = ByteArray(8)
            var total = 0
            temporary.outputStream().use { output ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("补丁导入已取消")
                    val count = source.read(buffer)
                    if (count < 0) break
                    if (count == 0) throw java.io.IOException("读取补丁文件没有进展")
                    require(total + count <= MAX_BYTES) { "单个 DEX 不得超过 16 MiB" }
                    for (i in 0 until minOf(count, (header.size - total).coerceAtLeast(0))) header[total + i] = buffer[i]
                    total += count; digest.update(buffer, 0, count); output.write(buffer, 0, count)
                }
                output.flush(); output.fd.sync()
            }
            require(total >= 112 && header.copyOfRange(0, 4).contentEquals(byteArrayOf(100, 101, 120, 10)) && header[7] == 0.toByte()) {
                "请选择解压后的标准 .dex 文件，而不是 APK/ZIP 或其他文件"
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val destination = File(directory, "$hash.dex")
            val retained = directory.listFiles().orEmpty().filter { it.isFile && it != temporary && it != destination }.sumOf { it.length() }
            require(retained + total <= 256L * 1024 * 1024) { "此应用的补丁存储超过 256 MiB，请先移除不再使用的补丁配置" }
            try { Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return ExtensionPatch("$PREFIX$hash.dex", hash)
        } finally { temporary.delete() }
    }
    fun authorized(profile: AppProfile?, callerPackages: Set<String>, pkg: String, hash: String): Boolean =
        pkg in callerPackages && profile?.packageName == pkg && profile.enabled &&
            CustomExtension.HOT_FIX in profile.activeExtensions && profile.extensionSettings.patches.any {
                it.path == "$PREFIX$hash.dex" && it.sha256 == hash
            }
}
