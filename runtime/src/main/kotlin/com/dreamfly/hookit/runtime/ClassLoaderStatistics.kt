package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Filters debug-query results only. Does not alter loader delegation, ART roots, or GC metadata. */
internal class ClassLoaderStatistics(loaders: List<ClassLoader>) {
    private val hidden = loaders.distinctByIdentity()
    private val querying = ThreadLocal<Boolean>()

    fun install(backend: HookBackend, type: Class<*>? = null,
        onFailure: (String, Throwable) -> Unit = { _, _ -> }): List<HookLease> {
        if (hidden.isEmpty()) return emptyList()
        val debug = type ?: Class.forName("dalvik.system.VMDebug", false, ClassLoader::class.java.classLoader)
        val methods = debug.declaredMethods.filter(::supported)
        check(methods.any { it.name == "countInstancesOfClasses" } && methods.any { it.name == "getInstancesOfClasses" }) {
            "当前运行时未提供成对的 VMDebug 枚举与统计入口"
        }
        val leases = ArrayList<HookLease>()
        val active = AtomicBoolean(false)
        var target = debug.name
        try {
            for (method in methods) {
                target = "${debug.name}.${method.name}"
                leases += backend.installContext(method) { _, args, original ->
                    if (!active.get() || querying.get() == true) return@installContext original()
                    querying.set(true)
                    try {
                        // Wrappers may delegate to each other. Adjust only the outermost result,
                        // and propagate exceptions without invoking the operation a second time.
                        val result = original()
                        if (!active.get()) result else try { adjust(method.name, args, result) }
                        catch (_: Exception) { result }
                        catch (_: LinkageError) { result }
                    } finally { querying.remove() }
                }
            }
            active.set(true)
        } catch (error: Exception) { runCatching { onFailure(target, error) } }
        catch (error: LinkageError) { runCatching { onFailure(target, error) } }
        // Failure leaves every callback inactive. Return all handles so an unsuccessful removal
        // never loses an installed trampoline, even when only part of the group registered.
        return leases.map { lease ->
            val lock = Any()
            var removed = false
            HookLease {
                // Disable the group before removal, including failed and concurrent removals.
                active.set(false)
                synchronized(lock) {
                    if (!removed) {
                        lease.remove()
                        removed = true
                    }
                }
            }
        }
    }

    private fun supported(method: Method): Boolean {
        if (!Modifier.isStatic(method.modifiers)) return false
        val parameters = method.parameterTypes
        if (parameters.size != 2 || parameters[1] != Boolean::class.javaPrimitiveType) return false
        return when (method.name) {
            "countInstancesOfClass" -> parameters[0] == Class::class.java && method.returnType == Long::class.javaPrimitiveType
            "countInstancesOfClasses" -> parameters[0] == arrayOf<Class<*>>().javaClass && method.returnType == LongArray::class.java
            "getInstancesOfClasses" -> parameters[0] == arrayOf<Class<*>>().javaClass && method.returnType == arrayOf(emptyArray<Any>()).javaClass
            else -> false
        }
    }

    internal fun adjust(name: String, args: Array<Any?>, result: Any?): Any? {
        val assignable = args.getOrNull(1) as? Boolean ?: return result
        if (name == "countInstancesOfClass") {
            val type = args.getOrNull(0) as? Class<*> ?: return result
            val count = result as? Long ?: return result
            return subtract(count, matching(type, assignable))
        }
        val types = args.getOrNull(0) as? Array<*> ?: return result
        if (types.any { it !is Class<*> }) return result
        when (name) {
            "countInstancesOfClasses" -> {
                val counts = result as? LongArray ?: return result
                if (counts.size != types.size) return result
                var output: LongArray? = null
                counts.forEachIndexed { index, count ->
                    val next = subtract(count, matching(types[index] as Class<*>, assignable))
                    if (next != count) {
                        if (output == null) output = counts.clone()
                        output[index] = next
                    }
                }
                return output ?: result
            }
            "getInstancesOfClasses" -> {
                val rows = result as? Array<*> ?: return result
                if (rows.size != types.size || rows.any { it !is Array<*> }) return result
                var output: Array<Any?>? = null
                rows.forEachIndexed { index, entry ->
                    val row = entry as Array<*>
                    val hiddenCount = row.count { candidate -> hidden.any { it === candidate } }
                    if (hiddenCount != 0) {
                        if (output == null) {
                            @Suppress("UNCHECKED_CAST")
                            val copy = rows.clone() as Array<Any?>
                            output = copy
                        }
                        val filtered = java.lang.reflect.Array.newInstance(
                            requireNotNull(row.javaClass.componentType), row.size - hiddenCount)
                        var visibleIndex = 0
                        row.forEach { candidate ->
                            if (hidden.none { it === candidate }) {
                                java.lang.reflect.Array.set(filtered, visibleIndex++, candidate)
                            }
                        }
                        output[index] = filtered
                    }
                }
                return output ?: result
            }
        }
        return result
    }

    private fun matching(type: Class<*>, assignable: Boolean): Long = hidden.count {
        if (assignable) type.isInstance(it) else type == it.javaClass
    }.toLong()

    // A smaller count signals an incompatible API or a view we did not measure. Do not clamp it
    // and risk concealing unrelated objects. In particular, preserve negative error sentinels.
    private fun subtract(count: Long, remove: Long): Long = if (count >= remove && remove > 0) count - remove else count

    companion object {
        fun forModule(module: ClassLoader?, host: ClassLoader): ClassLoaderStatistics {
            val ancestors = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())
            var current: ClassLoader? = host
            while (current != null && ancestors.size < 64 && ancestors.add(current)) current = current.parent
            // A loader shared with the host (or an unusually deep chain) cannot be hidden safely.
            return ClassLoaderStatistics(if (module == null || module in ancestors || current != null) emptyList() else listOf(module))
        }

        private fun List<ClassLoader>.distinctByIdentity(): List<ClassLoader> {
            val unique = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())
            return filter(unique::add)
        }
    }
}
