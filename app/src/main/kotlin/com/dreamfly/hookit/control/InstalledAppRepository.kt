package com.dreamfly.hookit.control

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.core.PresetCatalog
import java.text.Collator

/** Publish the list and lookup index together, never a partially loaded list. */
data class InstalledApps(val entries: List<InstalledApp> = emptyList()) {
    val byPackage = entries.associateBy(InstalledApp::packageName)
}

class InstalledAppRepository(private val context: Context) {
    @Suppress("DEPRECATION")
    fun load(): InstalledApps {
        val pm = context.packageManager
        val packages = linkedMapOf<String, PackageInfo>()
        val candidates = linkedSetOf<String>()
        var enumerated = false
        val failures = mutableListOf<Exception>()
        fun <T> enumerate(query: () -> List<T>): List<T> = try {
            query().also { enumerated = true }
        } catch (error: Exception) {
            failures.add(error)
            emptyList()
        }
        fun isInstalled(app: ApplicationInfo) = app.packageName != Contract.MANAGER_PACKAGE &&
            app.packageName != "android" && app.flags and ApplicationInfo.FLAG_INSTALLED != 0

        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        enumerate { pm.getInstalledPackages(flags) }.forEach { info ->
            if (info.applicationInfo?.let(::isInstalled) == true) packages[info.packageName] = info
        }
        // OEMs may return different visible sets from these APIs. Query version metadata only
        // once for each missing package, after merging the fallback candidates.
        enumerate { pm.getInstalledApplications(flags) }.forEach { app ->
            if (isInstalled(app)) candidates.add(app.packageName)
        }
        val launcher = context.getSystemService(android.content.pm.LauncherApps::class.java)
        enumerate { requireNotNull(launcher).getActivityList(null, android.os.Process.myUserHandle()) }.forEach {
            candidates.add(it.applicationInfo.packageName)
        }
        enumerate { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0) }.forEach {
            candidates.add(it.activityInfo.packageName)
        }
        if (!enumerated) throw IllegalStateException("系统应用列表查询均失败，请重试", failures.firstOrNull()).also {
            failures.drop(1).forEach(it::addSuppressed)
        }
        PresetCatalog.entries.mapTo(candidates) { it.packageName }
        for (pkg in candidates) {
            if (pkg == Contract.MANAGER_PACKAGE || pkg == "android" || pkg in packages) continue
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: continue
            if (info.applicationInfo?.let(::isInstalled) == true) packages[pkg] = info
        }
        val apps = packages.values.mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            InstalledApp(info.packageName, runCatching { app.loadLabel(pm).toString() }.getOrDefault(info.packageName),
                info.versionName.orEmpty(), info.longVersionCode,
                app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
        }
        val collator = Collator.getInstance()
        return InstalledApps(apps.sortedWith(compareBy(collator, InstalledApp::label).thenBy(InstalledApp::packageName)))
    }
}
