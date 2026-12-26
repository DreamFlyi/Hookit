package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HardeningMarks
import com.dreamfly.hookit.core.HiddenPackagePaths
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import com.dreamfly.hookit.core.StealthPolicy
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Standard hook-detection bypasses, installed once per host process.
 *
 * Limit interception to known artifacts and supported Java entry points. Native probes can bypass
 * these hooks; no Java-only filter can promise undetectability. Filters stay limited to confirmed sources and exact artefacts.
 */
internal object Hardening {
    private const val PATH_CACHE_LIMIT = 512
    private const val PATH_CACHE_EVICTION_BATCH = 128
    private val exactPaths: Set<String> = HardeningMarks.paths.map(::normalize).toSet()
    private class PackagePaths(val packages: Set<String>) {
        val cache = ConcurrentHashMap<String, Boolean>(64)
    }
    @Volatile private var packagePaths = PackagePaths(HardeningMarks.hiddenByDefault.toSet())
    private val allHiddenPackages get() = packagePaths.packages
    private val frameworkLibraries = setOf("libhookit.so", "libxposed_art.so", "liblsposed.so", "liblspd.so",
        "liblspatch.so", "liblsplant.so", "libdexkit.so", "libfrida-gadget.so", "libfrida-agent-32.so",
        "libfrida-agent-64.so", "libzygisk.so", "libriru.so", "libedxp.so", "libyukihookapi.so")
    private val framePrefixes = listOf("com.dreamfly.hookit.", "com.highcapable.yukihookapi.",
        "io.github.libxposed.", "de.robv.android.xposed.", "org.lsposed.", "org.luckypray.dexkit.",
        "com.elderdrivers.riru.", "com.swift.sandhook.", "top.canyie.pine.")
    private val probeExecutables = setOf("su", "magisk", "magiskpolicy", "supolicy", "busybox", "frida-server", "ksud")

