package com.dreamfly.hookit.control

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Binder callers may inspect/control only their own pending adaptation, never an arbitrary package. */
internal object HostAdaptation {
    private val main = Handler(Looper.getMainLooper())

    fun call(context: Context, pkg: String?, extras: Bundle?): Bundle? {
        if (pkg == null || pkg !in context.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()) return null
        // Reject packages without a saved preset profile before initializing the coordinator.
        val profile = runCatching { LocalStore(context).profile(pkg) }.getOrNull() ?: return null
        if (!profile.enabled || !(profile.rules.any { it.enabled } || profile.activeExtensions.isNotEmpty())) return null
        val task = FutureTask {
            ManagerSession.get(context).hostAdaptation(pkg, extras?.getString("action"), extras?.getString("token"),
                extras?.getString("session")?.takeIf { it.length <= 64 } ?: "legacy")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) task.run() else main.post(task)
        return try { task.get(2, TimeUnit.SECONDS) }
        catch (_: Exception) { task.cancel(false); null }
    }
}
