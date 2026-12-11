package com.dreamfly.hookit.core

import java.io.DataInputStream
import java.io.DataOutputStream

/** App-scoped settings. Details are recorded by default; a zero limit means "unlimited" and leaves
 * only the transport and process bounds in effect. Existing profiles keep their stored switch. */
data class ExtensionRecordSettings(
    val enabled: Boolean = true,
    val captureValues: Boolean = true,
    val stack: Boolean = false,
    val hex: Boolean = true,
    val base64: Boolean = true,
    val maxRecordKb: Int = 16,
    val maxCacheMb: Int = 64,
    val eventsPerSecond: Int = 10,
) {
    val unlimitedRecord get() = maxRecordKb == 0
    val unlimitedCache get() = maxCacheMb == 0
    val unlimitedRate get() = eventsPerSecond == 0
    val maxChars get() = if (maxRecordKb == 0) TRANSPORT_MAX_CHARS else maxRecordKb * 1024 / 3 // UTF-8 + JSON escaping headroom.
    /** On-disk retention for this app's extension records (two rotated files share the budget). */
    val cacheBytes get(): Long = if (maxCacheMb == 0) UNLIMITED_DISK_BYTES else maxCacheMb * 1024L * 1024
    fun validate() {
        require(maxRecordKb in 0..256) { "单条记录限制为 0–256 KiB，0 表示不设限" }
        require(maxCacheMb in 0..128) { "记录缓存限制为 0–128 MiB，0 表示不设限" }
        require(eventsPerSecond in 0..30) { "每秒详细记录限制为 0–30 条，0 表示不设限" }
    }

    companion object {
        /** Largest message DiagnosticLog can carry in one Binder transaction. */
        const val TRANSPORT_MAX_CHARS = 87_381
        /** Disk ceiling when the per-app cache is unlimited. */
        const val UNLIMITED_DISK_BYTES = 1024L * 1024 * 1024
        /** In-process queue ceiling; the runtime monitor drains it every second. */
        const val UNLIMITED_QUEUE_BYTES = 4 * 1024 * 1024
    }
}

data class ExtensionSignature(val packageName: String, val hex: String) {
    fun validate() {
        require(packageName.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) { "签名替换包名无效" }
        require(hex.length in 2..32768 && hex.length % 2 == 0 && hex.all { it.digitToIntOrNull(16) != null }) {
            "签名需填写完整证书的十六进制字节，而非 MD5/SHA 指纹"
        }
        try {
            val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val input = java.io.ByteArrayInputStream(bytes)
            java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(input)
            require(input.available() == 0) { "证书后有多余数据" }
        } catch (error: Exception) { throw IllegalArgumentException("签名不是完整的 X.509 证书；请勿填写 MD5/SHA 指纹", error) }
    }
}

data class ExtensionPatch(val path: String, val sha256: String) {
    fun validate() {
        require(path.startsWith('/') && path.length <= 1024 && '\u0000' !in path && '\n' !in path) { "DEX 路径必须是目标应用可读的绝对路径" }
        if (path.startsWith(ExtensionPatchStore.PREFIX)) require(ExtensionPatchStore.hash(path) == sha256) { "导入补丁标识与校验值不一致" }
        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "请提供 DEX 的 SHA-256 校验值" }
    }
}

data class ExtensionSettings(
    val records: ExtensionRecordSettings = ExtensionRecordSettings(),
    val popupKeywords: List<String> = emptyList(),
    val popupIds: List<String> = emptyList(),
    val clipboardKeywords: List<String> = emptyList(),
    val clipboardRegex: Boolean = false,
    val filePreviewBytes: Int = 0,
    val signatures: List<ExtensionSignature> = emptyList(),
    val patches: List<ExtensionPatch> = emptyList(),
    val content: ExtensionContentOptions = ExtensionContentOptions(),
) {
    fun validate() {
        records.validate()
        for (values in listOf(popupKeywords, popupIds, clipboardKeywords)) {
            require(values.size <= 64 && values.distinct().size == values.size &&
                values.all { it.isNotBlank() && it.length <= 256 }) { "规则最多 64 条，每条 1–256 字符且不能重复" }
        }
        ExtensionClipboardMatcher.validate(this)
        require(filePreviewBytes in 0..65536) { "文件预览限制为 0–65536 字节，0 表示不采集内容" }
        require(signatures.size <= 8 && signatures.map { it.packageName }.distinct().size == signatures.size) { "最多配置 8 个不重复的签名替换包名" }
        signatures.forEach(ExtensionSignature::validate)
        require(patches.size <= 16 && patches.map { it.path }.distinct().size == patches.size) { "最多配置 16 个不重复的 DEX 路径" }
        patches.forEach(ExtensionPatch::validate)
    }

    internal fun write(out: DataOutputStream) = with(out) {
        writeBoolean(records.enabled); writeBoolean(records.captureValues); writeBoolean(records.stack)
        writeBoolean(records.hex); writeBoolean(records.base64)
        writeInt(records.maxRecordKb); writeInt(records.maxCacheMb); writeInt(records.eventsPerSecond)
        fun strings(values: List<String>) { writeInt(values.size); values.forEach(::writeUTF) }
        strings(popupKeywords); strings(popupIds); strings(clipboardKeywords)
        writeBoolean(clipboardRegex); writeInt(filePreviewBytes)
        writeInt(signatures.size); signatures.forEach { writeUTF(it.packageName); writeUTF(it.hex) }
        writeInt(patches.size); patches.forEach { writeUTF(it.path); writeUTF(it.sha256) }
        with(content) { writeBoolean(jsonObjects); writeBoolean(jsonArrays); writeBoolean(fileCreate); writeBoolean(fileDelete)
            writeBoolean(fileInput); writeBoolean(fileOutput); writeBoolean(fileAssets) }
    }

    companion object {
        internal fun read(input: DataInputStream): ExtensionSettings = with(input) {
            fun count(max: Int) = readInt().also { require(it in 0..max) { "扩展配置数量超限" } }
            fun strings() = List(count(64)) { readUTF() }
            val records = ExtensionRecordSettings(readBoolean(), readBoolean(), readBoolean(), readBoolean(),
                readBoolean(), readInt(), readInt(), readInt())
            ExtensionSettings(records, strings(), strings(), strings(), readBoolean(), readInt(),
                List(count(8)) { ExtensionSignature(readUTF(), readUTF()) },
                List(count(16)) { ExtensionPatch(readUTF(), readUTF()) },
                ExtensionContentOptions(readBoolean(), readBoolean(), readBoolean(), readBoolean(), readBoolean(), readBoolean(), readBoolean())).also { it.validate() }
        }
    }
}
