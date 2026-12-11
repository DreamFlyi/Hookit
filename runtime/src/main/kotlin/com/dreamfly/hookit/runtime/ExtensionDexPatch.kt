package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.ExtensionPatch
import com.dreamfly.hookit.core.DexHeader
import com.dreamfly.hookit.core.HookLease
import dalvik.system.BaseDexClassLoader
import dalvik.system.InMemoryDexClassLoader
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Validates the exact bytes that will be loaded, then commits all elements in one assignment. */
internal object ExtensionDexPatch {
    private const val MAX_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 64 * 1024 * 1024

    /** Known-size files need one heap array; provider streams remain bounded by the batch budget. */
    internal fun readBytes(input: InputStream, maximum: Int, expectedSize: Int? = null,
        allowed: () -> Boolean = { true }): ByteArray {
        require(maximum >= DexHeader.SIZE) { "DEX 补丁总大小超过 64 MiB" }
        fun active() { check(allowed()) { "补丁加载已取消" } }
        if (expectedSize != null) {
            require(expectedSize in DexHeader.SIZE..maximum) { "DEX 读取超限" }
            active()
            val bytes = ByteArray(expectedSize)
            var offset = 0
            while (offset < bytes.size) {
                active()
                val count = input.read(bytes, offset, bytes.size - offset)
                if (count < 0) throw IOException("DEX 文件读取不完整")
                if (count == 0) throw IOException("DEX 读取没有进展")
                offset += count
            }
            active()
            require(input.read() == -1) { "DEX 文件在读取时发生变化" }
            return bytes
        }
        val output = java.io.ByteArrayOutputStream(minOf(8192, maximum))
        val part = ByteArray(8192)
        while (true) {
            active()
            val count = input.read(part, 0, minOf(part.size, maximum - output.size() + 1))
            if (count < 0) break
            if (count == 0) throw IOException("DEX 读取没有进展")
            require(count <= maximum - output.size()) { "DEX 读取超限" }
            output.write(part, 0, count)
        }
        return output.toByteArray()
    }

    // ART DexFile calls array() for non-direct buffers; a read-only heap view throws there.
    // A private direct copy is both read-only and compatible with that loader contract.
    internal fun dexBuffer(bytes: ByteArray): ByteBuffer {
        val direct = ByteBuffer.allocateDirect(bytes.size)
        direct.put(bytes); direct.flip()
        return direct.asReadOnlyBuffer()
    }
    fun install(loader: ClassLoader, patches: List<ExtensionPatch>, open: ((ExtensionPatch) -> java.io.InputStream)? = null,
        allowed: () -> Boolean = { true }): HookLease {
        check(allowed()) { "补丁加载已取消" }
        require(loader is BaseDexClassLoader) { "目标不是 Android DEX 加载器" }
        require(patches.isNotEmpty()) { "请先配置 DEX 路径与 SHA-256" }
        var total = 0
        val buffers = patches.map { patch ->
            check(allowed()) { "补丁加载已取消" }
            patch.validate()
            val file = File(patch.path)
            val fileSize = if (open == null) file.length().also {
                require(file.isFile && it in DexHeader.SIZE.toLong()..MAX_FILE_BYTES.toLong()) {
                    "DEX 不可读或大小不在 112 B–16 MiB：${patch.path}"
                }
            }.toInt() else null
            val bytes = (open?.invoke(patch) ?: file.inputStream()).use { input ->
                readBytes(input, minOf(MAX_FILE_BYTES, MAX_TOTAL_BYTES - total), fileSize, allowed)
            }
            total += bytes.size
            DexHeader.fileSize(bytes, MAX_FILE_BYTES.toLong(), bytes.size.toLong())
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            require(digest == patch.sha256) { "DEX SHA-256 不匹配：${patch.path}" }
            dexBuffer(bytes)
        }.toTypedArray()
        check(allowed()) { "补丁加载已取消" }
        val patchLoader = InMemoryDexClassLoader(buffers, loader)
        val pathField = BaseDexClassLoader::class.java.getDeclaredField("pathList").apply { isAccessible = true }
        val patchPath = requireNotNull(pathField.get(patchLoader))
        val hostPath = requireNotNull(pathField.get(loader))
        val elements = patchPath.javaClass.getDeclaredField("dexElements").apply { isAccessible = true }
        val additions = requireNotNull(elements.get(patchPath))
        synchronized(loader) {
            val previous = requireNotNull(elements.get(hostPath))
            val added = java.lang.reflect.Array.getLength(additions)
            require(added > 0) { "DEX 未生成可加载元素" }
            val old = java.lang.reflect.Array.getLength(previous)
            val merged = java.lang.reflect.Array.newInstance(previous.javaClass.componentType!!, added + old)
            // Configuration order is precedence order, not reversed once per file.
            System.arraycopy(additions, 0, merged, 0, added)
            System.arraycopy(previous, 0, merged, added, old)
            check(allowed()) { "补丁加载已取消" }
            elements.set(hostPath, merged)
            return HookLease { synchronized(loader) {
                // Do not overwrite elements another framework installed after us.
                if (elements.get(hostPath) === merged) elements.set(hostPath, previous)
            } }
        }
    }
}
