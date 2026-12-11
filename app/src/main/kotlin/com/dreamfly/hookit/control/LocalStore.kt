package com.dreamfly.hookit.control

import android.content.Context
import android.content.SharedPreferences
import com.dreamfly.hookit.core.*

class LocalStore(context: Context) {
    companion object { private const val GLOBAL_STEALTH_KEY = "global-stealth" }
    val prefs by lazy { context.getSharedPreferences("hookit-control", Context.MODE_PRIVATE) }
    fun profiles(migrateRetired: Boolean = false): Map<String, AppProfile> {
        val stored = synchronized(prefs) { prefs.all }
        // Validate every record before writing migrations. A corrupt preset must never look like
        // a missing profile, otherwise manager startup overwrites its user settings with defaults.
        return decodeStoredProfiles(stored).mapValues { (pkg, decoded) ->
            // Commit once at manager startup so the cleaned profile gets a new revision and syncs.
            // Receipt readers only decode; a failed migration write must reach the manager as an error.
            if (migrateRetired && ProfileCodec.encode(decoded) != stored["profile:$pkg"])
                decoded.copy(revision = nextGeneration(decoded.revision)).also(::saveProfile)
            else decoded
        }
    }
    fun profile(packageName: String): AppProfile? = readStoredText(prefs, "profile:$packageName")?.let {
        decodeStoredProfile(packageName, it)
    }
    fun saveProfile(profile: AppProfile) {
        commitStoredText(prefs, "profile:${profile.packageName}", ProfileCodec.encode(profile))
    }
    fun globalStealth(): GlobalStealthSettings? = readStoredText(prefs, GLOBAL_STEALTH_KEY)?.let {
        try { GlobalStealthCodec.decode(it) }
        catch (error: Exception) { throw IllegalStateException("读取隐蔽性配置失败", error) }
    }
    fun saveGlobalStealth(settings: GlobalStealthSettings) {
        settings.validate()
        commitStoredText(prefs, GLOBAL_STEALTH_KEY, GlobalStealthCodec.encode(settings))
    }
    fun nextGeneration(after: Long): Long = synchronized(prefs) {
        val next = nextProfileRevision(System.currentTimeMillis(), prefs.getLong("lastGeneration", 0), after)
        check(prefs.edit().putLong("lastGeneration", next).commit())
        next
    }
}

internal fun nextProfileRevision(now: Long, last: Long, after: Long = 0L): Long =
    maxOf(now, Math.incrementExact(maxOf(last, after)))

internal fun decodeStoredProfiles(stored: Map<String, *>): Map<String, AppProfile> =
    stored.filterKeys { it.startsWith("profile:") }.map { (key, value) ->
        val pkg = key.removePrefix("profile:")
        pkg to decodeStoredProfile(pkg, value)
    }.toMap()

/** IPC readers and startup migration must enforce the same package-to-storage binding. */
internal fun decodeStoredProfile(packageName: String, value: Any?): AppProfile = try {
    ProfileCodec.decode(requireNotNull(value as? String) { "配置不是文本" }).also {
        require(it.packageName == packageName) { "配置包名与保存位置不一致" }
    }
} catch (error: Exception) {
    throw IllegalStateException("读取应用配置失败：$packageName", error)
}

/** Keep IPC readers from observing a speculative value before a failed commit has been rolled back. */
internal fun readStoredText(prefs: SharedPreferences, key: String): String? = synchronized(prefs) {
    prefs.getString(key, null)
}

/** commit(false) has already changed SharedPreferences' in-memory map; restore it before reporting failure. */
internal fun commitStoredText(prefs: SharedPreferences, key: String, value: String?) = synchronized(prefs) {
    val previous = prefs.getString(key, null)
    val failure = runCatching {
        val editor = prefs.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        check(editor.commit()) { "配置写入磁盘失败" }
    }.exceptionOrNull() ?: return@synchronized
    val restored = runCatching {
        val rollback = prefs.edit()
        if (previous == null) rollback.remove(key) else rollback.putString(key, previous)
        rollback.commit()
    }.getOrElse { failure.addSuppressed(it); false }
    throw IllegalStateException(if (restored) "配置保存失败，已恢复原配置" else "配置保存失败，无法确认原配置已恢复到磁盘", failure)
}
