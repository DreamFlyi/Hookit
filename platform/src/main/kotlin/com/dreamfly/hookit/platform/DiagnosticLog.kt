package com.dreamfly.hookit.platform

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.dreamfly.hookit.core.AliasNames
import com.dreamfly.hookit.core.CustomExtension
import com.dreamfly.hookit.core.StealthPolicy
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded asynchronous transport. Logging must never block an intercepted host call. */
object DiagnosticLog {
    val URI: Uri = Uri.parse("content://com.dreamfly.hookit.logs")
    private val queue = ArrayBlockingQueue<Bundle>(256)
    private val queueLock = Any()
    private var queuedChars = 0
    private var dropped = 0L
    private val draining = AtomicBoolean()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, AliasNames.thread("Hookit-logs")).apply { isDaemon = true } }
    @Volatile private var context: Context? = null
    @Volatile private var policy: StealthPolicy = StealthPolicy.OFF

    /** True while [StealthFeature.HIDE_TRAFFIC] is active; other senders must honour it too. */
    val quiet get() = policy.quiet

    /**
     * [policy] is the host profile of this process. While `HIDE_TRAFFIC` is set no Logcat line and
     * no manager callback is produced, which also removes the periodic provider traffic that a
     * packer could observe from inside the process.
     */
    fun bind(context: Context, policy: StealthPolicy = StealthPolicy.OFF) {
        this.context = context.applicationContext ?: context
        this.policy = policy
        if (policy.quiet) synchronized(queueLock) { queue.clear(); queuedChars = 0; dropped = 0 }
    }

    fun write(category: String, text: String, level: String = "INFO", ruleId: String? = null,
        extension: CustomExtension? = null, maxChars: Int = 4000, profileRevision: Long? = null) {
        if (policy.quiet) return
        // Detailed extension values stay in the authenticated manager store, not public Logcat.
        if (extension == null) Log.println(when (level) { "ERROR" -> Log.ERROR; "WARN" -> Log.WARN; else -> Log.INFO }, "Hookit-$category", text.take(4000))
        val ctx = context ?: return
        val item = Bundle().apply {
            putString("package", ctx.packageName); putString("process", Application.getProcessName())
            putString("category", category); putString("message", text.take(maxChars.coerceIn(1, 87381))); putString("level", level)
            if (ruleId != null) putString("ruleId", ruleId)
            if (extension != null) putString("extension", extension.name)
            if (profileRevision != null) putLong("revision", profileRevision)
        }
        synchronized(queueLock) {
            val weight = item.getString("message").orEmpty().length + 512
            if (queuedChars + weight > 2 * 1024 * 1024 || queue.remainingCapacity() == 0) {
                if (dropped < Long.MAX_VALUE) dropped++
                return
            }
            if (dropped > 0) {
                item.putString("message", "日志传输缓冲已满，先前省略 $dropped 条记录\n" + item.getString("message"))
                dropped = 0
            }
            item.putInt("queueWeight", weight)
            if (queue.offer(item)) queuedChars += weight
        }
        drain(ctx)
    }
    private fun drain(ctx: Context) {
        if (!draining.compareAndSet(false, true)) return
        worker.execute {
            try {
                while (true) {
                    if (policy.quiet) { synchronized(queueLock) { queue.clear(); queuedChars = 0; dropped = 0 }; break }
                    val item = synchronized(queueLock) { queue.poll()?.also { queuedChars -= it.getInt("queueWeight") } } ?: break
                    runCatching { ctx.contentResolver.call(URI, "append", null, item) }
                }
            } finally {
                draining.set(false)
                if (queue.isNotEmpty()) drain(ctx)
            }
        }
    }
}
