package com.dreamfly.hookit.control

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import com.dreamfly.hookit.core.*
import com.dreamfly.hookit.platform.HostFingerprint
import com.dreamfly.hookit.platform.ReceiptProtocol

private val SESSION_ID = Regex("[0-9a-f-]{36}")

/** Diagnostic-only endpoint. The same-UID host can spoof diagnostics; these never authorize actions. */
class ReceiptProvider : ContentProvider() {
    private val lastReceipts = LinkedHashMap<String, Long>()
    override fun onCreate() = true
    @Synchronized override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        try { acceptReceipt(method, extras) } catch (_: Exception) { null }

    private fun acceptReceipt(method: String, extras: Bundle?): Bundle? {
        if (method != "report" || extras == null) return null
        val ctx = requireNotNull(context); val store = LocalStore(ctx)
        val uid = Binder.getCallingUid()
        val packages = ctx.packageManager.getPackagesForUid(uid) ?: return null
        val pkg = extras.getString("package") ?: return null
        val process = extras.getString("process") ?: return null
        if (pkg !in packages || process.length > 240 || !(process == pkg || process.startsWith("$pkg:"))) return null
        val info = HostFingerprint.packageInfo(ctx, pkg)
        if (info.applicationInfo?.uid != uid) return null
        val profile = store.profile(pkg) ?: return null
        val signers = info.signingInfo?.apkContentsSigners?.map { SnapshotCodec.sha256(it.toByteArray()) }?.sorted()?.distinct()
        val fingerprint = profile.fingerprint ?: return null
        if (signers != fingerprint.signers || info.longVersionCode != fingerprint.versionCode) return null
        if (extras.getLong("generation") != profile.revision) return null
        val state = extras.getString("state") ?: return null
        val session = extras.getString("session") ?: return null
        val hits = extras.getLong("hits")
        if (state !in ReceiptProtocol.states || !SESSION_ID.matches(session) || hits < 0) return null
        val now = SystemClock.elapsedRealtime()
        val key = "$pkg:$process"
        if (now - (lastReceipts[key] ?: -1000L) < 500) return null
        if (lastReceipts.size >= 128 && key !in lastReceipts) lastReceipts.remove(lastReceipts.keys.first())
        lastReceipts[key] = now
        store.prefs.edit().putString("receipt:$key", "${if (process == pkg) "主进程" else process.substringAfter(':')} · ${ReceiptProtocol.describe(state)} · $hits 次调用")
            .putString("receipt-state:$key", state)
            .putLong("receipt-time:$key", System.currentTimeMillis()).putLong("receipt-revision:$key", profile.revision).apply()
        return Bundle.EMPTY
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
