package com.dreamfly.hookit.platform

import android.content.Context
import android.net.Uri
import android.os.Bundle

object ReceiptProtocol {
    const val AUTHORITY = "com.dreamfly.hookit.receipts"
    val states = setOf("VALIDATING", "DISABLED", "STALE", "INSTALL_REQUESTED", "RULE_FAILURE", "FAILED", "RESTART_REQUIRED")
    fun describe(state: String): String = when (state) {
        "VALIDATING" -> "正在验证宿主"
        "DISABLED" -> "会话规则已停用"
        "STALE" -> "宿主变化，请重新扫描"
        "INSTALL_REQUESTED" -> "已请求安装 Hook"
        "RULE_FAILURE" -> "有规则出错，已按失败策略处理"
        "RESTART_REQUIRED" -> "旧会话已停用，请重启宿主"
        else -> "会话失败，请暂停并查看框架日志"
    }
    fun send(context: Context, generation: Long, session: String, state: String, hits: Long) {
        if (state !in states) return
        // The receipt provider is the only recurring cross-process call in the host while a rule is
        // live, so hidden traffic drops it entirely instead of merely silencing Logcat.
        if (DiagnosticLog.quiet) return
        val extras = Bundle().apply {
            putString("package", context.packageName)
            putString("process", android.app.Application.getProcessName())
            putLong("generation", generation); putString("session", session)
            putString("state", state); putLong("hits", hits)
        }
        // Diagnostics are best effort; no app arguments or returned values leave the host.
        try { context.contentResolver.call(Uri.parse("content://$AUTHORITY"), "report", null, extras) }
        catch (_: Exception) { }
    }
}
