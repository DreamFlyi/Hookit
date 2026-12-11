package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import com.dreamfly.hookit.core.StealthFeature
import com.dreamfly.hookit.core.StealthPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import java.lang.reflect.Method

class HardeningTest {
    @Test fun processStreamChecksRangesBeforeReadingAndRetainsItsWrapperOnTermination() {
        val source = java.io.ByteArrayInputStream("keep\n".toByteArray())
        var forced = false
        val process = object : Process() {
            override fun getInputStream() = source
            override fun getErrorStream() = java.io.ByteArrayInputStream(byteArrayOf())
            override fun getOutputStream() = java.io.ByteArrayOutputStream()
            override fun waitFor() = 0
            override fun exitValue() = 0
            override fun destroy() = Unit
            override fun destroyForcibly(): Process { forced = true; return this }
        }
        val wrapped = Hardening.listing(listOf("ls", "/fixture"), hidden = { false }) { process }
        wrapped.inputStream.use { input ->
            val bytes = ByteArray(8)
            for ((offset, length) in listOf(-1 to 0, 0 to -1, Int.MAX_VALUE to 1, 9 to 0, 8 to 1)) {
                assertThrows(IndexOutOfBoundsException::class.java) { input.read(bytes, offset, length) }
            }
            assertEquals(5, source.available())
            assertEquals(0, input.read(bytes, 8, 0))
            assertEquals("keep\n", input.bufferedReader().readText())
        }
        assertSame(wrapped, wrapped.destroyForcibly())
        assertTrue(forced)
    }

    @Test fun policyChangesInvalidateCachedPathsWithoutRegisteringHooksAgain() {
        val backend = Backend()
        val first = StealthPolicy(setOf(StealthFeature.HIDE_ROOT_FILES), setOf("com.example.first"))
        val leases = Hardening.install(backend, first, hostPackage = "com.example.host")
        try {
            val path = "/data/data/com.example.first/files/state"
            val replacement = "/data/data/com.example.second/files/state"
            assertTrue(Hardening.hiddenPath(path))
            assertFalse(Hardening.hiddenPath(replacement))
            val installed = backend.hooks.keys.toSet()
            Hardening.updatePolicy(first.copy(hiddenPackages = setOf("com.example.second", "com.example.host")),
                hostPackage = "com.example.host")
            assertFalse(Hardening.hiddenPath(path))
            assertTrue(Hardening.hiddenPath(replacement))
            assertFalse(Hardening.hiddenPath("/data/data/com.example.host/files/state"))
            assertFalse(Hardening.hiddenPackage("com.example.first"))
            assertTrue(Hardening.hiddenPackage("com.example.second"))
            assertEquals(installed, backend.hooks.keys)
        } finally {
            leases.forEach { it.remove() }
            Hardening.updatePolicy(StealthPolicy.OFF, null)
        }
    }

