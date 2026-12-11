package com.dreamfly.hookit.runtime

import android.app.Application
import android.app.Instrumentation
import android.content.ContentResolver
import android.content.res.AssetManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Process
import android.provider.Settings
import android.util.Base64
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import android.webkit.WebView
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.pm.SigningInfo
import android.hardware.SensorManager
import android.app.Activity
import android.app.Dialog
import android.view.View
import android.widget.PopupWindow
import android.widget.Toast
import com.dreamfly.hookit.core.CustomExtension
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import java.lang.reflect.Method
import java.net.URL
import java.security.MessageDigest
import java.security.Signature
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test

class ExtensionMonitorTest {
    private class Backend(val rejected: Method? = null) : HookBackend {
        val hooks = mutableMapOf<Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()

        override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease =
            error("monitor needs the receiver")

        override fun installContext(method: Method,
            interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
            check(method != rejected)
            check(hooks.put(method, interceptor) == null)
            return HookLease { hooks.remove(method) }
        }

        fun hook(type: Class<*>, name: String, vararg parameters: Class<*>) =
            hooks.getValue(type.getDeclaredMethod(name, *parameters))
    }

    private class NamedDigest(name: String) : MessageDigest(name) {
        override fun engineUpdate(input: Byte) {}
        override fun engineUpdate(input: ByteArray, offset: Int, len: Int) {}
        override fun engineDigest() = byteArrayOf()
        override fun engineReset() {}
    }

    @Test fun recordsPublicTerminalOperationsAndPreservesValuesAndExceptions() {
        val monitor = ExtensionMonitor(CustomExtension.algorithmFamilies) { true }
        val backend = Backend()
        monitor.install(backend) { _, method -> fail(method) }
        assertEquals(setOf("digest", "update", "reset"), backend.hooks.keys.filter { it.declaringClass == MessageDigest::class.java }.map { it.name }.toSet())
        backend.hook(Mac::class.java, "doFinal")
        backend.hook(Cipher::class.java, "doFinal")
        backend.hook(Signature::class.java, "sign")
        backend.hook(Signature::class.java, "verify", ByteArray::class.java)
        backend.hook(Base64::class.java, "decode", String::class.java, Int::class.javaPrimitiveType!!)
        val digest = MessageDigest.getInstance("SHA-256")
        val outer = backend.hook(MessageDigest::class.java, "digest", ByteArray::class.java)
        val inner = backend.hook(MessageDigest::class.java, "digest")
        val secret = object { override fun toString(): String = error("unexpected argument inspection") }
        val returned = byteArrayOf(11, 22)
        var hostCalls = 0
        assertSame(returned, outer(digest, arrayOf(secret)) {
            inner(digest, emptyArray()) { hostCalls++; returned }
        })
        val originalError = IllegalArgumentException("host data")
        assertSame(originalError, runCatching {
            inner(digest, emptyArray()) { hostCalls++; throw originalError }
        }.exceptionOrNull())
        assertEquals(2, hostCalls)
        val report = monitor.drain().single()
        assertEquals(CustomExtension.ALGORITHMS, report.feature)
        val summary = report.text
        assertTrue(summary, Regex("""MessageDigest\.digest\nSHA-256  调用 2 次，异常 1 次，平均 \d+ ns""").matches(summary))
        assertTrue(monitor.drain().isEmpty())
    }

    @Test fun base64DelegationIsCountedOnceAndConcurrentCallsAreIndependent() {
        val monitor = ExtensionMonitor(setOf(CustomExtension.BASE64)) { true }
        val backend = Backend()
        monitor.install(backend) { _, method -> fail(method) }
        val encode = backend.hook(Base64::class.java, "encode", ByteArray::class.java, Int::class.javaPrimitiveType!!)
        val encodeString = backend.hook(Base64::class.java, "encodeToString", ByteArray::class.java, Int::class.javaPrimitiveType!!)
        val workers = Executors.newFixedThreadPool(4)
        try {
            val jobs = List(4) {
                workers.submit {
                    repeat(50) { encodeString(null, emptyArray()) { encode(null, emptyArray()) { null } } }
                }
            }
            jobs.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            workers.shutdownNow()
        }
        assertTrue(monitor.drain().single().text.contains("Base64  调用 200 次，异常 0 次"))
    }

