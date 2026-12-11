package com.dreamfly.hookit

import android.animation.ValueAnimator
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import com.dreamfly.hookit.adapter.miuix.HookitTheme
import com.dreamfly.hookit.adapter.miuix.HStyle
import com.dreamfly.hookit.control.ManagerController
import com.dreamfly.hookit.control.ManagerSession
import com.dreamfly.hookit.control.ScanPhase
import com.dreamfly.hookit.control.LogExportModel
import com.dreamfly.hookit.control.PatchInspectionModel
import com.dreamfly.hookit.ui.HookitApp
import com.dreamfly.hookit.ui.rememberAccentPreference

class ManagementModel(app: Application) : AndroidViewModel(app) {
    val controller = ManagerSession.get(app)
}

class MainActivity : ComponentActivity() {
    private lateinit var controller: ManagerController
    private var lastVerifiedPackage: String? = null
    private var lastVerificationAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = ViewModelProvider(this)[ManagementModel::class.java].controller
        val logExporter = ViewModelProvider(this)[LogExportModel::class.java]
        val patchInspector = ViewModelProvider(this)[PatchInspectionModel::class.java]
        enableEdgeToEdge()
        // Android 12+ owns the cold-start surface. Exit at the first app frame, with no fake loading delay.
        splashScreen.setOnExitAnimationListener { splash ->
            if (controller.reduceMotion || !ValueAnimator.areAnimatorsEnabled()) splash.remove()
            else splash.animate().alpha(0f).setDuration(200).withEndAction { splash.remove() }.start()
        }
        setContent {
            val accents = rememberAccentPreference()
            HookitTheme(controller.appearance, accentRgb = accents.rgb) {
                val dark = HStyle.colors.dark
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
                    }
                }
                HookitApp(controller,
                    accents = accents,
                    logExporter = logExporter,
                    patchInspector = patchInspector,
                    onLaunchHost = ::launchHost,
                    onLicenses = { open(Intent(this, LicensesActivity::class.java)) },
                )
            }
        }
    }
    override fun onResume() {
        super.onResume()
        if (::controller.isInitialized) {
            controller.refreshRootStatus()
            controller.refreshAppsIfNeeded()
            // Fingerprint verification may hash a large APK. A resume can happen several
            // times while moving between this app and the host, so keep it out of the hot path
            // unless the selected package changed or the cached result is stale.
            val pkg = controller.selectedPackage
            val now = SystemClock.elapsedRealtime()
            if (pkg != null && (pkg != lastVerifiedPackage || now - lastVerificationAt >= 30_000L)) {
                lastVerifiedPackage = pkg
                lastVerificationAt = now
                controller.verify(pkg)
            }
        }
    }
    private fun launchHost(packageName: String) {
        // A warm host has no module: LSPosed only injects at process creation. Force a cold start
        // when the user opens the target from the WAITING_HOST sheet.
        if (controller.adaptation?.packageName == packageName && controller.adaptation?.phase == ScanPhase.WAITING_HOST) {
            controller.restartHostForDump(packageName) { startHost(packageName) }
            return
        }
        startHost(packageName)
    }
    private fun startHost(packageName: String) {
        val error = try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) "找不到可打开的目标应用入口，可以尝试从桌面打开。"
            else {
                startActivity(intent)
                null
            }
        } catch (_: ActivityNotFoundException) {
            "目标应用的启动入口已失效，可以尝试从桌面打开。"
        } catch (_: SecurityException) {
            "Android 限制了从 Hookit 打开目标应用，请尝试从桌面打开。"
        } catch (_: Exception) {
            "无法打开目标应用，可以尝试从桌面打开。"
        }
        controller.onHostLaunchResult(packageName, error)
    }
    private fun open(intent: Intent) { try { startActivity(intent) } catch (_: Exception) { controller.showNotice("无法打开此页面，请检查应用是否安装") } }
}