    private class Backend : HookBackend {
        val hooks = mutableMapOf<Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()
        override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease = error("context required")
        override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
            hooks[method] = interceptor
            return HookLease { hooks.remove(method) }
        }
    }

    @Test fun onlyKnownArtifactPathsAreHidden() {
        for (path in listOf("/system/xbin/su", "/system/bin/../xbin/su", "/data/adb/magisk/", "/data/adb/modules/a/module.prop"))
            assertTrue(path, Hardening.hiddenPath(path))
        for (path in listOf("/data/user/0/example/files/frida-notes.txt", "/sdcard/Documents/magisk.pdf",
            "/data/user/0/example/su", "/data/adb/modules_backup", "su", "/system/xbin/su/../normal"))
            assertFalse(path, Hardening.hiddenPath(path))
    }

    @Test fun actualFilePermissionMethodsAreHookedAndOrdinaryFilesProceedOnce() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_ROOT_FILES)))
        val probes = backend.hooks.filterKeys { it.declaringClass == java.io.File::class.java && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType }
        assertEquals(setOf("exists", "isFile", "isDirectory", "canRead", "canWrite", "canExecute"), probes.keys.map { it.name }.toSet())
        val rootFile = object : java.io.File("unused") {
            override fun getPath(): String = "/system/xbin/su"
        }
        for (hook in probes.values.toList()) {
            var calls = 0
            assertEquals(false, hook(rootFile, emptyArray()) { calls++; true })
            assertEquals(0, calls)
            assertEquals(true, hook(java.io.File("/sdcard/Documents/superuser.md"), emptyArray()) { calls++; true })
            assertEquals(1, calls)
        }
        leases.forEach { it.remove() }
        assertTrue(backend.hooks.isEmpty())
    }

    @Test fun registrationFailuresAreReportedWithoutLosingSupportedHookLeases() {
        val delegate = Backend()
        val expected = UnsupportedOperationException("unsupported method")
        val backend = object : HookBackend by delegate {
            override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
                if (method.name == "canExecute") throw expected
                return delegate.installContext(method, interceptor)
            }
        }
        val failures = mutableListOf<Pair<String, Throwable>>()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_ROOT_FILES))) { target, error ->
            failures += target to error
        }
        assertEquals(1, failures.size)
        assertEquals("java.io.File.canExecute", failures.single().first)
        assertSame(expected, failures.single().second)
        assertEquals(5, delegate.hooks.keys.count { it.declaringClass == java.io.File::class.java && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType })
        leases.forEach { it.remove() }
        assertTrue(delegate.hooks.isEmpty())
    }

    @Test fun packageQueriesPreservePlatformExceptionsBeforeApplyingPackagePolicy() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_HOOK_PACKAGES)))
        try {
            val hooks = backend.hooks.filterKeys { it.name in setOf("getPackageInfo", "getApplicationInfo") &&
                it.parameterTypes.firstOrNull() == String::class.java }
            assertTrue(hooks.isNotEmpty())
            for ((method, hook) in hooks) {
                // The interceptor must leave every overload's flags and permission checks to Android.
                val args = arrayOfNulls<Any?>(method.parameterCount).also { it[0] = "org.lsposed.manager" }
                for (failure in listOf(SecurityException("platform permission denial"),
                    android.content.pm.PackageManager.NameNotFoundException("platform visibility"),
                    IllegalArgumentException("platform validation"))) {
                    var calls = 0
                    val actual = assertThrows(failure.javaClass) {
                        hook(null, args) { calls++; throw failure }
                    }
                    assertSame(method.toString(), failure, actual)
                    assertEquals(method.toString(), 1, calls)
                }
            }
        } finally { leases.forEach { it.remove() } }
    }

    @Test fun packageQueriesApplyPolicyOnlyAfterOneSuccessfulPlatformCall() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_HOOK_PACKAGES)))
        try {
            val hooks = backend.hooks.filterKeys { it.name in setOf("getPackageInfo", "getApplicationInfo") &&
                it.parameterTypes.contentEquals(arrayOf(String::class.java, Int::class.javaPrimitiveType!!)) }
            assertEquals(2, hooks.size)
            for ((method, hook) in hooks) {
                for (flags in listOf(0, 0x00040000, 0x00400000)) {
                    var calls = 0
                    assertThrows(android.content.pm.PackageManager.NameNotFoundException::class.java) {
                        hook(null, arrayOf("org.lsposed.manager", flags)) { calls++; Any() }
                    }
                    assertEquals(method.toString(), 1, calls)
                }
                val visible = Any()
                var calls = 0
                assertSame(visible, hook(null, arrayOf("com.example.visible", 0)) { calls++; visible })
                assertEquals(1, calls)
            }
        } finally { leases.forEach { it.remove() } }
    }

    @Test fun reportedModuleMetadataQueriesKeepVisibleEntriesUnchanged() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_HOOK_PACKAGES)))
        try {
            val packages = listOf("com.flass.layoutinspect", "me.yxp.qfun", "com.example.visible").map { name ->
                android.content.pm.PackageInfo().also { it.packageName = name }
            }
            val applications = packages.map { item ->
                android.content.pm.ApplicationInfo().also { it.packageName = item.packageName }
            }
            for ((methodName, entries) in listOf("getInstalledPackages" to packages, "getInstalledApplications" to applications)) {
                val hook = backend.hooks.entries.single { it.key.name == methodName &&
                    it.key.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType!!)) }.value
                var calls = 0
                val result = hook(null, arrayOf(0x80)) { calls++; entries } as List<*>
                assertEquals(methodName, 1, calls)
                assertEquals(methodName, 1, result.size)
                assertSame(entries.last(), result.single())
                assertEquals(3, entries.size)
            }
        } finally { leases.forEach { it.remove() } }
    }

    @Test fun builtInRiskyAppsAreHiddenByDefaultButNeverTheHostItself() {
        val backend = Backend()
        Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_HOOK_PACKAGES)), hostPackage = "com.topjohnwu.magisk")
        val hook = backend.hooks.entries.single { it.key.name == "getPackageInfo" &&
            it.key.parameterTypes.contentEquals(arrayOf(String::class.java, Int::class.javaPrimitiveType!!)) }.value
        assertThrows(android.content.pm.PackageManager.NameNotFoundException::class.java) {
            hook(null, arrayOf("com.omarea.vtools", 0)) { Any() }
        }
        val visible = Any()
        assertSame(visible, hook(null, arrayOf("com.topjohnwu.magisk", 0)) { visible })
        assertFalse(Hardening.hiddenPath("/data/data/com.topjohnwu.magisk"))
        assertTrue(Hardening.hiddenPath("/data/data/com.omarea.vtools"))
        assertTrue(Hardening.hiddenPath("/sdcard/Android/data/moe.shizuku.privileged.api"))
    }

    @Test fun directoryListingsStartedThroughProcessBuilderDropHiddenEntries() {
        val backend = Backend()
        Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_HOOK_PACKAGES, StealthFeature.HIDE_ROOT_FILES,
            StealthFeature.BLOCK_HOOK_PROBES), hiddenPackages = setOf("com.example.hidden")))
        val start = backend.hooks.entries.single { it.key.name == "start" }.value
        val hidden: (String) -> Boolean = { it.endsWith("/com.example.hidden") }
        fun output(vararg lines: String): Process {
            val bytes = (lines.joinToString("\n") + "\n").toByteArray()
            return object : Process() {
                private val input = java.io.ByteArrayInputStream(bytes)
                override fun getOutputStream(): java.io.OutputStream = java.io.ByteArrayOutputStream()
                override fun getInputStream(): java.io.InputStream = input
                override fun getErrorStream(): java.io.InputStream = java.io.ByteArrayInputStream(ByteArray(0))
                override fun waitFor(): Int = 0
                override fun exitValue(): Int = 0
                override fun destroy() = Unit
            }
        }
        val filtered = Hardening.listing(listOf("ls", "/sdcard/Android/data"), hidden) { output("keep", "com.example.hidden", "other") }
        filtered.inputStream.bufferedReader().use { assertEquals("keep\nother\n", it.readText()) }
        val plain = Hardening.listing(listOf("ls", "-l", "/sdcard/Android/data"), hidden) { output("a", "b") }
        assertSame(plain, plain)
        plain.inputStream.bufferedReader().use { assertEquals("a\nb\n", it.readText()) }
        val untouched = Hardening.listing(listOf("ls", "/sdcard/Music")) { output("com.example.hidden") }
        untouched.inputStream.bufferedReader().use { assertEquals("com.example.hidden\n", it.readText()) }
        val absent = ProcessBuilder("test", "-e", "/data/data/com.example.hidden")
        val shadow = start(absent, emptyArray()) { error("must not start") } as Process
        assertEquals(1, shadow.waitFor())
        shadow.inputStream.use { assertEquals(-1, it.read()) }
    }

    @Test fun commandMatchingUsesTheExecutableAndPreservesOrdinaryArguments() {
        for (command in listOf("su -c id", "/system/xbin/su", "which su", "sh -c 'su -c id'"))
            assertTrue(command, Hardening.suspiciousCommand(command))
        for (command in listOf("sum archive.zip", "surfaceflinger", "echo magisk", "cat /sdcard/superuser.txt", "getprop ro.product.model"))
            assertFalse(command, Hardening.suspiciousCommand(command))
        assertFalse(Hardening.suspiciousCommand(listOf("echo", "su")))
        assertTrue(Hardening.suspiciousCommand(listOf("sh", "-c", "su -c id")))
    }

    @Test fun everyRuntimeExecOverloadIsCoveredWithoutRepeatingHostCalls() {
        val backend = Backend()
        Hardening.install(backend, StealthPolicy(setOf(StealthFeature.BLOCK_HOOK_PROBES)))
        val exec = backend.hooks.filterKeys { it.declaringClass == Runtime::class.java && it.name == "exec" }
        assertEquals(Runtime::class.java.declaredMethods.count { it.name == "exec" }, exec.size)
        for ((method, hook) in exec) {
            val args = arrayOfNulls<Any>(method.parameterCount)
            args[0] = if (method.parameterTypes[0] == String::class.java) "su -c id" else arrayOf("su", "-c", "id")
            val process = hook(null, args) { error("must not launch su") } as Process
            assertEquals(1, process.waitFor())
            assertFalse(process.isAlive)
            assertEquals(-1, process.inputStream.read())
            assertThrows(java.io.IOException::class.java) { process.outputStream.write(1) }
            args[0] = if (method.parameterTypes[0] == String::class.java) "echo su" else arrayOf("echo", "su")
            var calls = 0
            val sentinel = Any()
            assertSame(sentinel, hook(null, args) { calls++; sentinel })
            assertEquals(1, calls)
        }
    }

    @Test fun mapLinesSupport32And64BitAddressesWithoutMatchingOrdinaryText() {
        assertTrue(Hardening.tracedMapLine("70000000-70001000 r-xp 00000000 00:00 0 /data/libhookit.so"))
        assertTrue(Hardening.tracedMapLine("7f1234567000-7f1234577000 r-xp 00000000 00:00 0 /data/libhookit.so"))
        assertFalse(Hardening.tracedMapLine("hookit: a normal document paragraph"))
        assertFalse(Hardening.tracedMapLine("7f1234567000-7f1234577000 r-xp 00000000 00:00 0 /system/lib64/libc.so"))
        assertFalse(Hardening.tracedMapLine("70000000-70001000 ordinary hookit text"))
        assertTrue(Hardening.tracedMapLine("70000000-70001000 r-xp 00000000 00:00 0 /data/libdexkit.so (deleted)"))
        assertTrue(Hardening.tracedMapLine("70000000-70001000 r-xp 00000000 00:00 0 /data/app/~~abc/com.dreamfly.hookit-random/base.apk"))
        assertFalse(Hardening.tracedMapLine("70000000-70001000 r--p 00000000 00:00 0 /sdcard/Documents/frida-guide.pdf"))
        assertFalse(Hardening.tracedMapLine("70000000-70001000 r--p 00000000 00:00 0 /data/user/0/com.example.hookitnotes/files/content.dex"))
        assertFalse(Hardening.tracedMapLine("70000000-70001000 r--p 00000000 00:00 0 /data/app/com.dreamfly.hookitnotes-random/base.apk"))
        assertTrue(Hardening.tracedMapLine("70000000-70001000 r-xp 00000000 00:00 0 /data/app/~~abc/org.lsposed.manager-1/base.apk"))
        assertTrue(Hardening.tracedMapLine("70000000-70001000 r-xp 00000000 00:00 0 /memfd:lspd.dex (deleted)"))
        assertTrue(Hardening.tracedMapLine("70000000-70001000 r-xp 00000000 00:00 0 /data/adb/lspd/apk/lspd.apk"))
        assertFalse(Hardening.tracedMapLine("70000000-70001000 r--p 00000000 00:00 0 /sdcard/Documents/lsposed-guide.pdf"))
        assertFalse(Hardening.tracedMapLine("70000000-70001000 r--p 00000000 00:00 0 /data/app/host/lib/libbusiness.so"))
    }

    @Test fun generatedHookClassesAndBridgeMarkersAreTraced() {
        assertTrue(Hardening.tracedFrame("LSPHooker_com_example_Host_m1"))
        assertTrue(Hardening.tracedFrame("io.github.libxposed.api.XposedInterface"))
        assertTrue(Hardening.tracedFrame("org.lsposed.lsplant.LSPHooker"))
        assertFalse(Hardening.tracedFrame("com.example.HookitDocument"))
        assertFalse(Hardening.tracedFrame("com.example.lspdfix"))
    }

    @Test fun aReaderContainingMapLikeTextKeepsItsContents() {
        val backend = Backend()
        Hardening.install(backend, StealthPolicy(setOf(StealthFeature.FILTER_PROC_MAPS)))
        val hook = backend.hooks.values.single()
        val line = "7f1234567000-7f1234577000 r-xp 00000000 00:00 0 /data/libhookit.so"
        BufferedReader(StringReader("$line\nplain")).use { reader ->
            var calls = 0
            assertEquals(line, hook(reader, emptyArray()) { calls++; reader.readLine() })
            assertEquals(1, calls)
            assertEquals("plain", reader.readLine())
        }
    }

    @Test fun ownMapPathsAndFrameworkFramesUseExplicitBoundaries() {
        assertTrue(ProcMapFilter.ownMapsPath("/proc/self/maps", 123))
        assertTrue(ProcMapFilter.ownMapsPath("/proc/123/task/456/maps", 123))
        assertTrue(ProcMapFilter.ownMapsPath("/proc/self/task/456/maps", 123))
        assertTrue(ProcMapFilter.ownMapsPath("/proc/thread-self/task/456/maps", 123))
        assertTrue(ProcMapFilter.ownMapsPath("/proc/self/smaps", 123))
        assertTrue(ProcMapFilter.ownMapsPath("/proc/123/smaps_rollup", 123))
        assertTrue(ProcMapFilter.ownMapsPath("/proc/self/task/456/smaps", 123))
        assertFalse(ProcMapFilter.ownMapsPath("/proc/456/smaps", 123))
        assertFalse(ProcMapFilter.ownMapsPath("/proc/self/smaps.backup", 123))
        assertFalse(ProcMapFilter.ownMapsPath("/proc/456/maps", 123))
        assertFalse(ProcMapFilter.ownMapsPath("/sdcard/proc/self/maps", 123))
        assertFalse(ProcMapFilter.ownMapsPath("/proc/self/maps.backup", 123))
        assertTrue(Hardening.tracedFrame("org.lsposed.lspd.NativeBridge"))
        assertTrue(Hardening.tracedFrame("com.dreamfly.hookit.runtime.Hardening"))
        assertFalse(Hardening.tracedFrame("com.example.HookitDocument"))
        assertFalse(Hardening.tracedFrame("com.example.xposedTutorial.Reader"))
    }

    @Test fun allThreadStacksKeepHostFramesThreadsAndOrdering() {
        val backend = Backend()
        Hardening.install(backend, StealthPolicy(setOf(StealthFeature.FILTER_STACK_TRACE)))
        val hook = backend.hooks.entries.single { it.key.name == "getAllStackTraces" }.value
        val host = StackTraceElement("com.example.Reader", "read", "Reader.kt", 12)
        val framework = StackTraceElement("org.lsposed.lspd.NativeBridge", "invoke", "Bridge.java", 1)
        val first = Thread()
        val second = Thread()
        val source = linkedMapOf(first to arrayOf(host, framework), second to emptyArray<StackTraceElement>())
        var calls = 0
        val filtered = hook(null, emptyArray()) { calls++; source } as Map<*, *>
        assertEquals(1, calls)
        assertEquals(listOf(first, second), filtered.keys.toList())
        assertArrayEquals(arrayOf(host), filtered[first] as Array<*>)
        assertEquals(0, (filtered[second] as Array<*>).size)
        assertEquals(2, source[first]!!.size)
    }

    @Test fun ordinaryStackQueriesPreserveOriginalArraysAndMap() {
        val backend = Backend()
        Hardening.install(backend, StealthPolicy(setOf(StealthFeature.FILTER_STACK_TRACE)))
        val frames = arrayOf(StackTraceElement("com.example.Reader", "read", "Reader.kt", 12))
        backend.hooks.filterKeys { it.name == "getStackTrace" }.values.forEach { hook ->
            assertSame(frames, hook(null, emptyArray()) { frames })
        }
        val traces = linkedMapOf(Thread.currentThread() to frames)
        val all = backend.hooks.entries.single { it.key.name == "getAllStackTraces" }.value
        assertSame(traces, all(null, emptyArray()) { traces })
    }

    @Test fun fileInspectionFailuresDoNotReplaceHostValuesOrExceptions() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_ROOT_FILES)))
        try {
            val hook = backend.hooks.entries.single { it.key.declaringClass == java.io.File::class.java && it.key.name == "exists" }.value
            for (inspectionError in listOf(IllegalStateException("path unavailable"), NoClassDefFoundError("path unavailable"))) {
                val file = object : java.io.File("unused") {
                    override fun getPath(): String = throw inspectionError
                }
                var calls = 0
                assertEquals(true, hook(file, emptyArray()) { calls++; true })
                assertEquals(1, calls)
                val expected = java.io.IOException("host failure")
                val actual = assertThrows(java.io.IOException::class.java) {
                    hook(file, emptyArray()) { calls++; throw expected }
                }
                assertSame(expected, actual)
                assertEquals(2, calls)
            }
        } finally { leases.forEach { it.remove() } }
    }

    @Test fun directoryFilteringPreservesNullsComponentTypesAndUnchangedResults() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(setOf(StealthFeature.HIDE_ROOT_FILES)))
        try {
            val list = backend.hooks.entries.single { it.key.declaringClass == java.io.File::class.java &&
                it.key.name == "list" && it.key.parameterCount == 0 }.value
            val directory = java.io.File("/system/xbin")
            val original = arrayOf<String?>(null, "keep")
            assertSame(original, list(directory, emptyArray()) { original })
            val source = arrayOf<String?>(null, "other", "keep")
            assertSame(source, list(directory, emptyArray()) { source })

            val listFiles = backend.hooks.entries.single { it.key.declaringClass == java.io.File::class.java &&
                it.key.name == "listFiles" && it.key.parameterCount == 0 }.value
            val unreadable = object : java.io.File("unused") {
                override fun getAbsolutePath(): String = throw IllegalStateException("unavailable")
            }
            val hidden = object : java.io.File("unused") {
                override fun getAbsolutePath(): String = "/system/xbin/su"
            }
            val files = arrayOf<java.io.File?>(null, unreadable, hidden)
            val visible = listFiles(directory, emptyArray()) { files } as Array<*>
            assertEquals(files.javaClass, visible.javaClass)
            assertArrayEquals(arrayOf<java.io.File?>(null, unreadable), visible)
            assertArrayEquals(arrayOf<java.io.File?>(null, unreadable, hidden), files)
        } finally { leases.forEach { it.remove() } }
    }


    class PackageEntry(@JvmField val packageName: String)

    @Test fun packageListFilteringUsesOnlyItsOriginalIterationSnapshot() {
        val backend = Backend()
        val leases = Hardening.install(backend, StealthPolicy(
            setOf(StealthFeature.HIDE_HOOK_PACKAGES), setOf("com.example.hidden")))
        try {
            val hook = backend.hooks.entries.first { it.key.name == "getInstalledPackages" }.value
            val keep = PackageEntry("com.example.visible")
            val remove = PackageEntry("com.example.hidden")
            val backing = arrayListOf<Any?>(keep, null, remove)
            var iterations = 0
            val snapshotList = object : AbstractList<Any?>() {
                override val size: Int get() = backing.size
                override fun get(index: Int): Any? = backing[index]
                override fun iterator(): Iterator<Any?> {
                    iterations++
                    val snapshot = backing.toList()
                    backing.clear()
                    return snapshot.iterator()
                }
                override fun subList(fromIndex: Int, toIndex: Int): List<Any?> =
                    error("must not reconstruct a prefix from the live collection")
            }
            var originalCalls = 0
            val filtered = hook(null, emptyArray()) { originalCalls++; snapshotList } as List<*>
            assertEquals(listOf(keep, null), filtered)
            assertEquals(1, iterations)
            assertEquals(1, originalCalls)
            val ordinary = listOf(keep, null, Any())
            assertSame(ordinary, hook(null, emptyArray()) { ordinary })
        } finally {
            leases.forEach { it.remove() }
            Hardening.updatePolicy(StealthPolicy.OFF, null)
        }
    }

}