    @Test fun unknownProviderNamesShareOneBucketAndDisabledCallbacksPassThrough() {
        var allow = true
        val monitor = ExtensionMonitor(setOf(CustomExtension.ALGORITHMS, CustomExtension.MAC)) { allow }
        val rejected = Mac::class.java.getDeclaredMethod("doFinal")
        val backend = Backend(rejected)
        val failures = mutableListOf<String>()
        val leases = monitor.install(backend) { feature, method ->
            assertEquals(CustomExtension.MAC, feature)
            failures += method
        }
        assertEquals(listOf("Mac.doFinal"), failures)
        val call = backend.hook(MessageDigest::class.java, "digest")
        repeat(80) { call(NamedDigest("private-provider-name-$it"), emptyArray()) { null } }
        val lines = monitor.drain().single().text.lines()
        assertEquals(2, lines.size)
        assertTrue(lines.last().startsWith("其他  调用 80 次，异常 0 次，平均 "))
        val digest = NamedDigest("SHA-256")
        allow = false
        var calls = 0
        call(digest, emptyArray()) { calls++ }
        allow = true
        call(digest, emptyArray()) { calls++; monitor.disable() }
        leases.forEach { it.remove() }
        assertTrue(backend.hooks.isEmpty())
        call(digest, emptyArray()) { calls++ }
        assertEquals(3, calls)
        assertTrue(monitor.drain().isEmpty())
    }

    @Test fun disableBetweenCompletionCheckAndRecordCannotRepopulateCounters() {
        var hostCalls = 0
        lateinit var monitor: ExtensionMonitor
        monitor = ExtensionMonitor(setOf(CustomExtension.ALGORITHMS)) {
            if (hostCalls > 0) monitor.disable()
            true
        }
        val backend = Backend()
        monitor.install(backend) { _, method -> fail(method) }
        val call = backend.hook(MessageDigest::class.java, "digest")
        val result = byteArrayOf(42)
        assertSame(result, call(NamedDigest("SHA-256"), emptyArray()) { hostCalls++; result })
        assertEquals(1, hostCalls)
        assertTrue(monitor.drain().isEmpty())
    }

    @Test fun extensionsRegisterIndependentlyAndReportOnlyFixedApiNames() {
        val expected = mapOf(
            CustomExtension.ALGORITHMS to setOf(MessageDigest::class.java),
            CustomExtension.MAC to setOf(Mac::class.java),
            CustomExtension.CIPHER to setOf(Cipher::class.java),
            CustomExtension.SIGNATURE to setOf(Signature::class.java),
            CustomExtension.BASE64 to setOf(Base64::class.java, java.util.Base64.Encoder::class.java, java.util.Base64.Decoder::class.java),
            CustomExtension.DIALOG to setOf(Dialog::class.java),
            CustomExtension.POPUP to setOf(PopupWindow::class.java),
            CustomExtension.TOAST to setOf(Toast::class.java),
            CustomExtension.CLICK to setOf(View::class.java),
            CustomExtension.CLIPBOARD to setOf(ClipboardManager::class.java),
            CustomExtension.SENSORS to setOf(SensorManager::class.java),
            CustomExtension.NETWORK to setOf(URL::class.java),
            CustomExtension.WEBVIEW_NAVIGATION to setOf(WebView::class.java),
            CustomExtension.WEBVIEW_SCRIPT to setOf(WebView::class.java),
            CustomExtension.JSON to setOf(JSONObject::class.java, JSONArray::class.java, JSONTokener::class.java),
            CustomExtension.ACTIVITY_NAVIGATION to setOf(Activity::class.java, ContextWrapper::class.java),
            CustomExtension.APP_FILES to setOf(ContextWrapper::class.java),
            CustomExtension.ACTIVITY_LIFECYCLE to setOf(Activity::class.java),
            CustomExtension.APP_SIGNATURE to (setOf(SigningInfo::class.java) + listOfNotNull(runCatching { Class.forName("android.app.ApplicationPackageManager") }.getOrNull())),
            CustomExtension.APP_LIFECYCLE to setOf(Application::class.java, Instrumentation::class.java),
            CustomExtension.INTENT_DISPATCH to setOf(ContextWrapper::class.java),
            CustomExtension.CONTACT_ACCESS to setOf(ContentResolver::class.java),
            CustomExtension.DEVICE_SETTINGS to setOf(Settings.Global::class.java, Settings.Secure::class.java),
            CustomExtension.NETWORK_STATUS to setOf(ConnectivityManager::class.java, NetworkCapabilities::class.java),
            CustomExtension.FILE_OPERATIONS to setOf(File::class.java),
            CustomExtension.FILE_STREAMS to setOf(FileInputStream::class.java, FileOutputStream::class.java, AssetManager::class.java),
            CustomExtension.PROCESS_EXIT to setOf(Runtime::class.java, Process::class.java),
        )
        assertEquals(CustomExtension.entries.filterNot { it.isControl }.toSet(), expected.keys)
        val allTargets = mutableSetOf<Method>()
        val opaque = object {
            override fun toString(): String = error("read host value")
            override fun hashCode(): Int = error("hashed host value")
            override fun equals(other: Any?): Boolean = error("compared host value")
        }
        for ((feature, owners) in expected) {
            val backend = Backend()
            val monitor = ExtensionMonitor(setOf(feature)) { true }
            val leases = monitor.install(backend) { _, method -> fail("$feature: $method") }
            assertEquals(owners, backend.hooks.keys.map { it.declaringClass }.toSet())
            backend.hooks.forEach { (method, callback) ->
                assertTrue("$method belongs to more than one feature", allTargets.add(method))
                var calls = 0
                assertSame(opaque, callback(opaque, arrayOf(opaque)) { calls++; opaque })
                assertEquals(1, calls)
            }
            val reports = monitor.drain()
            if (feature in setOf(CustomExtension.CONTACT_ACCESS, CustomExtension.DEVICE_SETTINGS)) assertTrue(reports.isEmpty())
            else assertTrue(reports.isNotEmpty())
            assertTrue(reports.all { it.feature == feature && it.text.isNotBlank() && it.text.length < 4000 })
            assertTrue(reports.none { it.text.contains("opaque") })
            leases.forEach { it.remove() }
            assertTrue(backend.hooks.isEmpty())
        }
    }

