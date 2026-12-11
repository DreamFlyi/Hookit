package com.dreamfly.hookit.runtime

import java.io.FileDescriptor
import java.io.FileInputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.lang.ref.WeakReference

/** Filter only verified proc-map readers; arbitrary text streams must retain their exact contents. */
internal object ProcMapFilter {
    private val bypass = ThreadLocal<Boolean>()
    private val readers = ReaderCache()
    private val readerFields = arrayOf("in", "sd", "fd", "reader", "delegate")
    private val taskMaps = Regex("/proc/(self|thread-self|[0-9]+)/task/[0-9]+/(maps|smaps|smaps_rollup)")

    fun <T> unfiltered(block: () -> T): T {
        val previous = bypass.get()
        bypass.set(true)
        return try { NativeHardening.unfiltered(block) }
        finally { if (previous == null) bypass.remove() else bypass.set(previous) }
    }

    fun shouldFilter(reader: Any?): Boolean {
        if (reader == null || bypass.get() == true) return false
        readers[reader]?.let { return it }
        val result = try { ownMapReader(reader) } catch (_: Exception) { false } catch (_: LinkageError) { false }
        readers[reader] = result
        return result
    }

    private val procViews = setOf("maps", "smaps", "smaps_rollup")

    internal fun ownMapsPath(path: String, pid: Int): Boolean {
        for (owner in listOf("self", "thread-self", pid.toString())) {
            if (path.removePrefix("/proc/$owner/") in procViews) return true
        }
        return taskMaps.matchEntire(path)?.groupValues?.get(1)
            ?.let { it == "self" || it == "thread-self" || it == pid.toString() } == true
    }

    private fun ownMapReader(reader: Any): Boolean {
        val queue = java.util.ArrayDeque<Any>().apply { add(reader) }
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        while (queue.isNotEmpty() && seen.size < 12) {
            val value = queue.removeFirst()
            if (!seen.add(value)) continue
            if (value is FileInputStream) { queue.add(value.fd); continue }
            if (value is FileDescriptor) {
                val fd = (RuntimeDump.field(value, "descriptor") ?: RuntimeDump.field(value, "fd")) as? Int ?: continue
                val path = android.system.Os.readlink("/proc/self/fd/$fd")
                if (ownMapsPath(path, android.os.Process.myPid())) return true
                continue
            }
            // Android and OpenJDK wrap the descriptor through different reader implementations.
            if (value.javaClass.name.startsWith("java.io.") || value.javaClass.name.startsWith("sun.nio.cs.")) {
                for (name in readerFields)
                    RuntimeDump.field(value, name)?.let(queue::add)
            }
        }
        return false
    }

    /** Direct-mapped weak identity cache: no host hashCode/equals callbacks or hit allocations.
     * A collision evicts one decision and forces revalidation; it can never alias another reader. */
    internal class ReaderCache {
        private class Entry(reader: Any, val filter: Boolean) : WeakReference<Any>(reader)
        private val entries = arrayOfNulls<Entry>(512)

        @Synchronized operator fun get(reader: Any): Boolean? {
            val entry = entries[System.identityHashCode(reader) and (entries.size - 1)] ?: return null
            return if (entry.get() === reader) entry.filter else null
        }

        @Synchronized operator fun set(reader: Any, filter: Boolean) {
            entries[System.identityHashCode(reader) and (entries.size - 1)] = Entry(reader, filter)
        }
    }

}
