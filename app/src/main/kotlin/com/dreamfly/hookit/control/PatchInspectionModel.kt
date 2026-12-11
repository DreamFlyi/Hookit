package com.dreamfly.hookit.control

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.AndroidViewModel
import com.dreamfly.hookit.core.PatchInspector
import com.dreamfly.hookit.core.PatchReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.io.FileNotFoundException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal sealed interface PatchInspection {
    data object Reading : PatchInspection
    data object Cancelled : PatchInspection
    data class Failed(val reason: String) : PatchInspection
    data class Complete(val report: PatchReport, val dexBytes: Long) : PatchInspection
}

/** Keeps the selected package's read and its bounded summary across activity recreation. */
class PatchInspectionModel(private val app: Application) : AndroidViewModel(app) {
    private val results = mutableStateMapOf<String, PatchInspection>()
    private val jobs = mutableMapOf<String, Read>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, SynchronousQueue(),
        java.util.concurrent.ThreadFactory { Thread(it, "patch-inspection").apply { isDaemon = true } })

    private class Read {
        val control = ExportControl("补丁检查已取消") { action -> Dispatchers.IO.asExecutor().execute(action) }
        var future: Future<*>? = null
    }

    internal fun result(pkg: String): PatchInspection? = results[pkg]

    internal fun inspect(pkg: String, uri: Uri) {
        if (pkg in jobs) return
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            results[pkg] = PatchInspection.Failed("文件选择器未提供可读取的文档")
            return
        }
        val read = Read()
        jobs[pkg] = read
        results[pkg] = PatchInspection.Reading
        try {
            read.future = worker.submit {
                val result = try {
                    val signal = CancellationSignal()
                    val report = read.control.onCancel(signal::cancel).use {
                        read.control.checkActive()
                        val fd = app.contentResolver.openFileDescriptor(uri, "r", signal)
                            ?: throw FileNotFoundException("文件提供方未返回文档")
                        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                            read.control.onCancel(input::close).use {
                                read.control.checkActive()
                                PatchInspector.inspect(input)
                            }
                        }
                    }
                    PatchInspection.Complete(report, report.entries.sumOf { it.size })
                } catch (_: SecurityException) {
                    PatchInspection.Failed("读取权限已失效，请重新选择文件")
                } catch (_: FileNotFoundException) {
                    PatchInspection.Failed("所选文件已移动、删除，或文件提供方暂时无法打开它")
                } catch (error: Exception) {
                    PatchInspection.Failed(error.message?.take(240) ?: "读取失败（${error.javaClass.simpleName}）")
                }
                main.post {
                    if (jobs[pkg] === read) {
                        jobs.remove(pkg)
                        results[pkg] = result
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            jobs.remove(pkg)
            results[pkg] = PatchInspection.Failed("已有文件读取尚未结束，请稍后重试")
        }
    }

    internal fun cancel(pkg: String) {
        val read = jobs.remove(pkg) ?: return
        read.control.cancel()
        read.future?.cancel(true)
        results[pkg] = PatchInspection.Cancelled
    }

    override fun onCleared() {
        jobs.keys.toList().forEach(::cancel)
        worker.shutdownNow()
    }
}