    @Test fun guardedOperationsDoNotRepeatOrSwallowHostExceptions() {
        val monitor = ExtensionMonitor(setOf(CustomExtension.DEVICE_SETTINGS)) { true }
        val backend = Backend()
        monitor.install(backend) { _, method -> fail(method) }
        val get = backend.hook(Settings.Global::class.java, "getInt", ContentResolver::class.java, String::class.java)
        val problem = IllegalStateException("private host error")
        var calls = 0
        assertSame(problem, runCatching {
            get(null, arrayOf(null, "unrelated_secret")) { calls++; throw problem }
        }.exceptionOrNull())
        val sentinel = Any()
        assertSame(sentinel, get(null, arrayOf(null, Settings.Global.ADB_ENABLED)) { calls++; sentinel })
        assertEquals(2, calls)
        val report = monitor.drain().single().text
        assertTrue(report.startsWith("Global.getInt  调用 1 次，异常 0 次"))
        assertFalse(report.contains("unrelated_secret"))
        assertFalse(report.contains(Settings.Global.ADB_ENABLED))
    }

    @Test fun anAlgorithmFilterAppliesToAllStagesWithoutChangingCalls() {
        val monitor = ExtensionMonitor(setOf(CustomExtension.ALGORITHMS),
            mapOf(CustomExtension.ALGORITHMS to setOf("SHA-3"))) { true }
        val backend = Backend()
        monitor.install(backend) { _, method -> fail(method) }
        val reset = backend.hook(MessageDigest::class.java, "reset")
        val terminal = backend.hook(MessageDigest::class.java, "digest")
        val md = NamedDigest("sha3-384")
        var calls = 0
        reset(md, emptyArray()) { calls++ }
        terminal(md, emptyArray()) { calls++ }
        terminal(NamedDigest("MD5"), emptyArray()) { calls++ }
        assertEquals(3, calls)
        val summary = monitor.drain().single().text
        assertTrue(summary.contains("MessageDigest.digest\nSHA-3  调用 1 次"))
        assertTrue(summary.contains("MessageDigest.reset\nSHA-3  调用 1 次"))
        assertFalse(summary.contains("MD5"))
    }

    @Test fun webViewNavigationAndScriptEventsHaveSeparateSummaries() {
        val selected = setOf(CustomExtension.WEBVIEW_SCRIPT, CustomExtension.WEBVIEW_NAVIGATION)
        val monitor = ExtensionMonitor(selected) { true }
        val backend = Backend()
        monitor.install(backend) { _, method -> fail(method) }
        val receiver = Any()
        val js = backend.hook(WebView::class.java, "evaluateJavascript", String::class.java, android.webkit.ValueCallback::class.java)
        val load = backend.hook(WebView::class.java, "loadUrl", String::class.java)
        val withHeaders = backend.hook(WebView::class.java, "loadUrl", String::class.java, Map::class.java)
        js(receiver, arrayOf("secret script", null)) { null }
        load(receiver, arrayOf("private url")) {
            withHeaders(receiver, arrayOf("private url", mapOf("private header" to "private value"))) { null }
        }
        val reports = monitor.drain()
        assertEquals(listOf(CustomExtension.WEBVIEW_NAVIGATION, CustomExtension.WEBVIEW_SCRIPT), reports.map { it.feature })
        assertTrue(reports[0].text.startsWith("WebView.loadUrl  调用 1 次，异常 0 次"))
        assertTrue(reports[1].text.startsWith("WebView.evaluateJavascript  调用 1 次，异常 0 次"))
        assertTrue(reports.none { "private" in it.text || "secret" in it.text })
    }
}
