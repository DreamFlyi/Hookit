package com.dreamfly.hookit.runtime

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.dreamfly.hookit.core.*
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.Signature
import javax.crypto.Cipher
import javax.crypto.Mac

internal object ExtensionGuard {
    private val depth = ThreadLocal<Boolean>()
    val active get() = depth.get() == true
    fun <T> run(block: () -> T): T {
        val old = depth.get(); depth.set(true)
        return try { block() } finally { if (old == null) depth.remove() else depth.set(old) }
    }
}

internal class ExtensionContentRecorder(private val settings: ExtensionSettings, private val enabled: () -> Boolean) {
    private val format = ExtensionValueFormatter(settings.records)
    private val buffer = ExtensionRecordBuffer(settings.records)
    @Volatile private var active = true

    fun capture(feature: CustomExtension, method: Method, receiver: Any?, args: Array<Any?>, original: () -> Any?): Any? {
        if (!active || !enabled() || ExtensionGuard.active || !buffer.acquire(feature)) return original()
        val before = safe { describe(feature, receiver) + "\n" + arguments(method, args, null, false) }
        val stack = if (settings.records.stack) safe {
            Throwable().stackTrace.asSequence().filterNot { it.className.startsWith("com.dreamfly.hookit.") }
                .take(32).joinToString("\n")
        } else ""
        // Positions are sampled without reading or mutating the host buffers.
        val positions = args.map { (it as? ByteBuffer)?.position() }
        var result: Any? = null
        var error: Throwable? = null
        try { result = original(); return result }
        catch (failure: Throwable) { error = failure; throw failure }
        finally {
            if (active && enabled() && !(result is org.json.JSONObject && !settings.content.jsonObjects) &&
                !(result is org.json.JSONArray && !settings.content.jsonArrays)) safe {
                val body = buildString {
                    append(System.currentTimeMillis()).append(" thread=").append(Thread.currentThread().name.take(100))
                    append('\n').append(method.declaringClass.name).append('.').append(method.name)
                    append(method.parameterTypes.joinToString(prefix = "(", postfix = ")") { it.simpleName })
                    append('\n').append(before.take(settings.records.maxChars / 2))
                    if (error != null) append("\nthrows=").append(error.javaClass.name).append(':').append(error.message?.take(500))
                    else {
                        append("\nresult=").append(value(result))
                        append('\n').append(arguments(method, args, result, true))
                        args.forEachIndexed { index, arg ->
                            if (arg is ByteBuffer && positions[index] != null && arg.position() > positions[index]!!) {
                                val copy = arg.duplicate().apply { limit(position()); position(positions[index]!!) }
                                append("\nbuffer[$index] advanced=").append(format.value(copy))
                            }
                        }
                    }
                    if (stack.isNotEmpty()) append("\nstack:\n").append(stack)
                }
                buffer.add(feature, body)
                ""
            }
        }
    }

    fun event(feature: CustomExtension, text: () -> String) {
        if (active && enabled() && buffer.acquire(feature)) safe { buffer.add(feature, text()); "" }
    }
    fun notice(feature: CustomExtension, text: String) {
        if (active && enabled() && buffer.acquire(feature, content = false)) buffer.add(feature, text)
    }
    fun drain() = if (active && enabled()) buffer.drain(buffer.drainBatch) else emptyList()
    fun close() { active = false; buffer.close() }

    private fun safe(block: () -> String): String = try { ExtensionGuard.run(block).take(settings.records.maxChars) }
        catch (_: Throwable) { "<内容不可读取>" }

    private fun arguments(method: Method, args: Array<Any?>, result: Any?, after: Boolean): String {
        val fileStream = method.declaringClass == java.io.FileInputStream::class.java ||
            method.declaringClass == java.io.FileOutputStream::class.java
        if (fileStream && settings.filePreviewBytes == 0) return "文件内容预览已关闭"
        val data = args.firstOrNull() as? ByteArray
        if (after && result is Int && result > 0) {
            val outputIndex = if (method.name in setOf("digest", "sign")) 0 else args.indexOfLast { it is ByteArray }.takeIf { it > 0 } ?: -1
            if (outputIndex >= 0 && args.getOrNull(outputIndex) is ByteArray) {
                val output = args[outputIndex] as ByteArray
                val offset = (args.getOrNull(outputIndex + 1) as? Int) ?: 0
                return "output=" + format.bytes(output, offset, result)
            }
        }
        if (method.name == "read" && !after) return ""
        if (data != null && args.getOrNull(1) is Int && args.getOrNull(2) is Int) {
            if (method.name == "read" && !after) return ""
            if (method.name != "read" && after) return ""
            val offset = args[1] as Int
            val requested = args[2] as Int
            val length = if (method.name == "read") (result as? Int)?.coerceAtLeast(0) ?: 0 else requested
            val preview = if (fileStream) minOf(length, settings.filePreviewBytes) else length
            return "offset=$offset length=$length\n" + format.bytes(data, offset, preview) +
                if (args.size > 3) "\n" + args.drop(3).take(8).joinToString("\n") { value(it).take(512) } else ""
        }
        if (method.name == "read" && after && data != null) return format.bytes(data, 0,
            minOf((result as? Int)?.coerceAtLeast(0) ?: 0, settings.filePreviewBytes))
        if (fileStream && !after && data != null) return format.bytes(data, 0, minOf(data.size, settings.filePreviewBytes))
        if (after) return ""
        return args.take(16).mapIndexed { i, arg -> "arg[$i]=${value(arg)}" }.joinToString("\n").take(settings.records.maxChars)
    }

