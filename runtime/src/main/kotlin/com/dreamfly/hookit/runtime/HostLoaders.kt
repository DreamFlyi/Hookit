package com.dreamfly.hookit.runtime

import android.content.Context
import java.util.Collections
import java.util.IdentityHashMap
import java.lang.ref.WeakReference

/** Passive discovery only. Intercepting loadClass/findClass can recurse inside the hook bridge
 * before our callback runs, so a callback-local ThreadLocal cannot make that path safe. */
object HostLoaders {
    private val loaders = mutableListOf<WeakReference<ClassLoader>>()
    @Synchronized fun add(loader: ClassLoader?) {
        if (loader == null) return
        loaders.removeAll { it.get() == null }
        if (loaders.none { it.get() === loader }) loaders += WeakReference(loader)
    }
    fun snapshot(context: Context, initial: ClassLoader): List<ClassLoader> {
        add(context.classLoader); add(context.applicationContext?.classLoader); add(initial)
        add(Thread.currentThread().contextClassLoader)
        // LoadedApk is updated by packers after attachBaseContext. Avoid suspending every
        // VM thread for getAllStackTraces just to discover a context class loader.
        runCatching {
            val type = Class.forName("android.app.ActivityThread")
            val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
            val bound = thread?.let { RuntimeDump.field(it, "mBoundApplication") }
            val apk = bound?.let { RuntimeDump.field(it, "info") }
            add(apk?.let { RuntimeDump.field(it, "mClassLoader") } as? ClassLoader)
            val packages = thread?.let { RuntimeDump.field(it, "mPackages") } as? Map<*, *>
            val loaded = (packages?.get(context.packageName) as? WeakReference<*>)?.get()
            add(loaded?.let { RuntimeDump.field(it, "mClassLoader") } as? ClassLoader)
        }
        val unique = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())
        val ordered = ArrayList<ClassLoader>()
        fun visit(loader: ClassLoader?) {
            if (loader == null || unique.size >= 64 || !unique.add(loader)) return
            ordered += loader
            visit(loader.parent)
            // Android shared libraries and isolated splits can be siblings of the app loader.
            for (name in listOf("sharedLibraryLoaders", "sharedLibraryLoadersAfter")) {
                var type: Class<*>? = loader.javaClass
                while (type != null) {
                    try {
                        (type.getDeclaredField(name).apply { isAccessible = true }.get(loader) as? Array<*>)
                            ?.filterIsInstance<ClassLoader>()?.forEach(::visit)
                        break
                    } catch (_: NoSuchFieldException) { type = type.superclass }
                    catch (_: Exception) { break }
                }
            }
        }
        val retained = synchronized(this) { loaders.mapNotNull { it.get() } }
        retained.forEach(::visit)
        return ordered
    }
}
