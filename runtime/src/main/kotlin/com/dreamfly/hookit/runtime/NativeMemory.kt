package com.dreamfly.hookit.runtime

import android.os.Build
import android.os.Process
import com.dreamfly.hookit.core.AliasNames
import com.dreamfly.hookit.core.StealthPolicy
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Maps the memory reader without touching the host's private directory when the platform allows it.
 *
 * Android's linker accepts an APK zip-entry path for an uncompressed, aligned library.
 * Extraction is only a fallback when the policy permits a host-side file.
 */
internal object NativeMemory {
    @Volatile var available = false; private set
    @Volatile var failure: String? = null; private set
    @Synchronized fun load(moduleApk: String, cacheDir: File?) { load(moduleApk, cacheDir, StealthPolicy.OFF) }
    @Synchronized fun load(moduleApk: String, cacheDir: File?, policy: StealthPolicy) {
        if (available) return
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        for (abi in abis) {
            if (loadPath(apkLibraryPath(moduleApk, abi))) return
            val extracted = cacheDir?.takeUnless { policy.noFileTrace }?.let { dir ->
                try {
                    ZipFile(moduleApk).use { zip ->
                        val entry = zip.getEntry("lib/$abi/libhookit.so") ?: return@let null
                        require(entry.size in 1..8L * 1024 * 1024) { "native dump library too large" }
                        val target = File(dir, "hookit-native/$abi/${entry.crc}/${AliasNames.library()}")
                        if (target.isFile && target.length() == entry.size) return@use target
                        check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "cannot create native library directory" }
                        // Each host process has its own monitor but shares this cache directory.
                        val temporary = File.createTempFile("${target.name}.", ".part", target.parentFile)
                        try {
                            zip.getInputStream(entry).use { input -> temporary.outputStream().use { output -> input.copyTo(output) } }
                            check(temporary.length() == entry.size && temporary.renameTo(target)) { "cannot install native dump library" }
                        } finally { temporary.delete() }
                        target
                    }
                } catch (error: Exception) { failure = error.message; null }
            }
            if (extracted != null && loadPath(extracted.absolutePath)) return
        }
        if (!policy.quiet && failure == null) failure = "APK 与缓存目录都无法映射原生库"
    }

    internal fun apkLibraryPath(moduleApk: String, abi: String) = "$moduleApk!/lib/$abi/libhookit.so"

    private fun loadPath(path: String): Boolean = try {
        System.load(path)
        available = true
        failure = null
        true
    } catch (error: UnsatisfiedLinkError) {
        failure = error.message
        false
    } catch (error: SecurityException) {
        failure = error.message
        false
    } catch (error: IOException) {
        failure = error.message
        false
    }

    external fun copy(address: Long, output: ByteArray, size: Int): Int
    external fun openProcMemory(): Int
    external fun copyProcMemory(fd: Int, address: Long, output: ByteArray, size: Int): Int
    external fun closeProcMemory(fd: Int)
    external fun readMaps(): ByteArray
    external fun nativeHookDiagnostics(runProbe: Boolean): String
    external fun configureHardening(mask: Int, paths: Array<String>, moduleApk: String, hiddenPackages: Array<String>): Int
    external fun setHardeningBypass(bypass: Boolean): Boolean
    external fun nativeModuleNotificationsAvailable(): Boolean
    /** Without a framework notification, request a fresh scan. Zero: idle/off; negative errno: failed open. */
    external fun refreshPendingNativeHooks(forceScan: Boolean): Int
    external fun hardeningStats(): String
}
