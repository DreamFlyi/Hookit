package com.dreamfly.hookit.runtime

import android.content.Context
import dalvik.system.DexFile
import com.dreamfly.hookit.core.StealthPolicy
import com.dreamfly.hookit.platform.DiagnosticLog
import java.util.Collections
import java.util.IdentityHashMap

/** Discovers live DexFile owners. Only framework-declared cookie fields are trusted. */
internal object DexDiscovery {
    data class Source(val dex: DexFile, val cookies: LongArray, val loaders: List<ClassLoader>)
    class Target(val name: String, val loader: ClassLoader) {
        override fun equals(other: Any?) = other is Target && name == other.name && loader === other.loader
        override fun hashCode() = 31 * name.hashCode() + System.identityHashCode(loader)
    }
    data class Snapshot(val sources: List<Source>, val cookies: LongArray, val classes: List<Target>)

    // Resolve on the framework class, never a subclass with shadow fields or similarly named flags.
    private val cookieField by lazy { cookieField("mCookie") }
    private val internalCookieField by lazy { cookieField("mInternalCookie") }
    private val systemPaths = arrayOf("/apex/", "/system/", "/vendor/", "/data/dalvik-cache/")

    /** Snapshots retain DexFile owners while all reads use the fault-reporting memory transport. */
    class Session {
        fun snapshot(context: Context, initial: ClassLoader, policy: StealthPolicy,
            includeClassNames: Boolean, checkActive: () -> Unit = {},
            readNames: ((Source) -> List<String>)? = null): Snapshot {
            val files = ArrayList<DexFile>()
            val unique = Collections.newSetFromMap(IdentityHashMap<DexFile, Boolean>())
            val owners = IdentityHashMap<DexFile, MutableList<ClassLoader>>()
            fun add(dex: DexFile?, loader: ClassLoader) {
                if (dex == null) return
                if (unique.add(dex)) files += dex
                owners.getOrPut(dex) { mutableListOf() }.let { if (it.none { owner -> owner === loader }) it += loader }
            }
            for (loader in HostLoaders.snapshot(context, initial)) {
                checkActive()
                try {
                    add(RuntimeDump.field(loader, "mDexFile") as? DexFile, loader)
                    val pathList = RuntimeDump.field(loader, "pathList") ?: continue
                    add(RuntimeDump.field(pathList, "dexFile") as? DexFile, loader)
                    val elements = RuntimeDump.field(pathList, "dexElements") as? Array<*> ?: continue
                    for (element in elements) {
                        try { add(element?.let { RuntimeDump.field(it, "dexFile") } as? DexFile, loader) }
                        catch (error: Exception) { warn(policy, "读取 dexElement 失败：${error.javaClass.simpleName}") }
                    }
                } catch (error: Exception) { warn(policy, "读取 ${loader.javaClass.name} 失败：${error.javaClass.simpleName}") }
            }
            checkActive()
            val sources = files.filterNot { it.isSystemImage() }.map { dex ->
                val cookie = runCatching { cookieField?.get(dex) }.getOrNull()
                val internal = runCatching { internalCookieField?.get(dex) }.getOrNull()
                // mCookie is the live ART owner; mInternalCookie is only an empty-cookie fallback.
                Source(dex, ArtDexCookie.dexFiles(cookie, internal), owners[dex].orEmpty())
            }
            val cookies = sources.asSequence().flatMap { it.cookies.asSequence() }.distinct()
                .take(ArtDexCookie.MAX_POINTERS).toList().toLongArray()
            return Snapshot(sources, cookies, if (includeClassNames) classNames(sources, policy, checkActive, readNames) else emptyList())
        }

        private fun classNames(sources: List<Source>, policy: StealthPolicy, checkActive: () -> Unit,
            readNames: ((Source) -> List<String>)?): List<Target> {
            val read = readNames ?: return emptyList<Target>().also {
                warn(policy, "当前读取通道不支持安全解析类名表，已保留被动提取")
            }
            val names = LinkedHashSet<Target>()
            for (source in sources) {
                checkActive()
                if (names.size >= MAX_NAMES) break
                val table = try { read(source) } catch (error: java.io.IOException) {
                    warn(policy, "安全解析 DEX 类名失败：${error.message}")
                    continue
                }
                for (name in table) {
                    for (loader in source.loaders) {
                        if (names.size >= MAX_NAMES) break
                        names += Target(name, loader)
                    }
                }
            }
            if (names.isEmpty()) warn(policy, "运行时未暴露可用类名表，已保留被动提取")
            return names.toList()
        }
    }

    private fun cookieField(name: String) = runCatching {
        DexFile::class.java.getDeclaredField(name).apply { isAccessible = true }
    }.getOrNull()

    private fun DexFile.isSystemImage(): Boolean {
        val path = runCatching { name }.getOrNull().orEmpty()
        return systemPaths.any(path::startsWith) ||
            path.contains("/${com.dreamfly.hookit.core.Contract.MANAGER_PACKAGE}-")
    }

    private fun warn(policy: StealthPolicy, text: String) {
        if (!policy.quiet) DiagnosticLog.write("Dump", text, "WARN")
    }

    private const val MAX_NAMES = 65536
}
