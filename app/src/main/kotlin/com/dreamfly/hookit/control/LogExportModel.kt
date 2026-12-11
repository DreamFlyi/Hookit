package com.dreamfly.hookit.control

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.dreamfly.hookit.BuildConfig
import com.dreamfly.hookit.core.PresetCatalog
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Activity-owned state survives recreation while a system document picker or export is active. */
class LogExportModel(private val app: Application) : AndroidViewModel(app) {
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    var failed by mutableStateOf(false); private set
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, SynchronousQueue(),
        java.util.concurrent.ThreadFactory { Thread(it, "log-export").apply { isDaemon = true } })
    private val canceller = Executors.newFixedThreadPool(2) { Thread(it, "log-export-close").apply { isDaemon = true } }
    private var control: ExportControl? = null
    private var task: Future<*>? = null
    private var timeout: Runnable? = null
    private var destination: Uri? = null
    private var written: AtomicBoolean? = null
    private var generation = 0

    fun export(uri: Uri) {
        if (busy) return
        busy = true; message = "正在导出完整留存日志…"; failed = false
        val token = ++generation
        val completed = AtomicBoolean()
        destination = uri; written = completed
        val active = ExportControl("日志导出已取消") { action -> canceller.execute(action) }
        control = active
        timeout = Runnable {
            if (token != generation || completed.get()) return@Runnable
            generation++
            active.cancel(); task?.cancel(true); control = null; task = null
            busy = false; failed = true; message = "日志导出超时，请检查保存位置后重试"
            destination = null; written = null
            discard(uri)
        }.also { main.postDelayed(it, 60_000) }
        task = try { worker.submit {
            val result = runCatching {
                active.checkActive()
                LogStore.snapshot(app).use { snapshot ->
                val archive = File.createTempFile("runtime-logs-", ".zip", app.cacheDir)
                try {
                    archive.outputStream().use { LogArchive.write(it, snapshot, environment()) }
                    active.checkActive()
                    val signal = CancellationSignal()
                    active.onCancel(signal::cancel).use {
                        val descriptor = app.contentResolver.openFileDescriptor(uri, "wt", signal)
                            ?: error("无法打开保存位置")
                        active.onCancel { descriptor.close() }.use {
                            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                                archive.inputStream().use { input ->
                                    val buffer = ByteArray(32 * 1024)
                                    while (true) {
                                        active.checkActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        output.write(buffer, 0, count)
                                    }
                                }
                                active.checkActive()
                                output.flush()
                            }
                        }
                    }
                    completed.set(true)
                    snapshot.totalRecords
                } finally { archive.delete() }
                }
            }
            if (result.isFailure) discard(uri)
            main.post {
                if (token != generation) return@post
                timeout?.let(main::removeCallbacks); timeout = null
                control = null; task = null; busy = false; failed = result.isFailure
                destination = null; written = null
                message = result.fold({ "已导出 $it 条日志，包含运行环境与原始记录" },
                    { "日志导出失败：${it.message ?: "请检查保存位置"}" })
            }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {
            timeout?.let(main::removeCallbacks); timeout = null
            control = null; busy = false; failed = true
            destination = null; written = null
            message = "保存位置仍未响应，请更换位置后重试"
            discard(uri)
            null
        }
    }

    private fun environment() = """
        Hookit ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})
        Exported at: ${java.time.OffsetDateTime.now()}
        Preset revision: ${PresetCatalog.REVISION}
        Android: ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}
        Security patch: ${Build.VERSION.SECURITY_PATCH}
        Device: ${Build.MANUFACTURER} ${Build.MODEL}
        ABIs: ${Build.SUPPORTED_ABIS.joinToString()}
    """.trimIndent()

    private fun discard(uri: Uri) {
        runCatching { canceller.execute { runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) } } }
    }

    override fun onCleared() {
        generation++
        timeout?.let(main::removeCallbacks)
        control?.cancel(); task?.cancel(true)
        if (written?.get() != true) destination?.let(::discard)
        destination = null; written = null
        worker.shutdownNow(); canceller.shutdown()
    }
}
