package com.dreamfly.hookit.control

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.core.CustomExtension

class LogProvider : ContentProvider() {
    private val rates = LinkedHashMap<Int, Pair<Long, Int>>()
    override fun onCreate() = true
    @Synchronized override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "append" || extras == null) return null
        val ctx = context ?: return null
        val uid = Binder.getCallingUid()
        val pkg = extras.getString("package") ?: return null
        if (pkg !in ctx.packageManager.getPackagesForUid(uid).orEmpty()) return null
        val process = extras.getString("process") ?: return null
        if (process.length > 240 || !(process == pkg || process.startsWith("$pkg:"))) return null
        val profile = runCatching { LocalStore(ctx).profile(pkg) }.getOrNull()
        if (DumpSessions.current?.let { it.pkg == pkg && it.uid == uid } != true && profile == null) return null
        if (extras.containsKey("revision") && extras.getLong("revision") != profile?.revision) return null
        val category = extras.getString("category")?.take(32) ?: return null
        val level = extras.getString("level")?.takeIf { it in listOf("INFO", "WARN", "ERROR") } ?: return null
        val ruleId = extras.getString("ruleId")
        val extension = extras.getString("extension")?.let { CustomExtension.fromWire(it) ?: return null }
        if (category == Contract.ALGORITHM_LOG_CATEGORY || category == Contract.EXTENSION_LOG_CATEGORY) {
            if (profile?.enabled != true || !profile.processAllowed(process) || ruleId != null) return null
            if (extension != null) {
                if (extension.logCategory != category || extension !in profile.activeExtensions) return null
                // Registration failures are diagnostics and stay visible when content records are off.
                if (!profile.extensionSettings.records.enabled && level == "INFO") return null
            } else if (category != Contract.ALGORITHM_LOG_CATEGORY ||
                !profile.activeExtensions.containsAll(CustomExtension.algorithmFamilies)) return null // v6 host
        } else if (extension != null) return null
        if (ruleId != null) {
            if (category != "Call" || profile?.enabled != true || !profile.processAllowed(process)) return null
            val rule = profile.rules.firstOrNull { it.id == ruleId && it.presetId == null } ?: return null
            if (!rule.enabled || !(rule.logArguments || rule.logResult)) return null
        }
        val second = SystemClock.elapsedRealtime() / 1000
        val old = rates[uid]
        val count = if (old?.first == second) old.second + 1 else 1
        if (rates.size >= 128 && uid !in rates) rates.remove(rates.keys.first())
        rates[uid] = second to count
        // An unlimited per-second setting only lifts the configured rate; the bounded log queue still applies.
        val limit = when {
            extension == null -> 40
            profile?.extensionSettings?.records?.unlimitedRate == true -> 400
            else -> 80
        }
        if (count > limit) return null
        LogStore.record(ctx, category, extras.getString("message").orEmpty(), level, pkg, process, ruleId, extension,
            if (extension != null) profile?.extensionSettings?.records else null)
        return Bundle.EMPTY
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