    fun install(backend: HookBackend, policy: StealthPolicy, hostLoader: ClassLoader? = null,
        hostPackage: String? = null, onFailure: (String, Throwable) -> Unit = { _, _ -> }): List<HookLease> {
        val leases = ArrayList<HookLease>(12)
        updatePolicy(policy, hostPackage)
        fun report(target: String, error: Throwable) { runCatching { onFailure(target, error) } }
        // Optional Android entry points are installed independently. Surface actual registration
        // errors while retaining the leases for supported hooks, so policy changes can remove them.
        val reporting = object : HookBackend {
            override fun install(method: java.lang.reflect.Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease =
                installContext(method) { _, args, original -> interceptor(args, original) }

            override fun installContext(method: java.lang.reflect.Method,
                interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease = try {
                backend.installContext(method, interceptor)
            } catch (error: Exception) {
                report("${method.declaringClass.name}.${method.name}", error)
                throw error
            } catch (error: LinkageError) {
                report("${method.declaringClass.name}.${method.name}", error)
                throw error
            }
        }
        fun feature(enabled: Boolean, name: String, install: () -> List<HookLease>) {
            if (enabled) try { leases += install() }
            catch (error: Exception) { report(name, error) }
            catch (error: LinkageError) { report(name, error) }
        }
        feature(policy.hideRootFiles, "root files") { rootFileHooks(reporting) }
        feature(policy.hideHookPackages, "package queries") { hookPackageHooks(reporting) }
        feature(policy.filterStackTrace, "stack traces") { stackTraceHooks(reporting) }
        feature(policy.filterProcMaps, "proc maps") { procMapHooks(reporting) }
        feature(policy.blockHookProbes, "hook probes") { probeHooks(reporting) }
        feature(policy.filterClassLoaderCounts, "class loader statistics") {
            val host = requireNotNull(hostLoader) { "未提供宿主加载器，未启用模块加载器统计视图" }
            ClassLoaderStatistics.forModule(Hardening::class.java.classLoader, host).install(backend, onFailure = ::report)
        }
        return leases
    }

    /** Update live hook data without registering the same methods again. Each policy owns its
     * cache, so an in-flight lookup cannot repopulate a replacement policy with an old answer. */
    @Synchronized internal fun updatePolicy(policy: StealthPolicy, hostPackage: String?) {
        val packages = (HardeningMarks.hiddenByDefault + policy.hiddenPackages)
            .filterTo(LinkedHashSet()) { it != hostPackage }
        if (packagePaths.packages != packages) packagePaths = PackagePaths(packages)
    }

    private fun normalize(path: String): String {
        val parts = java.util.ArrayDeque<String>()
        for (part in path.split('/')) when (part) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeLast()
            else -> parts.addLast(part)
        }
        return "/" + parts.joinToString("/")
    }

    /** True when [path] names a root/hooking artefact that a detector would look for. */
    internal fun hiddenPath(path: String): Boolean {
        if (path.length !in 4..4096 || !path.startsWith('/')) return false
        val snapshot = packagePaths
        snapshot.cache[path]?.let { return it }
        val answer = computeHiddenPath(path, snapshot.packages)
        // Evict a small batch instead of clearing the entire working set. A host that probes
        // many distinct paths would otherwise trigger repeated full-cache misses at the limit.
        if (snapshot.cache.size >= PATH_CACHE_LIMIT) {
            val keys = snapshot.cache.keys.iterator()
            var removed = 0
            while (keys.hasNext() && removed < PATH_CACHE_EVICTION_BATCH) {
                if (snapshot.cache.remove(keys.next()) != null) removed++
            }
        }
        snapshot.cache.putIfAbsent(path, answer)
        return answer
    }

    private fun computeHiddenPath(path: String, packages: Set<String>): Boolean {
        val key = normalize(path)
        if (key in exactPaths) return true
        if (exactPaths.any { key.startsWith("$it/") }) return true
        return HiddenPackagePaths.matches(key, packages)
    }

    internal fun hiddenPackage(name: String?) = name != null && name in allHiddenPackages

    private val frameMarkers = listOf("lsphooker", "libxposed", "lspatch", "lsplant")

    /** LSPlant generates hook classes without a stable package, so match those markers anywhere. */
    internal fun tracedFrame(className: String?): Boolean {
        if (className == null) return false
        if (framePrefixes.any(className::startsWith)) return true
        val lower = className.lowercase()
        return frameMarkers.any(lower::contains) || lower.contains("(lsp)")
    }

    /** Only a `/proc/self/maps` style line is filtered, never an arbitrary text line. */
    internal fun tracedMapLine(line: String): Boolean {
        val path = ProcMapsView.path(line) ?: return false
        return tracedMapPath(path)
    }

    // Module packages keep the explicit segment rule below; these tokens name other frameworks.
    private val mapTokens = listOf("xposed", "lsposed", "lspd", "lsphooker", "lspatch", "lsplant", "libxposed",
        "edxposed", "edxp", "frida", "gadget", "riru", "zygisk")

    /** Code-bearing artifacts only: a document merely named after a framework stays visible. */
    private fun codeArtifact(lower: String): Boolean = lower.startsWith("/data/adb/") ||
        lower.contains(".apk!/") || lower.contains(".jar!/") ||
        listOf(".so", ".dex", ".jar", ".apk", ".vdex", ".odex", ".oat").any { lower.endsWith(it) }

    internal fun tracedMapPath(value: String): Boolean {
        val path = value.removeSuffix(" (deleted)")
        if (path.substringAfterLast('/') in frameworkLibraries) return true
        if (!path.startsWith('/')) return false
        val lower = path.lowercase()
        if (codeArtifact(lower) && mapTokens.any(lower::contains)) return true
        // APK install directories carry '<package>-<random>'; a document or host package merely
        // containing 'hookit'/'frida' must remain visible, just as in the native maps filter.
        return path.split('/').any { segment -> allHiddenPackages.any { pkg -> segment == pkg || segment.startsWith("$pkg-") } }
    }

    internal fun suspiciousCommand(command: String): Boolean {
        return suspiciousCommand(command.trim().split(Regex("\\s+")))
    }

    internal fun suspiciousCommand(arguments: List<String>, depth: Int = 0): Boolean {
        if (arguments.isEmpty() || depth > 2) return false
        val executable = arguments.first().trim('"', '\'').substringAfterLast('/')
        if (executable in probeExecutables) return true
        if (executable in setOf("which", "command") && arguments.drop(1).any { it.substringAfterLast('/') in probeExecutables }) return true
        if (executable in setOf("sh", "bash", "dash") && arguments.getOrNull(1) == "-c") {
            val script = arguments.drop(2).joinToString(" ").trim('"', '\'')
            return suspiciousCommand(script.trim().split(Regex("\\s+")), depth + 1)
        }
        return false
    }


    /** Optional path inspection must not replace the host operation or its exception. */
    private inline fun hiddenPathOrFalse(path: () -> String): Boolean =
        try { hiddenPath(path()) } catch (_: Exception) { false } catch (_: LinkageError) { false }

    /** Allocate only after a removal; preserve unknown/null entries and the component type. */
    private inline fun filterArray(values: Array<*>, reject: (Any?) -> Boolean): Array<*> {
        var visible: ArrayList<Any?>? = null
        for (index in values.indices) {
            val entry = values[index]
            if (reject(entry)) {
                if (visible == null) {
                    visible = ArrayList(values.size)
                    for (previous in 0 until index) visible.add(values[previous])
                }
            } else visible?.add(entry)
        }
        val kept = visible ?: return values
        @Suppress("UNCHECKED_CAST")
        val result = values.copyOf(kept.size) as Array<Any?>
        for (index in kept.indices) result[index] = kept[index]
        return result
    }

    private inline fun filterList(values: List<*>, reject: (Any?) -> Boolean): List<*> {
        // Keep one iteration snapshot: subList/random access can observe another list version.
        val visible = ArrayList<Any?>()
        var changed = false
        for (entry in values) {
            if (reject(entry)) changed = true else visible.add(entry)
        }
        return if (changed) visible else values
    }

    private fun rootFileHooks(backend: HookBackend): List<HookLease> = buildList {
        val file = Class.forName("java.io.File")
        for (name in listOf("exists", "isFile", "isDirectory", "canRead", "canExecute", "canWrite")) {
            runCatching {
                val method = file.getDeclaredMethod(name)
                add(backend.installContext(method) { receiver, _, original ->
                    val file = receiver as? File
                    if (file != null && hiddenPathOrFalse { file.path }) false else original()
                })
            }
        }
        for (method in file.declaredMethods.filter { it.name in setOf("list", "listFiles") }) {
            runCatching {
                add(backend.installContext(method) { receiver, _, original ->
                    val directory = receiver as? File ?: return@installContext original()
                    val result = original()
                    if (result !is Array<*>) return@installContext result
                    if (method.name == "list") {
                        filterArray(result) { name ->
                            name is String && hiddenPathOrFalse { File(directory, name).absolutePath }
                        }
                    } else {
                        filterArray(result) { entry ->
                            entry is File && hiddenPathOrFalse { entry.absolutePath }
                        }
                    }
                })
            }
        }
        // Match path probes on the public NIO surface too; do not intercept arbitrary reads.
        runCatching { Class.forName("java.nio.file.Files") }.getOrNull()?.let { files ->
            for (method in files.declaredMethods.filter { it.name in setOf("exists", "notExists", "isReadable",
                "isWritable", "isExecutable", "isRegularFile", "isDirectory", "isSymbolicLink") &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.firstOrNull()?.name == "java.nio.file.Path" }) {
                runCatching {
                    add(backend.installContext(method) { _, args, original ->
                        val path = args.firstOrNull() as? java.nio.file.Path
                        if (path != null && hiddenPathOrFalse { path.toAbsolutePath().toString() }) method.name == "notExists"
                        else original()
                    })
                }
            }
        }
    }

    private fun hookPackageHooks(backend: HookBackend): List<HookLease> = buildList {
        // The abstract PackageManager is not hookable; Context returns this concrete subclass.
        val manager = runCatching { Class.forName("android.app.ApplicationPackageManager") }
            .getOrElse { Class.forName("android.content.pm.PackageManager") }
        // Cover legacy integer flags and modern long/flags overloads without linking to a new API.
        for (method in manager.declaredMethods.filter { it.name in setOf("getPackageInfo", "getApplicationInfo", "getPackageUid", "getPackageGids",
            "getApplicationInfoAsUser", "getPackageUidAsUser") && it.parameterTypes.firstOrNull() == String::class.java }) {
            runCatching {
                add(backend.installContext(method) { _, args, original ->
                    val name = args.getOrNull(0) as? String
                    // Android owns validation, visibility and permission ordering for every
                    // overload, including flags objects and caller/user-specific checks.
                    // Preserve its exception unchanged and apply policy only to successful calls.
                    val result = original()
                    if (hiddenPackage(name)) throw android.content.pm.PackageManager.NameNotFoundException(name)
                    result
                })
            }
        }
        for (method in manager.declaredMethods.filter { it.name in setOf("getInstalledPackages", "getInstalledApplications",
            "queryIntentActivities", "queryIntentActivityOptions", "queryIntentServices",
            "queryBroadcastReceivers", "queryIntentContentProviders", "queryContentProviders") &&
            List::class.java.isAssignableFrom(it.returnType) }) {
            runCatching {
                add(backend.installContext(method) { _, _, original ->
                    val result = original()
                    val list = result as? List<*> ?: return@installContext result
                    filterList(list) { entry -> hiddenPackage(packageNameOf(entry)) }
                })
            }
        }
        for (method in manager.declaredMethods.filter { it.name == "getPackagesForUid" && it.returnType == Array<String>::class.java }) {
            runCatching {
                add(backend.installContext(method) { _, _, original ->
                    val result = original()
                    val packages = result as? Array<*> ?: return@installContext result
                    val visible = filterArray(packages) { it is String && hiddenPackage(it) }
                    if (visible === packages) result else visible.takeIf { it.isNotEmpty() }
                })
            }
        }
    }

    private fun packageNameOf(entry: Any?): String? = entry?.let { value ->
        if (value is android.content.pm.PackageInfo) return@let value.packageName
        if (value is android.content.pm.ApplicationInfo) return@let value.packageName
        if (value is android.content.pm.ResolveInfo) {
            return@let value.activityInfo?.packageName ?: value.serviceInfo?.packageName ?: value.providerInfo?.packageName
        }
        runCatching { value.javaClass.getField("packageName").get(value) as? String }.getOrNull()
    }

    private fun stackTraceHooks(backend: HookBackend): List<HookLease> = buildList {
        val methods = listOf(
            runCatching { Throwable::class.java.getDeclaredMethod("getStackTrace") }.getOrNull(),
            runCatching { Thread::class.java.getDeclaredMethod("getStackTrace") }.getOrNull(),
        ).filterNotNull()
        for (method in methods) {
            runCatching {
                add(backend.installContext(method) { _, _, original ->
                    when (val frames = original()) {
                        is Array<*> -> {
                            filterFrames(frames)
                        }
                        else -> frames
                    }
                })
            }
        }
        runCatching {
            add(backend.installContext(Thread::class.java.getDeclaredMethod("getAllStackTraces")) { _, _, original ->
                val result = original()
                val traces = result as? Map<*, *> ?: return@installContext result
                var changed = false
                val visible = LinkedHashMap<Thread, Array<*>>(traces.size)
                for ((thread, frames) in traces) {
                    if (thread !is Thread || frames !is Array<*>) return@installContext result
                    val filtered = filterFrames(frames)
                    if (filtered !== frames) changed = true
                    visible[thread] = filtered
                }
                if (changed) visible else result
            })
        }
    }

    private fun filterFrames(frames: Array<*>): Array<*> {
        if (frames.none { it is StackTraceElement && tracedFrame(it.className) }) return frames
        return frames.filterIsInstance<StackTraceElement>().filterNot { tracedFrame(it.className) }.toTypedArray()
    }

    private fun procMapHooks(backend: HookBackend): List<HookLease> = buildList {
        runCatching {
            val readLine = java.io.BufferedReader::class.java.getDeclaredMethod("readLine")
            add(backend.installContext(readLine) { receiver, _, original ->
                if (!ProcMapFilter.shouldFilter(receiver)) return@installContext original()
                val line = original() as? String ?: return@installContext null
                ProcMapsView.relabelHeap(ProcMapsView.redact(line, ::tracedMapPath))
            })
        }
    }

    private fun probeHooks(backend: HookBackend): List<HookLease> = buildList {
        for (name in listOf("isDebuggerConnected", "waitingForDebugger")) {
            runCatching {
                val debug = Class.forName("android.os.Debug").getDeclaredMethod(name)
                add(backend.installContext(debug) { _, _, _ -> false })
            }
        }
        for (exec in Runtime::class.java.declaredMethods.filter { it.name == "exec" }) {
            runCatching {
                add(backend.installContext(exec) { _, args, original ->
                    val suspicious = when (val command = args.getOrNull(0)) {
                        is String -> suspiciousCommand(command)
                        is Array<*> -> suspiciousCommand(command.filterIsInstance<String>())
                        else -> false
                    }
                    if (suspicious) ShadowProcess() else original()
                })
            }
        }
        runCatching {
            val start = ProcessBuilder::class.java.getDeclaredMethod("start")
            add(backend.installContext(start) { receiver, _, original ->
                val command = (receiver as? ProcessBuilder)?.command()
                if (command != null && suspiciousCommand(command)) ShadowProcess()
                else if (command != null && absentTest(command)) ShadowProcess()
                else listing(command) { original() as Process }
            })
        }
    }

    /** `test -e <hidden path>` must agree with File.exists(), which already answers false. */
    private fun absentTest(command: List<String>): Boolean =
        command.size == 3 && command[0].substringAfterLast('/') == "test" && command[1] == "-e" && hiddenPath(command[2])

    /**
     * A directory listing that runs in a child process (`ls <dir>`) is outside every in-process
     * hook. Its output is filtered line by line instead, so a hidden package's directory stays
     * invisible on that path too.
     */
    internal fun listing(command: List<String>?, hidden: (String) -> Boolean = ::hiddenPath, run: () -> Process): Process {
        if (command.isNullOrEmpty() || command[0].substringAfterLast('/') != "ls") return run()
        val targets = command.drop(1)
        if (targets.size != 1 || targets[0].startsWith("-")) return run()
        val directory = targets[0].trimEnd('/')
        return FilteringProcess(run(), directory, hidden)
    }

    private class FilteringProcess(private val real: Process, private val directory: String,
        private val hidden: (String) -> Boolean) : Process() {
        private val input by lazy { FilteringInputStream(real.inputStream, directory, hidden) }
        override fun getOutputStream(): OutputStream = real.outputStream
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = real.errorStream
        override fun waitFor(): Int = real.waitFor()
        override fun waitFor(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean = real.waitFor(timeout, unit)
        override fun exitValue(): Int = real.exitValue()
        override fun destroy() = real.destroy()
        override fun destroyForcibly(): Process { real.destroyForcibly(); return this }
        override fun isAlive(): Boolean = real.isAlive
    }

    private class FilteringInputStream(input: InputStream, private val directory: String,
        private val hidden: (String) -> Boolean) : InputStream() {
        private val reader = input.bufferedReader(Charsets.UTF_8)
        private var line = ByteArray(0)
        private var offset = 0
        private fun fill(): Boolean {
            while (offset >= line.size) {
                val text = reader.readLine() ?: return false
                val name = text.trim()
                // Plain `ls` prints one entry per line; headers ("dir:") and dot entries pass through.
                if (name.isNotEmpty() && name != "." && name != ".." && !name.endsWith(":") && hidden("$directory/$name")) continue
                line = (text + "\n").toByteArray(Charsets.UTF_8)
                offset = 0
            }
            return true
        }
        override fun read(): Int = if (fill()) line[offset++].toInt() and 0xff else -1
        override fun read(buffer: ByteArray, start: Int, length: Int): Int {
            if (start < 0 || length < 0 || length > buffer.size - start)
                throw IndexOutOfBoundsException()
            if (length == 0) return 0
            if (!fill()) return -1
            val count = minOf(length, line.size - offset)
            System.arraycopy(line, offset, buffer, start, count)
            offset += count
            return count
        }
        override fun close() = reader.close()
    }

    /** A process that already finished with a non-zero exit code, exactly like a failed `su` probe. */
    private class ShadowProcess : Process() {
        private val out = object : OutputStream() {
            override fun write(value: Int) { throw java.io.IOException("Stream closed") }
        }
        override fun getOutputStream(): OutputStream = out
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 1
        override fun exitValue(): Int = 1
        override fun destroy() = Unit
        override fun destroyForcibly(): Process = this
        override fun isAlive(): Boolean = false
        override fun waitFor(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean = true
    }
}
