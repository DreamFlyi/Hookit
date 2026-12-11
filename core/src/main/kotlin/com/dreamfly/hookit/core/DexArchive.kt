package com.dreamfly.hookit.core

import java.io.File

/** One latest snapshot per DEX layout, plus exact content deduplication across allocations. */
class DexArchive(private val directory: File, private val maxFiles: Int, private val maxBytes: Long) {
    private val layouts = HashMap<String, File>()
    var files: Int = 0; private set
    var bytes: Long = 0; private set
    var revision: Int = 0; private set

    fun accept(file: File, hash: String, layout: String?): Boolean {
        require(hash.matches(Regex("[0-9a-f]{64}")))
        val target = File(directory, "$hash.dex")
        if (target.exists()) return false
        val previous = layout?.let(layouts::get)?.takeIf(File::exists)
        val nextFiles = files + if (previous == null) 1 else 0
        val nextBytes = bytes - (previous?.length() ?: 0) + file.length()
        check(nextFiles <= maxFiles && nextBytes <= maxBytes) { "Dump 超过扫描预算" }
        check(file.renameTo(target)) { "Dex 保存失败" }
        if (previous != null && !previous.delete()) {
            target.delete()
            error("无法替换旧 Dex 快照")
        }
        if (layout != null) layouts[layout] = target
        files = nextFiles; bytes = nextBytes; revision++
        return true
    }
}
