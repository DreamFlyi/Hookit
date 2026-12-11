package com.dreamfly.hookit.platform

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserManager
import com.dreamfly.hookit.core.*
import java.io.File
import java.security.MessageDigest

object HostFingerprint {
    data class Source(val name: String, val file: File)
    @Suppress("DEPRECATION")
    fun packageInfo(context: Context, packageName: String) = context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)

    fun sources(context: Context, packageName: String): List<Source> {
        val app = requireNotNull(packageInfo(context, packageName).applicationInfo)
        val paths = app.splitSourceDirs.orEmpty(); val names = app.splitNames.orEmpty()
        require(paths.size == names.size && paths.size <= 63)
        return (listOf(Source("base", File(app.sourceDir))) + paths.indices.map { Source("split:" + names[it], File(paths[it])) }).sortedBy { it.name }
    }

    fun collect(context: Context, packageName: String): Fingerprint {
        val before = packageInfo(context, packageName)
        val inputs = sources(context, packageName)
        val beforeStats = inputs.map { it.file.absolutePath to (it.file.length() to it.file.lastModified()) }
        require(inputs.sumOf { it.file.length() } in 1..(1024L * 1024 * 1024)) { "应用来源超过 1 GiB 验证预算" }
        val digests = inputs.map { source ->
            val digest = MessageDigest.getInstance("SHA-256")
            source.file.inputStream().buffered().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("扫描已取消")
                    val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n)
                }
            }
            CodeSource(source.name, digest.digest().joinToString("") { "%02x".format(it) })
        }
        val after = packageInfo(context, packageName)
        val afterStats = sources(context, packageName).map { it.file.absolutePath to (it.file.length() to it.file.lastModified()) }
        require(before.longVersionCode == after.longVersionCode && before.lastUpdateTime == after.lastUpdateTime && beforeStats == afterStats) { "宿主在验证期间变化，请重试" }
        val signers = requireNotNull(after.signingInfo).apkContentsSigners.map { SnapshotCodec.sha256(it.toByteArray()) }.sorted().distinct()
        val userManager = requireNotNull(context.getSystemService(UserManager::class.java))
        val userSerial = userManager.getSerialNumberForUser(Process.myUserHandle())
        require(userSerial >= 0) { "当前用户配置不可用" }
        return Fingerprint(packageName, userSerial,
            after.longVersionCode, signers, digests).also(Fingerprint::validate)
    }

    private fun stamp(context: Context, expected: Fingerprint): String {
        val info = packageInfo(context, expected.packageName)
        val user = requireNotNull(context.getSystemService(UserManager::class.java))
            .getSerialNumberForUser(Process.myUserHandle())
        require(user == expected.userSerial && info.longVersionCode == expected.versionCode)
        val signers = requireNotNull(info.signingInfo).apkContentsSigners
            .map { SnapshotCodec.sha256(it.toByteArray()) }.sorted().distinct()
        require(signers == expected.signers)
        val identity = buildString {
            append(expected).append('\n').append(info.lastUpdateTime).append('\n')
            sources(context, expected.packageName).forEach {
                append(it.name).append(':').append(it.file.canonicalPath).append(':')
                    .append(it.file.length()).append(':').append(it.file.lastModified()).append('\n')
            }
        }
        return SnapshotCodec.sha256(identity.toByteArray(Charsets.UTF_8))
    }
    private fun cache(context: Context, expected: Fingerprint): File {
        val packageKey = SnapshotCodec.sha256(expected.packageName.toByteArray(Charsets.UTF_8)).take(16)
        return File(context.codeCacheDir, "hookit-verified-apk-v2-$packageKey")
    }
    /** Metadata and a 64-byte stamp only; safe to use before an early startup hook. */
    fun hasVerifiedCache(context: Context, expected: Fingerprint): Boolean = runCatching {
        val before = stamp(context, expected)
        val cache = cache(context, expected)
        cache.length() == 64L && cache.readText() == before && stamp(context, expected) == before
    }.getOrDefault(false)

    /** Reuse a successful full hash only while Android's installed APK identity is unchanged. */
    fun matchesForRuntime(context: Context, expected: Fingerprint, persistCache: Boolean = true): Boolean {
        // A no-file host policy must also cover fingerprint verification, not only native extraction.
        if (!persistCache) return collect(context, expected.packageName) == expected
        val before = stamp(context, expected)
        val cache = cache(context, expected)
        if (runCatching { cache.length() == 64L && cache.readText() == before }.getOrDefault(false)) {
            return stamp(context, expected) == before
        }
        if (collect(context, expected.packageName) != expected || stamp(context, expected) != before) return false
        // Atomic rename prevents other host processes from observing a partially written stamp.
        runCatching {
            val pending = File(cache.parentFile, "${cache.name}-${Process.myPid()}.tmp")
            try { pending.writeText(before); pending.renameTo(cache) } finally { pending.delete() }
        }
        return true
    }
}
