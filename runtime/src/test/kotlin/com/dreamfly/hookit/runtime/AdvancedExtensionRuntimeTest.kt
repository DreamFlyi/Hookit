package com.dreamfly.hookit.runtime

import android.content.ContentResolver
import android.content.ContextWrapper
import android.provider.Settings
import com.dreamfly.hookit.core.*
import java.lang.reflect.Method
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class AdvancedExtensionRuntimeTest {
    private class Backend : HookBackend {
        val hooks = mutableMapOf<Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()
        override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease = error("receiver required")
        override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
            check(hooks.put(method, interceptor) == null)
            return HookLease { hooks.remove(method) }
        }
    }
    private fun context(): ContextWrapper {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return (field.get(null) as sun.misc.Unsafe).allocateInstance(ContextWrapper::class.java) as ContextWrapper
    }
    @Test fun adbSimulationPreservesReturnTypesAndOriginalExceptionsAndCanBeDisabled() {
        var enabled = true
        val failures = mutableListOf<String>()
        val runtime = AdvancedExtensionRuntime(context(), AppProfile("com.example.fixture", enabledExtensions = setOf(CustomExtension.HIDE_ADB)),
            { enabled }, { true }) { _, label -> failures += label }
        val backend = Backend(); val leases = runtime.install(backend, javaClass.classLoader!!)
        assertTrue(failures.toString(), failures.isEmpty())
        val stringMethod = Settings.Global::class.java.getDeclaredMethod("getString", ContentResolver::class.java, String::class.java)
        val intMethod = Settings.Global::class.java.getDeclaredMethod("getInt", ContentResolver::class.java, String::class.java)
        var calls = 0
        assertEquals("0", backend.hooks.getValue(stringMethod)(null, arrayOf(null, "adb_enabled")) { calls++; "1" })
        assertEquals(0, backend.hooks.getValue(intMethod)(null, arrayOf(null, "adb_enabled")) { calls++; 1 })
        assertEquals(0, calls)
        val exception = IllegalStateException("host exception")
        assertSame(exception, runCatching { backend.hooks.getValue(stringMethod)(null, arrayOf(null, "other")) { calls++; throw exception } }.exceptionOrNull())
        enabled = false
        assertEquals("1", backend.hooks.getValue(stringMethod)(null, arrayOf(null, "adb_enabled")) { calls++; "1" })
        assertEquals(2, calls)
        runtime.close(); leases.forEach(HookLease::remove); assertTrue(backend.hooks.isEmpty())
    }
    @Test fun exitControlIsIndependentOfRecordingAndCloseMakesOldCallbacksInert() {
        val runtime = AdvancedExtensionRuntime(context(), AppProfile("com.example.fixture",
            enabledExtensions = setOf(CustomExtension.BLOCK_SYSTEM_EXIT), extensionSettings = ExtensionSettings(records = ExtensionRecordSettings(enabled = false))),
            { true }, { false }) { _, label -> fail(label) }
        val backend = Backend(); runtime.install(backend, javaClass.classLoader!!)
        val exit = backend.hooks.getValue(Runtime::class.java.getDeclaredMethod("exit", Int::class.javaPrimitiveType))
        var calls = 0
        assertNull(exit(null, arrayOf(0)) { calls++; null }); assertEquals(0, calls)
        runtime.close()
        val value = Any()
        assertSame(value, exit(null, arrayOf(0)) { calls++; value }); assertEquals(1, calls)
        assertTrue(runtime.recorder.drain().isEmpty())
    }
    @Test fun detailRecorderNeverRepeatsNullReturningOriginalAndPreservesExceptionIdentity() {
        val settings = ExtensionSettings(records = ExtensionRecordSettings(captureValues = true))
        val recorder = ExtensionContentRecorder(settings) { true }
        val monitor = ExtensionMonitor(setOf(CustomExtension.ALGORITHMS), recorder = recorder) { true }
        val backend = Backend(); monitor.install(backend) { _, label -> fail(label) }
        val method = MessageDigest::class.java.getDeclaredMethod("digest", ByteArray::class.java)
        val callback = backend.hooks.getValue(method)
        val digest = MessageDigest.getInstance("SHA-256")
        var calls = 0
        assertNull(callback(digest, arrayOf("private input".toByteArray())) { calls++; null })
        val exception = IllegalArgumentException("same host error")
        assertSame(exception, runCatching { callback(digest, arrayOf(byteArrayOf(1))) { calls++; throw exception } }.exceptionOrNull())
        assertEquals(2, calls)
        val detail = recorder.drain()
        assertEquals(2, detail.size); assertTrue(detail.first().text.contains("private input"))
        assertTrue(detail.last().text.contains("throws=java.lang.IllegalArgumentException"))
    }
    @Test fun quietAndDefaultStatisticsNeverInspectArgumentContents() {
        val opaque = object { override fun toString(): String = error("not allowed") }
        val method = MessageDigest::class.java.getDeclaredMethod("digest")
        for (capture in listOf(false, true)) {
            val recorder = ExtensionContentRecorder(ExtensionSettings(records = ExtensionRecordSettings(captureValues = capture))) { !capture }
            var calls = 0
            val value = recorder.capture(CustomExtension.ALGORITHMS, method, null, arrayOf(opaque)) { calls++; opaque }
            assertSame(opaque, value); assertEquals(1, calls); assertTrue(recorder.drain().isEmpty())
        }
    }
    @Test fun sensorPolicyKeepsUnrelatedSensorsAndIncludesStepDetector() {
        for (type in listOf(1, 4, 10)) assertTrue(ExtensionSensorPolicy.disabled(type, false))
        for (type in listOf(9, 11, 18, 19)) {
            assertFalse(ExtensionSensorPolicy.disabled(type, false)); assertTrue(ExtensionSensorPolicy.disabled(type, true))
        }
        assertFalse(ExtensionSensorPolicy.disabled(5, true))
    }
    @Test fun instrumentationGuardRestoresNestedAndExceptionalScopes() {
        assertFalse(ExtensionGuard.active)
        assertThrows(IllegalStateException::class.java) { ExtensionGuard.run {
            assertTrue(ExtensionGuard.active); ExtensionGuard.run { assertTrue(ExtensionGuard.active) }
            assertTrue(ExtensionGuard.active); error("failed formatter")
        } }
        assertFalse(ExtensionGuard.active)
    }
    @Test fun interruptedInstallationReleasesEveryLeaseAlreadyAcquired() {
        var registered = 0
        var removed = 0
        val fatal = AssertionError("framework installation interrupted")
        val backend = object : HookBackend {
            override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease = error("receiver required")
            override fun installContext(method: Method, interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
                if (++registered == 2) throw fatal
                return HookLease { removed++ }
            }
        }
        val runtime = AdvancedExtensionRuntime(context(), AppProfile("com.example.fixture",
            enabledExtensions = setOf(CustomExtension.BLOCK_SYSTEM_EXIT)), { true }, { true }) { _, _ -> }
        assertSame(fatal, runCatching { runtime.install(backend, javaClass.classLoader!!) }.exceptionOrNull())
        assertEquals(2, registered)
        assertEquals(1, removed)
        assertTrue(runtime.recorder.drain().isEmpty())
    }
    @Test fun cancelledPatchLoadingDoesNotOpenTheSourceOrTouchTheLoader() {
        var opened = 0
        assertThrows(IllegalStateException::class.java) {
            ExtensionDexPatch.install(javaClass.classLoader!!, emptyList(), open = {
                opened++
                java.io.ByteArrayInputStream(byteArrayOf())
            }, allowed = { false })
        }
        assertEquals(0, opened)
    }
    @Test fun processKillControlCoversOtherPidsAsWellAsSelfLikeTheReference() {
        val backend = Backend()
        val runtime = AdvancedExtensionRuntime(context(), AppProfile("com.example.fixture",
            enabledExtensions = setOf(CustomExtension.BLOCK_PROCESS_KILL)), { true }, { true }) { _, label -> fail(label) }
        runtime.install(backend, javaClass.classLoader!!)
        val method = android.os.Process::class.java.getDeclaredMethod("killProcess", Int::class.javaPrimitiveType)
        var calls = 0
        for (pid in listOf(1, 12345, 99999)) assertNull(backend.hooks.getValue(method)(null, arrayOf(pid)) { calls++; null })
        assertEquals(0, calls)
        runtime.close()
    }
    @Test fun crashWrapperForwardsTheOriginalThrowableAndRestoresTheHostHandler() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        var received: Throwable? = null
        val delegate = Thread.UncaughtExceptionHandler { _, error -> received = error }
        Thread.setDefaultUncaughtExceptionHandler(delegate)
        try {
            val runtime = AdvancedExtensionRuntime(context(), AppProfile("com.example.fixture",
                enabledExtensions = setOf(CustomExtension.CRASH_RECORD),
                extensionSettings = ExtensionSettings(records = ExtensionRecordSettings(enabled = false))),
                { true }, { false }) { _, label -> fail(label) }
            val leases = runtime.install(Backend(), javaClass.classLoader!!)
            val error = IllegalStateException("original crash")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)
            assertSame(error, received)
            runtime.close(); leases.forEach(HookLease::remove)
            assertSame(delegate, Thread.getDefaultUncaughtExceptionHandler())
        } finally { Thread.setDefaultUncaughtExceptionHandler(original) }
    }
    @Test fun nullCrashDelegateUsesTheJvmFallbackWithoutReenteringTheDefaultHandler() {
        val original = Thread.getDefaultUncaughtExceptionHandler()
        val stderr = System.err
        val output = java.io.ByteArrayOutputStream()
        Thread.setDefaultUncaughtExceptionHandler(null)
        System.setErr(java.io.PrintStream(output))
        try {
            val runtime = AdvancedExtensionRuntime(context(), AppProfile("com.example.fixture",
                enabledExtensions = setOf(CustomExtension.CRASH_RECORD),
                extensionSettings = ExtensionSettings(records = ExtensionRecordSettings(enabled = false))),
                { true }, { false }) { _, label -> fail(label) }
            val leases = runtime.install(Backend(), javaClass.classLoader!!)
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException("fallback crash"))
            assertTrue(output.toString().contains("fallback crash"))
            runtime.close(); leases.forEach(HookLease::remove)
            assertNull(Thread.getDefaultUncaughtExceptionHandler())
        } finally { System.setErr(stderr); Thread.setDefaultUncaughtExceptionHandler(original) }
    }
    @Test fun dexBufferMeetsArtDirectBufferContractAndCannotBeMutatedThroughTheSourceArray() {
        val source = byteArrayOf(1, 2, 3)
        val buffer = ExtensionDexPatch.dexBuffer(source)
        source[0] = 99
        assertTrue(buffer.isDirect)
        assertTrue(buffer.isReadOnly)
        assertEquals(0, buffer.position())
        assertEquals(3, buffer.limit())
        assertEquals(1.toByte(), buffer.get(0))
    }
}