    private fun describe(feature: CustomExtension, receiver: Any?): String = when (receiver) {
        is MessageDigest -> "algorithm=${receiver.algorithm}"
        is Mac -> "algorithm=${receiver.algorithm}"
        is Cipher -> "algorithm=${receiver.algorithm}\nIV=${format.value(receiver.iv)}"
        is Signature -> "algorithm=${receiver.algorithm}"
        is android.app.Dialog -> viewDescription(receiver.window?.decorView)
        is android.widget.PopupWindow -> viewDescription(receiver.contentView)
        is org.json.JSONTokener -> "JSON input=" + (field(receiver, "in") as? String).orEmpty().take(settings.records.maxChars)
        is View -> viewDescription(receiver)
        is java.io.File -> "path=${receiver.path.take(1024)}"
        is java.io.FileInputStream, is java.io.FileOutputStream -> "path=${field(receiver, "path") as? String ?: "FileDescriptor"}"
        is android.widget.Toast -> "text=${value(field(receiver, "mText"))}\n${viewDescription(field(receiver, "mNextView") as? View)}"
        else -> feature.title
    }

    private fun value(item: Any?): String = when (item) {
        is Intent -> buildString {
            append("Intent action=").append(item.action).append(" component=").append(item.component?.flattenToShortString())
            append(" data=").append(item.dataString).append(" flags=").append(item.flags)
            append(" extras=").append(value(item.extras))
        }
        is Bundle -> item.keySet().take(32).joinToString(prefix = "{", postfix = "}") { key ->
            @Suppress("DEPRECATION") val v = item.get(key)
            "$key=${if (v is Bundle || v is Intent) "<nested>" else format.value(v).take(512)}"
        }
        is ClipData -> clipText(item, settings.records.maxChars)
        is android.net.Uri -> item.toString().take(settings.records.maxChars)
        is android.content.pm.Signature -> format.bytes(item.toByteArray())
        is android.content.pm.PackageInfo -> {
            @Suppress("DEPRECATION") val certs = item.signatures ?: item.signingInfo?.apkContentsSigners
            "package=${item.packageName} version=${item.longVersionCode}\n" + value(certs)
        }
        is org.json.JSONObject -> item.keys().asSequence().take(32).joinToString(prefix = "{", postfix = "}") { key ->
            "$key=${format.value(item.opt(key)).take(256)}"
        }
        is org.json.JSONArray -> (0 until minOf(item.length(), 32)).joinToString(prefix = "[", postfix = "]") { index ->
            format.value(item.opt(index)).take(256)
        }
        is Array<*> -> item.take(16).joinToString { if (it is Intent || it is android.content.pm.Signature) value(it) else format.value(it) }.take(settings.records.maxChars)
        is Map<*, *> -> item.entries.take(32).joinToString { "${format.value(it.key)}=${format.value(it.value)}" }.take(settings.records.maxChars)
        else -> format.value(item)
    }.take(settings.records.maxChars)

    companion object {
        fun field(instance: Any, name: String): Any? {
            var type: Class<*>? = instance.javaClass
            while (type != null) {
                try { return type.getDeclaredField(name).apply { isAccessible = true }.get(instance) }
                catch (_: NoSuchFieldException) { type = type.superclass }
            }
            return null
        }
        fun clipText(clip: ClipData?, limit: Int = 8192): String = buildString {
            if (clip != null) for (index in 0 until minOf(clip.itemCount, 32)) {
                if (length >= limit) break
                val item = clip.getItemAt(index)
                if (index > 0) append('\n')
                append((item.text?.toString() ?: item.uri?.toString() ?: item.intent?.toUri(0).orEmpty()).take(limit - length))
            }
        }.take(limit)
        fun views(root: View?): List<View> {
            if (root == null) return emptyList()
            val pending = ArrayDeque<View>().apply { add(root) }
            val result = mutableListOf<View>()
            while (pending.isNotEmpty() && result.size < 256) {
                val item = pending.removeFirst(); result += item
                if (item is ViewGroup) for (i in 0 until minOf(item.childCount, 256 - result.size)) {
                    if (pending.size >= 256) break
                    pending.add(item.getChildAt(i))
                }
            }
            return result
        }
        fun viewDescription(root: View?): String = views(root).joinToString("\n") { view ->
            val id = runCatching { view.resources.getResourceName(view.id) }.getOrDefault(view.id.toString())
            "${view.javaClass.simpleName} id=$id text=${(view as? TextView)?.text?.take(256)?.toString().orEmpty()}"
        }.take(8192)
    }
}
