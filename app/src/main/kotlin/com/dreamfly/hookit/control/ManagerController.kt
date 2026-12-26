package com.dreamfly.hookit.control

import android.app.UiModeManager
import android.content.*
import android.os.*
import androidx.compose.runtime.*
import com.dreamfly.hookit.adapter.lsposed.*
import com.dreamfly.hookit.adapter.miuix.Appearance
import com.dreamfly.hookit.core.*
import com.dreamfly.hookit.platform.HostFingerprint
import com.dreamfly.hookit.platform.DumpProtocol
import com.dreamfly.hookit.platform.RootAccess
import com.dreamfly.hookit.platform.RootStatus
import com.dreamfly.hookit.platform.RootState
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference

/** 宿主可能错过一次远程配置写入，等待期间按这个间隔重复发布同一个 Dump 请求。 */
private const val DUMP_REPUBLISH_MS = 10_000L

class ManagerController(private val context: Context) : AutoCloseable {
    private val store = LocalStore(context)
    private val hostPromptPreferences by lazy { HostPromptPreferences(store.prefs) }
    private val installedApps = InstalledAppRepository(context)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    // APK fingerprint collection can read gigabytes. Keep it off the serialized config and
    // framework-sync queue so a cold verification cannot delay saves or remote updates.
    private val fingerprintWorker = Executors.newSingleThreadExecutor()
    private val appWorker = Executors.newSingleThreadExecutor()
    private val receiptWorker = Executors.newSingleThreadExecutor()
    private val rootWorker = Executors.newSingleThreadExecutor()
    // Some document providers ignore cancellation during create/delete. A second bounded slot
    // permits a retry, while a synchronous queue rejects instead of piling up timed-out exports.
    private val exportWorker = java.util.concurrent.ThreadPoolExecutor(0, 2, 30,
        java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue())
    private var exportTask: Future<*>? = null
    private var dumpRepublishCount = 0
    private val exportCanceller = Executors.newFixedThreadPool(2)
    private var exportControl: ExportControl? = null
    private val pendingDumpSession = AtomicReference<DumpSessions.Session?>()
    private var appsLoadedAt = 0L
    private var refreshing = false
    private var refreshPending = false
    private var reloadPending = false
    private var configurationFailed = false
    private var generation = System.currentTimeMillis()
    var initializing by mutableStateOf(true); private set
    var appsLoaded by mutableStateOf(false); private set
    var appsError by mutableStateOf<String?>(null); private set
    @Volatile private var closed = false
    var profiles by mutableStateOf(PresetCatalog.entries.mapNotNull { e -> PresetCatalog.defaults(e.packageName)?.let { e.packageName to it } }.toMap()); private set
    private var profileWrites = ProfileWrites(emptyMap())
    private var savingProfiles by mutableStateOf<Set<String>>(emptySet())
    private var applications by mutableStateOf(InstalledApps())
    val apps get() = applications.entries
    var selectedPackage by mutableStateOf<String?>(null); private set
    val profile get() = profiles[selectedPackage]
    var loadingApps by mutableStateOf(false); private set
    var status by mutableStateOf(FrameworkAccess.status()); private set
    var notice by mutableStateOf(""); private set
    var syncStates by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var receipts by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var runtimeStates by mutableStateOf<Map<String, Set<String>>>(emptyMap()); private set
    var syncedRevisions by mutableStateOf<Map<String, Long>>(emptyMap()); private set
    var scanErrors by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var stalePackages by mutableStateOf<Set<String>>(emptySet()); private set
    var scanningPackage by mutableStateOf<String?>(null); private set
    private var queuedScans by mutableStateOf<Map<String, Boolean>>(emptyMap())
    val queuedPackages get() = queuedScans.keys
    var adaptation by mutableStateOf<AdaptationState?>(null); private set
    var batchTotal by mutableIntStateOf(0); private set
    var batchCompleted by mutableIntStateOf(0); private set
    var batchResults by mutableStateOf<List<String>>(emptyList()); private set
    private var batchPending = emptyList<String>()
    private var batchActive = false
    private var batchFailures = 0
    val canAdaptAllPresets get() = appsLoaded && !busy && savingProfiles.isEmpty() &&
        (adaptation == null || adaptation?.let { it.hostWindow && !it.running } == true) && AdaptationPolicy.canAdaptAll(
        PresetCatalog.entries.mapNotNull { profiles[it.packageName]?.takeIf { p -> !p.forcePresets && isInstalled(p.packageName) } })
    private val promptedChanges = HostPromptTracker()
    var suppressedHostPrompts by mutableStateOf<Set<String>>(emptySet()); private set
    private var savingHostPrompts by mutableStateOf<Set<String>>(emptySet())
    private var dumpToken: String? = null
    private var expectedScanFingerprint: Fingerprint? = null
    /** Global edits remain available while an unrelated app is being adapted. */
    val busy get() = initializing || configurationFailed
    var appearance by mutableStateOf(Appearance.SYSTEM); private set
    var rootStatus by mutableStateOf(RootStatus(RootState.UNAVAILABLE, "正在检测 ROOT")); private set
    var requestingRoot by mutableStateOf(false); private set
    var checkingRoot by mutableStateOf(false); private set
    private var rootCheckedAt: Long? = null
    var exportDump by mutableStateOf(true); private set
    var dumpExportTree by mutableStateOf<String?>(null); private set
    var changingDumpExportDirectory by mutableStateOf(false); private set
    private var defaultDumpExportLocation by mutableStateOf("应用 dex-dump")
    val dumpExportLocation get() = dumpExportTree ?: defaultDumpExportLocation
    var reduceMotion by mutableStateOf(false); private set
    var liquidGlass by mutableStateOf(true); private set
    var floatingBar by mutableStateOf(true); private set
    var predictiveBack by mutableStateOf(true); private set
    var globalStealth by mutableStateOf(GlobalStealthSettings()); private set
    var savingGlobalStealth by mutableStateOf(false); private set
    val canEditGlobalStealth get() = !closed && !busy && !savingGlobalStealth
    private var frameworkSubscription: AutoCloseable? = null
    private val syncing = mutableSetOf<String>()
    private val packagesChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.data?.schemeSpecificPart?.let { pkg ->
                if (pkg in profiles) {
                    if (intent.action == Intent.ACTION_PACKAGE_REMOVED) {
                        if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                            stalePackages = stalePackages + pkg
                            if (scanningPackage == pkg) failScan(pkg, "目标应用已卸载", epoch)
                        }
                    } else {
                        promptedChanges.remove(pkg)
                        if (scanningPackage == pkg) failScan(pkg, "适配期间宿主已变化，请重新开始", epoch)
                        markStale(pkg)
                    }
                }
            }
            refresh(true)
        }
    }
    private var connection: ServiceConnection? = null
    private var timeout: Runnable? = null
    private var dumpRepublish: Runnable? = null
    @Volatile private var epoch = 0
    private val verifying = mutableSetOf<String>()
    private val preferenceRefresh = Runnable { refresh() }
    private val receiptExpiry = Runnable { refresh() }
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("receipt-time:") || key.startsWith("synced:")) {
            // Coalesce a burst at its first deadline, even if reports keep arriving.
            if (!main.hasCallbacks(preferenceRefresh)) main.postDelayed(preferenceRefresh, 100)
        }
    }

    init {
        LogStore.record(context, "Manager", "Hookit 管理端启动")
        frameworkSubscription = FrameworkAccess.observe { next -> ui {
            val reconnected = !status.canSync && next.canSync
            status = next
            if (reconnected && !busy) {
                syncPending()
                val policy = globalStealth
                worker.execute { runCatching { FrameworkAccess.syncGlobalStealth(policy) } }
            }
        } }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(packagesChanged, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") context.registerReceiver(packagesChanged, filter)
        worker.execute {
            val theme = runCatching { store.prefs.all }.getOrDefault(emptyMap())
            if (closed) return@execute
            store.prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
            if (closed) { store.prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener); return@execute }
            val exportDirectory = DexExport.defaultDirectory(context).absolutePath
            val savedAppearance = runCatching { Appearance.valueOf(theme["appearance"] as? String ?: "SYSTEM") }.getOrDefault(Appearance.SYSTEM)
            applyNightMode(savedAppearance)
            ui {
                defaultDumpExportLocation = exportDirectory
                appearance = savedAppearance
                exportDump = theme["exportDump"] as? Boolean ?: true
                dumpExportTree = (theme["dumpExportTree"] as? String)?.takeIf { it.isNotBlank() }
                reduceMotion = theme["reduceMotion"] as? Boolean ?: false
                liquidGlass = theme["liquidGlass"] as? Boolean ?: true
                floatingBar = theme["floatingBar"] as? Boolean ?: true
                predictiveBack = theme["predictiveBack"] as? Boolean ?: true
                suppressedHostPrompts = HostPromptPreferences.decode(theme)
            }
            val result = runCatching {
                val saved = store.profiles(migrateRetired = true).toMutableMap()
                // Migrate the old per-app stealth switches to the global policy once.
                val migratedFeatures = saved.values.flatMap { it.stealth.features }.toSet()
                val migratedPackages = saved.values.filter { it.stealth.features.isNotEmpty() }.map { it.packageName }.toSet()
                val currentGlobal = store.globalStealth() ?: GlobalStealthSettings()
                val migratedGlobal = currentGlobal.copy(
                    features = currentGlobal.features + migratedFeatures,
                    hiddenPackages = currentGlobal.hiddenPackages - HardeningMarks.hiddenByDefault.toSet(),
                    // In all-app mode the list holds exclusions, so migrated packages must not be
                    // added to it; they are already covered by the default reach.
                    blacklist = if (currentGlobal.allApps) currentGlobal.blacklist
                    else currentGlobal.blacklist + migratedPackages)
                if (migratedGlobal != currentGlobal) store.saveGlobalStealth(migratedGlobal)
                saved.keys.toList().forEach { pkg ->
                    val profile = saved[pkg] ?: return@forEach
                    if (profile.stealth.features.isNotEmpty()) {
                        val cleared = profile.copy(revision = store.nextGeneration(profile.revision), stealth = AppStealth())
                        saved[pkg] = cleared.also(store::saveProfile)
                    }
                }
                PresetCatalog.entries.forEach { preset ->
                    val old = saved[preset.packageName]
                    val next = (old?.let(PresetCatalog::merge) ?: PresetCatalog.defaults(preset.packageName) ?: return@forEach)
                        .let(AdaptationPolicy::forced)
                    if (next != old) {
                        saved[preset.packageName] = next.copy(revision = store.nextGeneration(old?.revision ?: 0L))
                            .also(store::saveProfile)
                    }
                }
                store.prefs.edit().putInt("presetRevision", PresetCatalog.REVISION).apply()
                saved.toMap() to migratedGlobal
            }
            // Publish only a successfully decoded/migrated policy. Treating a damaged policy as
            // absent would replace the user's saved app selection.
            result.onSuccess { (_, policy) ->
                runCatching { if (FrameworkAccess.status().canSync) FrameworkAccess.syncGlobalStealth(policy) }
                    .onFailure { LogStore.record(context, "Manager", "隐蔽性配置同步失败：${it.message}", "ERROR") }
            }
            ui {
                initializing = false
                result.onSuccess { (savedProfiles, policy) ->
                    profiles = savedProfiles; profileWrites = ProfileWrites(savedProfiles); globalStealth = policy
                }
                    .onFailure {
                        configurationFailed = true
                        LogStore.record(context, "Manager", "${it.message ?: "读取配置失败"}：${it.cause?.javaClass?.simpleName.orEmpty()}", "ERROR")
                        showNotice("${it.message ?: "读取配置失败"}，已保留原配置，请恢复配置后重启重试")
                    }
                generation = maxOf(generation, profiles.values.maxOfOrNull { it.revision } ?: 0)
                syncedRevisions = profiles.mapValues { (pkg, _) -> theme["synced:$pkg"] as? Long ?: 0 }
                verifyInstalledProfiles()
                if (status.canSync) syncPending()
                refresh()
            }
        }
        refresh(true)
    }
    private fun syncPending() = profiles.values.filter {
        !busy && syncedRevisions[it.packageName] != it.revision
    }.forEach(::sync)
    private fun ui(block: () -> Unit) { main.post { if (!closed) block() } }
    fun app(pkg: String): InstalledApp? = applications.byPackage[pkg]
    fun isInstalled(pkg: String): Boolean = pkg in applications.byPackage
    fun canEdit(pkg: String) = !closed && !busy && pkg !in savingProfiles && !(batchActive && pkg in batchPending) &&
        scanningPackage != pkg && !(adaptation?.packageName == pkg && adaptation?.running == true)
    fun select(pkg: String) {
        selectedPackage = pkg
        if (!busy && pkg !in profiles && app(pkg) != null) persist(AppProfile(pkg), synchronize = false)
        verify(pkg)
    }
    fun showNotice(text: String) { notice = text }
    fun dismissNotice() { notice = "" }
    fun refreshFrameworkStatus() { FrameworkAccess.refresh() }

    fun hostAdaptationPromptsEnabled(pkg: String) = pkg !in suppressedHostPrompts
    fun canEditHostAdaptationPrompts(pkg: String) = !closed && !busy && pkg !in savingHostPrompts
    /** An explicit preference reset; it does not re-enable stale rules or skip verification. */
    fun setHostAdaptationPrompts(pkg: String, enabled: Boolean, onSaved: ((Boolean) -> Unit)? = null) {
        if (!canEditHostAdaptationPrompts(pkg)) { onSaved?.invoke(false); return }
        savingHostPrompts = savingHostPrompts + pkg
        worker.execute {
            val result = runCatching { hostPromptPreferences.setSuppressed(pkg, !enabled) }
            ui {
                savingHostPrompts = savingHostPrompts - pkg
                result.onSuccess {
                    suppressedHostPrompts = if (enabled) suppressedHostPrompts - pkg else suppressedHostPrompts + pkg
                    if (enabled) promptedChanges.remove(pkg)
                    else {
                        if (queuedScans[pkg] == true) queuedScans = queuedScans - pkg
                        adaptation?.takeIf { it.packageName == pkg && it.hostWindow && !it.running }?.let {
                            adaptation = null
                            scanNext()
                        }
                    }
                }.onFailure {
                    adaptation?.takeIf { it.packageName == pkg && it.hostWindow && !it.running }?.let { state ->
                        adaptation = state.copy(detail = "提醒设置保存失败，请重试。\n\n${state.detail}")
                    }
                    showNotice(it.message ?: "提醒设置保存失败")
                }
                onSaved?.invoke(result.isSuccess)
            }
        }
    }

    fun globalStealthEnabled(feature: StealthFeature) = globalStealth.features.contains(feature)
    fun globalStealthApplies(pkg: String) = globalStealth.appliesTo(pkg)
    fun toggleGlobalStealth(feature: StealthFeature, enabled: Boolean) {
        if (!canEditGlobalStealth) return
        saveGlobalStealth(globalStealth.toggle(feature, enabled))
    }
    fun toggleStealthPackage(pkg: String, enabled: Boolean) {
        if (!canEditGlobalStealth || pkg == Contract.MANAGER_PACKAGE || pkg == "android") return
        saveGlobalStealth(globalStealth.togglePackage(pkg, enabled))
    }
    /** Switches between "every scoped app" (list = exclusions) and "only the list". */
    /** Returns an error message, or null once the extra hidden packages are saved. */
    fun saveHiddenPackages(packages: List<String>): String? {
        if (!canEditGlobalStealth) return "当前无法编辑隐蔽性配置"
        return runCatching {
            val next = GlobalStealthSettings.extraHiddenPackages(packages)
            saveGlobalStealth(globalStealth.copy(hiddenPackages = next))
            null
        }.getOrElse { it.message ?: "保存失败" }
    }

    fun toggleGlobalStealthScope(allApps: Boolean) {
        if (!canEditGlobalStealth) return
        saveGlobalStealth(globalStealth.copy(allApps = allApps))
    }
    private fun saveGlobalStealth(next: GlobalStealthSettings) {
        val validation = runCatching { next.validate() }
        if (validation.isFailure) {
            showNotice(validation.exceptionOrNull()?.message ?: "隐蔽性设置无效")
            return
        }
        savingGlobalStealth = true
        // commit() and its rollback can both block on disk. Keep the visible policy at its
        // durable value and serialize edits until the single writer confirms the new value.
        worker.execute {
            val result = runCatching { store.saveGlobalStealth(next) }
            ui {
                savingGlobalStealth = false
                result.onSuccess {
                    globalStealth = next
                    val framework = status
                    worker.execute {
                        val sync = runCatching {
                            check(framework.canSync) { "框架未连接，配置已保存在本机" }
                            FrameworkAccess.syncGlobalStealth(next)
                        }
                        if (sync.isFailure) {
                            val error = sync.exceptionOrNull()
                            ui { showNotice("隐蔽性设置已保存在本机，但框架同步失败：${error?.message ?: "请检查框架连接"}") }
                        } else {
                            // In all-app mode the list contains exclusions, not scope requests.
                            val wanted = if (next.allApps) PresetCatalog.entries.map { it.packageName } else next.blacklist
                            val missing = wanted.filterNot { it in framework.scope }
                            if (missing.isEmpty()) {
                                ui { showNotice("隐蔽性设置已保存，重启目标应用后生效") }
                            } else {
                                FrameworkAccess.requestScope(missing) { approved, error ->
                                    FrameworkAccess.refresh()
                                    ui {
                                        when {
                                            error != null -> showNotice("设置已保存并同步，但作用域申请失败：$error")
                                            approved == null -> showNotice("设置已保存并同步，但没有获得目标应用作用域")
                                            approved.size < missing.size -> {
                                                val denied = missing.size - approved.size
                                                showNotice("设置已保存，但 $denied 个应用未获作用域授权，隐蔽性不会在这些应用生效")
                                            }
                                            else -> showNotice("隐蔽性设置已保存，重启目标应用后生效")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.onFailure { showNotice(it.message ?: "隐蔽性设置保存失败") }
            }
        }
    }

    fun refreshAppsIfNeeded() {
        val reload = !loadingApps && (!appsLoaded || android.os.SystemClock.elapsedRealtime() - appsLoadedAt >= 30_000)
        refresh(reload)
    }
    fun requestRoot() {
        if (closed || requestingRoot || checkingRoot) return
        requestingRoot = true
        rootWorker.execute {
            val result = runCatching { RootAccess.request() }.getOrElse { RootStatus(RootState.ERROR, it.message ?: "ROOT 授权失败") }
            ui { rootStatus = result; rootCheckedAt = SystemClock.elapsedRealtime(); requestingRoot = false; showNotice(result.detail) }
        }
    }
    fun refreshRootStatus() {
        if (closed || requestingRoot || checkingRoot || scanningPackage != null) return
        val now = SystemClock.elapsedRealtime()
        if (rootCheckedAt?.let { now - it < 30_000 } == true) return
        checkingRoot = true
        rootWorker.execute {
            val result = RootAccess.detect()
            ui { rootStatus = result; rootCheckedAt = SystemClock.elapsedRealtime(); checkingRoot = false }
        }
    }
    fun setDumpExport(enabled: Boolean) {
        exportDump = enabled
        worker.execute { store.prefs.edit().putBoolean("exportDump", enabled).apply() }
    }
    fun setDumpExportTree(uri: android.net.Uri?) {
        if (closed || changingDumpExportDirectory || scanningPackage != null) return
        changingDumpExportDirectory = true
        val old = dumpExportTree
        worker.execute {
            val resolver = context.contentResolver
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            var acquiredFlags = 0
            val result = runCatching {
                if (uri != null) {
                    val held = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
                    val heldFlags = (if (held?.isReadPermission == true) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                        (if (held?.isWritePermission == true) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                    resolver.takePersistableUriPermission(uri, flags)
                    acquiredFlags = flags and heldFlags.inv()
                }
                // Do not release the old grant until the new directory is durably saved.
                commitStoredText(store.prefs, "dumpExportTree", uri?.toString())
                if (old != null && old != uri?.toString()) runCatching {
                    resolver.releasePersistableUriPermission(android.net.Uri.parse(old), flags)
                }.onFailure { LogStore.record(context, "Export", "旧目录授权释放失败：${it.javaClass.simpleName}", "WARN") }
            }.onFailure { failure ->
                if (uri != null && acquiredFlags != 0) runCatching {
                    resolver.releasePersistableUriPermission(uri, acquiredFlags)
                }.onFailure(failure::addSuppressed)
            }
            ui {
                changingDumpExportDirectory = false
                result.onSuccess { dumpExportTree = uri?.toString(); showNotice("Dex 导出目录已保存") }
                    .onFailure { showNotice(it.message ?: "目录未获得读写授权，请重新选择") }
            }
        }
    }

    fun refresh(reloadApps: Boolean = false) {
        if (closed) return
        if (reloadApps) {
            if (loadingApps) reloadPending = true
            else { loadingApps = true; loadApps() }
        }
        if (refreshing) { refreshPending = true; return }
        refreshing = true
        val snapshot = profiles
        receiptWorker.execute {
            try {
                val all = store.prefs.all
                val now = System.currentTimeMillis()
                var nextExpiry = Long.MAX_VALUE
                val receiptsByPackage = all.keys.asSequence()
                    .filter { it.startsWith("receipt:") }
                    .map { it.removePrefix("receipt:") }
                    .filter { ':' in it }
                    .groupBy { it.substringBefore(':') }
                val observedStates = mutableMapOf<String, Set<String>>()
                val observations = snapshot.mapValues { (pkg, profile) ->
                    val fresh = receiptsByPackage[pkg].orEmpty().filter { suffix ->
                        val time = all["receipt-time:$suffix"] as? Long ?: 0
                        val valid = all["receipt-revision:$suffix"] == profile.revision && now - time in 0..59999
                        if (valid) nextExpiry = minOf(nextExpiry, time + 60000)
                        valid
                    }
                    observedStates[pkg] = fresh.mapNotNull { all["receipt-state:$it"] as? String }.toSet()
                    fresh.mapNotNull { all["receipt:$it"] as? String }.joinToString("\n")
                }
                ui {
                    refreshing = false
                    val current = snapshot.filter { (pkg, p) -> profiles[pkg]?.revision == p.revision }.keys
                    receipts = observations.filterKeys { it in current }
                    runtimeStates = observedStates.filterKeys { it in current }
                    syncedRevisions = profiles.mapValues { (pkg, _) -> all["synced:$pkg"] as? Long ?: 0 }
                    main.removeCallbacks(receiptExpiry)
                    if (refreshPending) { refreshPending = false; refresh() }
                    else if (nextExpiry != Long.MAX_VALUE) {
                        main.postDelayed(receiptExpiry, (nextExpiry - System.currentTimeMillis()).coerceAtLeast(1))
                    }
                }
            } catch (e: Exception) {
                LogStore.record(context, "Manager", "状态刷新失败：${e.javaClass.simpleName}", "ERROR")
                ui {
                    refreshing = false
                    if (refreshPending) { refreshPending = false; refresh() }
                }
            }
        }
    }
    private fun loadApps(): Unit = appWorker.execute {
        try {
            val snapshot = installedApps.load()
            ui {
                applications = snapshot
                appsLoadedAt = android.os.SystemClock.elapsedRealtime()
                appsLoaded = true; loadingApps = false; appsError = null
                verifyInstalledProfiles()
                if (reloadPending) { reloadPending = false; loadingApps = true; loadApps() }
            }
        } catch (e: Exception) {
            LogStore.record(context, "Manager", "读取应用列表失败：${e.javaClass.simpleName}", "ERROR")
            ui {
                val message = "无法读取应用列表，请重试"
                loadingApps = false; appsError = message; showNotice(message)
                if (reloadPending) { reloadPending = false; loadingApps = true; loadApps() }
            }
        }
    }

    private fun verifyInstalledProfiles() {
        if (busy || !appsLoaded) return
        for (profile in profiles.values) {
            val fingerprint = profile.fingerprint ?: continue
            val pkg = profile.packageName
            if (applications.byPackage[pkg]?.versionCode != fingerprint.versionCode) markStale(pkg)
            else verify(pkg)
        }
    }

    /**
     * Optimistic update: the new profile is visible at once and the write runs on [worker].
     * Returns false only when validation fails. A later write failure rolls the profile back and shows a notice.
     * [onSaved] reports the durable result; [onCurrentSaved] runs only if a successful write is still current.
     */
    private fun persist(next: AppProfile, synchronize: Boolean = true, onSaved: ((Boolean) -> Unit)? = null,
        onCurrentSaved: ((AppProfile) -> Unit)? = null): Boolean = try {
        check(!closed && !busy) { "配置尚不可编辑，请完成初始化后重试" }
        check(next.packageName !in savingProfiles) { "配置正在保存，请稍后重试" }
        val saved = AdaptationPolicy.forced(next).copy(revision = nextProfileRevision(System.currentTimeMillis(), generation))
        generation = saved.revision
        saved.validate()
        profiles = profiles + (saved.packageName to saved)
        receipts = receipts - saved.packageName; runtimeStates = runtimeStates - saved.packageName
        worker.execute {
            val result = runCatching { store.saveProfile(saved) }
            ui {
                savingProfiles = savingProfiles - saved.packageName
                val currentWrite = profiles[saved.packageName]?.revision == saved.revision
                profiles = profileWrites.complete(profiles, saved, result.isSuccess)
                if (result.isFailure && currentWrite) {
                    if (adaptation?.packageName == saved.packageName && adaptation?.phase == ScanPhase.COMPLETE) {
                        adaptation = adaptation?.copy(phase = ScanPhase.FAILED, detail = "适配结果保存失败，请重试")
                        stalePackages = stalePackages + saved.packageName
                    }
                    showNotice("设置保存失败，请重试")
                } else if (result.isSuccess && synchronize && profiles[saved.packageName]?.revision == saved.revision) sync(saved)
                if (result.isSuccess && profiles[saved.packageName]?.revision == saved.revision) onCurrentSaved?.invoke(saved)
                onSaved?.invoke(result.isSuccess)
            }
        }
        // Serialize edits for this package until its durable result and dependent actions are known.
        savingProfiles = savingProfiles + saved.packageName
        true
    } catch (e: Exception) { showNotice(e.message ?: "设置保存失败"); false }

    fun toggleRule(id: String, enabled: Boolean) {
        val p = profile ?: return
        if (!canEdit(p.packageName)) return
        persist(p.copy(rules = p.rules.map { if (it.id == id) it.copy(enabled = enabled) else it }), onCurrentSaved = { saved ->
            if (enabled) ensureProfileReady(saved)
            showNotice("已保存，重新启动目标应用后生效")
        })
    }
    fun togglePresetOption(id: String, enabled: Boolean) {
        val p = profile ?: return
        if (!canEdit(p.packageName)) return
        persist(PresetOptions.toggle(p, id, enabled), onCurrentSaved = { saved ->
            if (enabled) ensureProfileReady(saved)
            showNotice("设置已保存，重新启动目标应用后生效")
        })
    }
    fun setRuleValue(id: String, value: String): Boolean = setRuleValue(id, value) { }
    fun setRuleValue(id: String, value: String, onSaved: (Boolean) -> Unit): Boolean {
        val p = profile ?: return false
        if (!canEdit(p.packageName) || !PresetCatalog.customizable(id)) return false
        return persist(p.copy(rules = p.rules.map { if (it.id == id) it.copy(value = value) else it }),
            onSaved = onSaved, onCurrentSaved = { showNotice("参数已保存，重新启动输入法后生效") })
    }
    fun toggleApp(pkg: String, enabled: Boolean) {
        if (!canEdit(pkg)) return
        profiles[pkg]?.let {
            persist(it.copy(enabled = enabled), onCurrentSaved = { saved ->
                if (enabled && saved.hasConfiguredFeatures) ensureProfileReady(saved)
                showNotice("设置已保存，重新启动目标应用后生效")
            })
        }
    }
    fun sync(p: AppProfile) = sync(p, null)
    private fun sync(p: AppProfile, onFinished: ((Boolean) -> Unit)?) {
        if (closed || !status.canSync || !syncing.add("${p.packageName}:${p.revision}")) {
            onFinished?.invoke(false)
            return
        }
        syncStates = syncStates + (p.packageName to "正在同步")
        val fingerprint = p.fingerprint.takeUnless { p.forcePresets }
        if (fingerprint == null) {
            publishProfile(p, null, onFinished)
        } else {
            fingerprintWorker.execute {
                val verified = runCatching { HostFingerprint.matchesForRuntime(context, fingerprint) }
                if (!closed) publishProfile(p, verified, onFinished)
            }
        }
    }

    /** Hashing APK sources must not occupy the serialized profile-write and framework queue. */
    private fun publishProfile(p: AppProfile, verifiedFingerprint: Result<Boolean>?,
        onFinished: ((Boolean) -> Unit)?) {
        worker.execute {
            var changed = false
            val result = runCatching {
                check(store.profile(p.packageName)?.revision == p.revision) { "已有更新的设置" }
                if (verifiedFingerprint != null) {
                    changed = !ProfilePublicationPolicy.fingerprintMatches(p) { verifiedFingerprint.getOrThrow() }
                    check(!changed) { "应用发生变化，正在等待适配" }
                }
                check(store.profile(p.packageName)?.revision == p.revision) { "已有更新的设置" }
                FrameworkAccess.sync(p)
                store.prefs.edit().putLong("synced:${p.packageName}", p.revision).apply()
            }
            ui {
                syncing.remove("${p.packageName}:${p.revision}")
                if (profiles[p.packageName]?.revision == p.revision) {
                    if (result.isSuccess) syncedRevisions = syncedRevisions + (p.packageName to p.revision)
                    syncStates = syncStates + (p.packageName to result.fold({
                        if (!p.forcePresets && p.fingerprint == null) "已同步 · 规则已暂停，等待适配"
                        else "已同步 · 重启目标应用生效"
                    }, { "待同步 · ${it.message}" }))
                    if (changed) markStale(p.packageName)
                }
                onFinished?.invoke(result.isSuccess)
            }
        }
    }
    fun retrySync() {
        val p = profile ?: return
        if (p.enabledExtensions.isNotEmpty() && p.rules.isEmpty() && (p.fingerprint == null || p.packageName in stalePackages)) {
            refreshDirectCustomFingerprint(p.packageName, p.revision)
        } else sync(p)
    }
    fun setForcePresets(enabled: Boolean) {
        val p = profile ?: return
        if (!canEdit(p.packageName) || PresetCatalog.find(p.packageName) == null) return
        val next = p.copy(forcePresets = enabled, fingerprint = if (enabled) p.fingerprint else null,
            rules = p.rules.map { if (!enabled && it.presetId != null) it.copy(descriptor = null) else it })
        persist(next, synchronize = enabled, onCurrentSaved = { saved ->
            if (enabled) {
                stalePackages = stalePackages - p.packageName
                scanErrors = scanErrors - p.packageName
                queuedScans = queuedScans - p.packageName
                promptedChanges.remove(p.packageName)
                if (adaptation?.packageName == p.packageName) adaptation = null
                showNotice("已设置强制启用，部分功能可能无法正常使用")
                return@persist
            }
            // Publish the missing-fingerprint snapshot first: the host removes the previous
            // forced hooks and enters STALE. Failed/disconnected publications remain retryable.
            sync(saved) {
                if (profiles[p.packageName]?.revision != saved.revision) return@sync
                scan(p.packageName, "已关闭强制启用，重新适配")
                val current = adaptation
                if (current != null && current.packageName == p.packageName && !current.running) beginAdaptation()
            }
        })
    }
    fun adaptAllPresets() {
        if (!canAdaptAllPresets) return
        adaptation?.takeIf { it.hostWindow && !it.running }?.let { adaptation = null }
        batchPending = PresetCatalog.entries.map { it.packageName }
            .filter { isInstalled(it) && profiles[it]?.forcePresets != true }
        batchTotal = batchPending.size; batchCompleted = 0; batchResults = emptyList(); batchFailures = 0; batchActive = true
        startNextBatch()
    }
    private fun startNextBatch() {
        val pkg = batchPending.firstOrNull() ?: return
        batchPending = batchPending.drop(1)
        adaptation = AdaptationState(pkg, "一键适配 ${batchCompleted + 1} / $batchTotal",
            mode = if (PresetCatalog.requiresRuntimeDex(pkg, app(pkg)?.versionCode)) ScanMode.DUMP else ScanMode.APK)
        if (isInstalled(pkg)) beginAdaptation() else finishAdaptation(false, "目标应用已卸载")
    }
    private fun finishAdaptation(success: Boolean, detail: String) {
        LogStore.record(context, "Adaptation", detail, if (success) "INFO" else "ERROR", adaptation?.packageName ?: context.packageName)
        adaptation = adaptation?.copy(phase = if (success) ScanPhase.COMPLETE else ScanPhase.FAILED, detail = detail)
        if (!batchActive) return
        val pkg = adaptation?.packageName.orEmpty()
        batchCompleted++
        if (!success) batchFailures++
        batchResults = batchResults + "${PresetCatalog.find(pkg)?.title ?: pkg}：$detail"
        if (batchPending.isNotEmpty()) main.post { if (!closed && batchActive) startNextBatch() }
        else {
            batchActive = false
            adaptation = adaptation?.copy(reason = "一键适配完成 $batchCompleted / $batchTotal",
                phase = if (batchFailures == 0) ScanPhase.COMPLETE else ScanPhase.FAILED,
                detail = batchResults.joinToString("\n"))
        }
    }
    fun verify(pkg: String) {
        val p = profiles[pkg] ?: return
        if (p.forcePresets || p.fingerprint == null || busy || !verifying.add(pkg)) return
        fingerprintWorker.execute {
            val valid = runCatching { HostFingerprint.matchesForRuntime(context, requireNotNull(p.fingerprint)) }.getOrDefault(false)
            ui {
                verifying.remove(pkg)
                if (profiles[pkg]?.revision == p.revision) {
                    if (valid) stalePackages = stalePackages - pkg else markStale(pkg)
                }
            }
        }
    }
    private fun isCustomOnlyProfile(profile: AppProfile): Boolean =
        profile.hasConfiguredFeatures && profile.rules.all { it.presetId == null }

    private fun incompleteCustomRules(profile: AppProfile): List<AppRule> = profile.rules.filter {
        it.enabled && it.presetId == null && AdaptationPolicy.configuredDescriptor(it) == null
    }

    private fun needsAdaptation(profile: AppProfile): Boolean =
        !profile.forcePresets && (profile.rules.any {
            it.enabled && it.presetId != null && it.descriptor == null && it.action != HookAction.PRESET_AUX
        } ||
            profile.fingerprint == null ||
            (profile.packageName in stalePackages && !isCustomOnlyProfile(profile)))

    /** Custom rules use the user-provided signature; only the host fingerprint is refreshed. */
    private fun ensureProfileReady(profile: AppProfile) {
        if (!needsAdaptation(profile)) return
        if (isCustomOnlyProfile(profile)) refreshDirectCustomFingerprint(profile.packageName, profile.revision)
        else scan(profile.packageName, hostWindow = true)
    }

    private fun refreshDirectCustomFingerprint(pkg: String, expectedRevision: Long) {
        fingerprintWorker.execute {
            val result = runCatching { HostFingerprint.collect(context, pkg) }
            ui {
                val current = profiles[pkg] ?: return@ui
                if (current.revision != expectedRevision || !isCustomOnlyProfile(current)) return@ui
                val incomplete = incompleteCustomRules(current)
                if (incomplete.isNotEmpty()) {
                    scanErrors = scanErrors + (pkg to "请为以下自定义规则填写完整方法签名：${incomplete.joinToString { it.name }}")
                    return@ui
                }
                result.onSuccess { fingerprint ->
                    val prepared = current.copy(
                        fingerprint = fingerprint,
                        rules = current.rules.map { rule ->
                            rule.copy(descriptor = AdaptationPolicy.configuredDescriptor(rule))
                        },
                    )
                    persist(prepared, onSaved = { saved ->
                        if (saved) {
                            stalePackages = stalePackages - pkg
                            scanErrors = scanErrors - pkg
                        }
                    })
                }.onFailure { error ->
                    val message = error.message ?: "无法读取目标应用信息"
                    scanErrors = scanErrors + (pkg to message)
                    showNotice(message)
                }
            }
        }
    }

    private fun markStale(pkg: String) {
        if (profiles[pkg]?.forcePresets == true) return
        stalePackages = stalePackages + pkg
        val current = profiles[pkg] ?: return
        if (isCustomOnlyProfile(current)) {
            scanErrors = scanErrors + (pkg to if (current.rules.isEmpty()) "目标应用已更新，请同步配置以更新应用指纹"
                else "目标应用已更新，请复核方法签名后重新保存规则")
            return
        }
    }
    private val hostVerifiedSessions = mutableMapOf<String, Pair<Long, String>>()
    /** Host session -> time its automatic fingerprint refresh started (elapsedRealtime). */
    private val hostRefreshes = mutableMapOf<String, Long>()

    /** Main-thread endpoint; all expensive validation and scanning stays on existing workers. */
    internal fun hostAdaptation(pkg: String, action: String?, token: String?, session: String = "legacy"): Bundle? {
        if (busy || !appsLoaded) return Bundle().apply { putBoolean("waiting", true) }
        val profile = profiles[pkg] ?: return null
        if (profile.forcePresets) return null
        // An updated host starts a new process even if Hookit's saved profile stays unchanged.
        val verification = profile.revision to session
        if (hostVerifiedSessions[pkg] != verification) {
            hostVerifiedSessions[pkg] = verification
            verify(pkg)
            return Bundle().apply { putBoolean("waiting", true) }
        }
        if (pkg in verifying) return Bundle().apply { putBoolean("waiting", true) }
        // Suppression affects presentation only: the fresh fingerprint check above still runs.
        if (pkg in suppressedHostPrompts) return Bundle().apply { putBoolean("dismissed", true) }
        if (!promptedChanges.pending(pkg, session)) return Bundle().apply { putBoolean("dismissed", true) }
        promptedChanges.offered(pkg, session)
        // A manual manager task keeps its origin, even when the host asks concurrently.
        if (adaptation?.let { it.packageName == pkg && !it.hostWindow } == true)
            return Bundle().apply { putBoolean("waiting", true) }
        if (adaptation?.let { it.hostWindow && it.hostSession != session } == true) {
            // The previous process no longer owns a window. Keep a queued manager task, never
            // resurrect its host-origin task in Hookit after this process calls the provider.
            adaptation = null
        }
        val needsPrompt = (needsAdaptation(profile) || pkg in stalePackages) &&
            app(pkg) != null && promptedChanges.pending(pkg, session, suppressedHostPrompts)
        val queued = pkg in queuedPackages
        if (needsPrompt && isCustomOnlyProfile(profile)) {
            // Custom rules and extensions carry full signatures: only the host fingerprint changes
            // on update. Refresh it, then report the durable result on a later poll of this session.
            val label = app(pkg)?.label ?: pkg
            val started = hostRefreshes.getOrPut(session) {
                refreshDirectCustomFingerprint(pkg, profile.revision)
                android.os.SystemClock.elapsedRealtime()
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            val updated = pkg !in stalePackages && profiles[pkg]?.fingerprint != null
            if (updated || elapsed >= 60_000) {
                hostRefreshes.remove(session)
                promptedChanges.acknowledge(pkg, session)
                return Bundle().apply {
                    putString("token", java.util.UUID.randomUUID().toString())
                    putBoolean("ready", true); putBoolean("terminal", true); putBoolean("success", updated)
                    putString("text", if (updated) "$label 版本已变化，已自动更新配置指纹。\n\n请重启应用后继续使用。"
                        else "$label 版本已变化，自动更新配置指纹失败。\n\n请在 Hookit 中重新同步该应用的配置。")
                }
            }
            return Bundle().apply { putBoolean("waiting", true) }
        }
        if (needsPrompt) {
            // scanNext also uses staleness to route queued work to the host window.
            markStale(pkg)
            if (adaptation?.let { it.packageName == pkg && it.hostWindow } != true)
                scan(pkg, "宿主已变化，需要重新适配", hostWindow = true)
        }
        var state = adaptation?.takeIf { hostAdaptationVisible(pkg, session, it) }
            ?: return Bundle().apply { putBoolean("waiting", needsPrompt || pkg in queuedPackages) }
        if (!state.running && state.hostSession != session) {
            // Activity recreation keeps the session; a genuinely new process gets a fresh token.
            state = state.copy(hostSession = session, hostToken = java.util.UUID.randomUUID().toString())
            adaptation = state
        }
        if (token == state.hostToken && state.hostSession == session) when (action) {
            "apk", "dump" -> if (!state.running && pkg !in savingHostPrompts) {
                setScanMode(if (action == "apk") ScanMode.APK else ScanMode.DUMP)
                beginAdaptation()
            }
            "ignore" -> if (!state.running && pkg !in savingHostPrompts) {
                promptedChanges.ignore(pkg)
                promptedChanges.acknowledge(pkg, session)
                queuedScans = queuedScans - pkg
                dismissAdaptation()
            }
            "never" -> if (!state.running && pkg !in savingHostPrompts) {
                setHostAdaptationPrompts(pkg, false) { saved ->
                    if (saved) {
                        promptedChanges.ignore(pkg)
                        promptedChanges.acknowledge(pkg, session)
                    }
                }
            }
            "cancel" -> {
                promptedChanges.acknowledge(pkg, session)
                if (state.running) cancelAdaptation() else dismissAdaptation()
            }
        }
        val current = adaptation?.takeIf { it.hostToken == state.hostToken }
            ?: return Bundle().apply { putBoolean("dismissed", true) }
        if (!hostAdaptationVisible(pkg, session, current))
            return Bundle().apply { putBoolean("dismissed", true) }
        val savingReminder = pkg in savingHostPrompts
        return Bundle().apply {
            putString("token", current.hostToken)
            putBoolean("dismissed", false)
            putString("text", if (savingReminder) "正在保存提醒设置…" else current.detail.ifBlank {
                "${app(pkg)?.label ?: pkg} 的版本或规则配置需要重新适配。\n\n请选择 APK 扫描；加固或动态加载的应用可使用运行时 DEX。完成后请重启目标应用。"
            })
            putBoolean("ready", !current.running && !savingReminder)
            putBoolean("terminal", !savingReminder && (current.phase == ScanPhase.COMPLETE || current.phase == ScanPhase.FAILED))
            putBoolean("success", current.phase == ScanPhase.COMPLETE)
            putBoolean("allowIgnore", !savingReminder && !current.running && current.phase != ScanPhase.COMPLETE)
            putBoolean("allowSuppress", !savingReminder && !current.running && current.phase != ScanPhase.COMPLETE)
            putInt("done", current.progress); putInt("total", current.total)
            putInt("files", current.dexFiles); putLong("bytes", current.dexBytes)
        }
    }

    fun setScanMode(mode: ScanMode) {
        adaptation?.takeIf { !it.running }?.let {
            if (it.dumpOnly) return
            // INVOKE_DUMP is now an option of the single Advanced strategy. A
            // mode change never silently enables active class loading.
            adaptation = it.copy(mode = if (mode == ScanMode.APK) ScanMode.APK else ScanMode.DUMP)
        }
    }
    fun setInvokeDump(enabled: Boolean) {
        adaptation?.takeIf { !it.running && it.mode != ScanMode.APK }?.let {
            adaptation = it.copy(mode = ScanMode.DUMP, invokeDump = enabled)
        }
    }
    fun dismissAdaptation() {
        if (adaptation?.running == true) return
        val current = adaptation ?: return
        val session = current.hostSession
        // Host prompts belong to the host, including their terminal result. A task that the user
        // explicitly opened in Hookit may still be closed here and allow the next manual task.
        if (adaptation?.hostWindow != true) {
            adaptation = null
            batchTotal = 0; batchResults = emptyList()
            scanNext()
        }
        // The host's dismissal has been acknowledged. Clear the window before its asynchronous
        // preference write finishes, but never replace it with a queued manual task.
        else if (session != null) {
            queuedScans = queuedScans - current.packageName
            adaptation = null
            batchTotal = 0; batchResults = emptyList()
        }
    }
    fun cancelAdaptation() {
        batchActive = false; batchPending = emptyList(); batchTotal = 0; batchResults = emptyList()
        val pkg = scanningPackage
        releaseScan()
        if (pkg != null) scanErrors = scanErrors + (pkg to "适配已取消")
        adaptation = null
        scanNext()
    }
    fun scan(pkg: String, reason: String = "重新定位方法", hostWindow: Boolean = false) {
        val current = profiles[pkg] ?: return
        if (hostWindow && !promptedChanges.mayPrepare(pkg, suppressedHostPrompts)) return
        if (closed || busy || app(pkg) == null || current.rules.isEmpty()) return
        if (current.forcePresets) {
            showNotice("强制启用已开启，直接使用预设方法，无需扫描适配")
            return
        }
        if (isCustomOnlyProfile(current)) {
            showNotice("自定义规则使用完整方法签名，无需 DexKit 适配")
            return
        }
        if (scanningPackage == pkg || adaptation?.let { it.packageName == pkg && it.running } == true) return
        if (hostWindow && adaptation?.let { it.packageName == pkg && !it.hostWindow } == true) return
        if (!hostWindow && adaptation?.let { it.hostWindow && !it.running } == true) adaptation = null
        if (adaptation != null && adaptation?.packageName != pkg) {
            queuedScans = queuedScans + (pkg to (hostWindow && queuedScans[pkg] != false))
            return
        }
        adaptation = AdaptationState(pkg, reason,
            mode = if (PresetCatalog.requiresRuntimeDex(pkg, app(pkg)?.versionCode)) ScanMode.DUMP else ScanMode.APK,
            invokeDump = current.dump.forceRefill, hostWindow = hostWindow)
    }
    fun extractDex(pkg: String, deepScan: Boolean = false, invoke: Boolean = false): Boolean {
        if (closed || busy || requestingRoot || checkingRoot || changingDumpExportDirectory || scanningPackage != null ||
            adaptation?.running == true || app(pkg) == null || pkg == Contract.MANAGER_PACKAGE || pkg == "android") return false
        if (!status.canSync) { showNotice("框架未连接或不支持 API 102 远程配置"); return false }
        if (pkg !in status.scope) { showNotice("请先将此应用加入 Hookit 作用域，并重启目标应用"); return false }
        adaptation = AdaptationState(pkg, "提取并导出 DEX", mode = ScanMode.DUMP, dumpOnly = true, deepScan = deepScan, invokeDump = invoke)
        beginAdaptation()
        return scanningPackage == pkg
    }
    fun onHostLaunchResult(pkg: String, error: String?) {
        val current = adaptation
        if (current?.packageName == pkg && current.mode != ScanMode.APK &&
            current.phase in setOf(ScanPhase.PREPARING, ScanPhase.PUBLISHING_REQUEST, ScanPhase.WAITING_HOST)) {
            adaptation = current.copy(hostLaunchError = error)
        } else if (error != null) {
            showNotice(error)
        }
    }

    /**
     * LSPosed 只在进程创建时注入模块。热启动的宿主（壳应用、常驻推送进程）不会加载 Hookit，
     * 管理器却只会停在 WAITING_HOST。先结束目标进程再冷启动，保证这次启动一定经过注入。
     */
    fun restartHostForDump(pkg: String, onReady: () -> Unit) {
        if (closed) return
        showNotice("正在重启目标应用以注入 Hookit")
        worker.execute {
            val stopped = runCatching {
                if (rootStatus.granted) {
                    val command = RootAccess.command("am force-stop ${RootAccess.quote(pkg)}", 5_000)
                    try { command.process.waitFor(5_000, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    finally { command.close() }
                } else {
                    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                    manager?.killBackgroundProcesses(pkg)
                    true
                }
            }.getOrDefault(false)
            if (!stopped) ui { showNotice("无法结束目标应用，请手动结束后重新打开") }
            ui { onReady() }
        }
    }

    fun requestExtractScope(pkg: String) {
        worker.execute {
            FrameworkAccess.requestScope(listOf(pkg)) { approved, error -> ui {
                FrameworkAccess.refresh()
                showNotice(if (approved?.contains(pkg) == true) "作用域已授权，请重启目标应用后提取" else error ?: "作用域未授权")
            } }
        }
    }
    fun beginAdaptation() {
        val state = adaptation ?: return
        val pkg = state.packageName
        if (closed || busy || pkg in savingProfiles || scanningPackage == pkg || state.running ||
            (state.mode != ScanMode.APK && (requestingRoot || checkingRoot || changingDumpExportDirectory))) return
        val p = profiles[pkg] ?: if (state.dumpOnly) AppProfile(pkg) else return
        if (!state.dumpOnly && p.forcePresets) {
            finishAdaptation(true, "强制启用已开启，直接使用预设方法，已跳过扫描")
            return
        }
        if (app(pkg) == null) return
        if (scanningPackage != null) {
            queuedScans = queuedScans + (pkg to (state.hostWindow && queuedScans[pkg] != false))
            return
        }
        queuedScans = queuedScans - pkg
        scanningPackage = pkg
        LogStore.record(context, "Dump", "开始${if (state.dumpOnly) "提取并导出" else "适配"}，模式 ${state.mode}", pkg = pkg)
        scanErrors = scanErrors - pkg
        adaptation = state.copy(phase = ScanPhase.PREPARING, detail = "正在验证应用来源", progress = 0, total = 0,
            dexFiles = 0, dexBytes = 0, dumpWarning = null, exportLocation = null, hostLaunchError = null)
        val currentEpoch = ++epoch
        if (state.mode == ScanMode.APK) { scanProfile(pkg, p, currentEpoch); return }
        val rootGranted = rootStatus.granted
        timeout = Runnable { failScan(pkg, "验证应用来源超时", currentEpoch) }
            .also { main.postDelayed(it, DumpProtocol.TIMEOUT_MS) }
        fingerprintWorker.execute {
            val result = runCatching {
                val fingerprint = HostFingerprint.collect(context, pkg)
                check(!closed && currentEpoch == epoch && scanningPackage == pkg) { "适配任务已取消" }
                // Keep the wire protocol values stable: 1 is the passive
                // runtime dump and 2 enables the optional active class pass.
                val dumpMode = if (state.invokeDump || state.mode == ScanMode.INVOKE_DUMP) 2 else 1
                DumpSessions.prepare(context, pkg, fingerprint, dumpMode,
                    p.rules.filter { it.enabled }.map { it.query.className }.filter(String::isNotBlank).distinct(),
                    rootGranted = rootGranted, extractionPolicy = if (state.dumpOnly)
                        DumpPolicy(heapScan = state.deepScan, forceRefill = dumpMode == 2)
                    else p.dump.copy(forceRefill = dumpMode == 2)) { update -> ui update@{
                    if (currentEpoch != epoch || scanningPackage != pkg) return@update
                    if (update.error != null) {
                        val detail = if (update.error == HOST_RESPONSE_TIMEOUT && adaptation?.phase == ScanPhase.PUBLISHING_REQUEST)
                            "向 LSPosed 提交提取请求超时" else update.error
                        failScan(pkg, detail, currentEpoch)
                    } else if (update.complete) {
                        dumpToken?.let { token -> worker.execute { runCatching { FrameworkAccess.clearDumpRequest(pkg, token) } } }
                        timeout?.let(main::removeCallbacks)
                        timeout = null
                        adaptation = adaptation?.copy(dexFiles = update.files, dexBytes = update.bytes,
                            dumpWarning = update.warning, hostLaunchError = null)
                        exportAndScan(pkg, p, currentEpoch)
                    } else if (adaptation?.phase in setOf(ScanPhase.PUBLISHING_REQUEST, ScanPhase.WAITING_HOST, ScanPhase.DUMPING))
                        adaptation = adaptation?.copy(phase = ScanPhase.DUMPING, detail = update.detail,
                            progress = update.done, total = update.total, dexFiles = update.files, dexBytes = update.bytes,
                            hostLaunchError = null)
                } }
            }
            result.onSuccess { session ->
                pendingDumpSession.getAndSet(session)?.let(DumpSessions::discard)
                if (closed || currentEpoch != epoch) {
                    if (pendingDumpSession.compareAndSet(session, null)) DumpSessions.discard(session)
                    return@onSuccess
                }
                main.post {
                    if (!pendingDumpSession.compareAndSet(session, null)) return@post
                    if (closed || currentEpoch != epoch || scanningPackage != pkg) {
                        DumpSessions.discard(session)
                        return@post
                    }
                    try {
                        DumpSessions.activate(session)
                        // The provider now owns the deadline and can preserve files already received.
                        timeout?.let(main::removeCallbacks)
                        timeout = null
                        expectedScanFingerprint = session.fingerprint
                        dumpToken = session.token
                        adaptation = adaptation?.copy(phase = ScanPhase.PUBLISHING_REQUEST, detail = "正在向 LSPosed 提交提取请求")
                        worker.execute notifyHost@{
                            if (closed || currentEpoch != epoch || DumpSessions.current !== session) return@notifyHost
                            val notification = runCatching {
                                FrameworkAccess.publishDumpRequest(pkg, DumpRequestSignal(session.token,
                                    System.currentTimeMillis() + (session.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)))
                            }
                            // A running host can acknowledge before publication returns.
                            notification.onFailure { error -> ui {
                                if (adaptation?.phase == ScanPhase.PUBLISHING_REQUEST && session.hostPid == 0) {
                                    failScan(pkg, error.message ?: "无法通知宿主，请检查框架连接", currentEpoch)
                                }
                            } }
                            notification.onSuccess { ui {
                                val current = adaptation
                                if (currentEpoch != epoch || DumpSessions.current !== session ||
                                    current?.phase != ScanPhase.PUBLISHING_REQUEST) return@ui
                                adaptation = current.copy(phase = ScanPhase.WAITING_HOST,
                                    detail = "等待宿主相应" +
                                        "若应用已在运行，点「打开目标应用」会先结束进程再启动。")
                                dumpRepublishCount = 0
                                scheduleDumpRepublish(pkg, session, currentEpoch)
                            } }
                        }
                    } catch (error: Exception) {
                        DumpSessions.discard(session)
                        failScan(pkg, error.message ?: "无法创建 Dump 请求", currentEpoch)
                    }
                }
            }.onFailure { error -> ui { failScan(pkg, error.message ?: "宿主验证失败", currentEpoch) } }
        }
    }
    /**
     * 远程配置的变更通知只发一次。宿主进程已经在跑时，监听器可能因为框架重建、进程被冻结、
     * 或共享偏好尚未重新绑定而错过这一次写入——界面就永远停在「等待宿主」。
     * 同一个 token 重复发布是安全的（宿主按 token 认领，认领后不再响应），所以按固定间隔
     * 刷新过期时间，直到会话进入提取阶段或结束。
     */
    private fun scheduleDumpRepublish(pkg: String, session: DumpSessions.Session, scanEpoch: Int): Unit = ui {
        // Both initial publication and retries finish on the worker. Check the session on the
        // main thread before touching its timer, or an obsolete completion can cancel a new one.
        if (scanEpoch != epoch || scanningPackage != pkg || DumpSessions.current !== session ||
            adaptation?.phase != ScanPhase.WAITING_HOST) return@ui
        dumpRepublish?.let(main::removeCallbacks)
        val task = Runnable {
            dumpRepublish = null
            if (closed || scanEpoch != epoch || scanningPackage != pkg || DumpSessions.current !== session) return@Runnable
            if (adaptation?.phase != ScanPhase.WAITING_HOST) return@Runnable
            if (++dumpRepublishCount == 3) adaptation = adaptation?.copy(
                detail = "仍未收到宿主应答。请检查 LSPosed 作用域，以及隐藏应用列表是否对宿主隐藏了 Hookit。")
            worker.execute {
                if (closed || scanEpoch != epoch || DumpSessions.current !== session) return@execute
                runCatching {
                    FrameworkAccess.publishDumpRequest(pkg, DumpRequestSignal(session.token,
                        System.currentTimeMillis() + (session.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)))
                }.onFailure { error ->
                    LogStore.record(context, "Dump", "Dump 请求重发失败：${error.message ?: error.javaClass.simpleName}", "WARN", pkg)
                }
                scheduleDumpRepublish(pkg, session, scanEpoch)
            }
        }
        dumpRepublish = task
        main.postDelayed(task, DUMP_REPUBLISH_MS)
    }
    private fun exportAndScan(pkg: String, profile: AppProfile, scanEpoch: Int) {
        val token = dumpToken
        val dumpOnly = adaptation?.dumpOnly == true
        if ((!exportDump && !dumpOnly) || token == null) { scanProfile(pkg, profile, scanEpoch); return }
        val tree = dumpExportTree
        adaptation = adaptation?.copy(phase = ScanPhase.PREPARING, detail = "正在导出 Dex")
        timeout = Runnable { failScan(pkg, "DEX 导出超时，请检查目录后重试", scanEpoch) }
            .also { main.postDelayed(it, 60_000) }
        val control = ExportControl { action -> exportCanceller.execute(action) }
        exportControl = control
        exportTask = try { exportWorker.submit {
            val result = runCatching { DexExport.export(context, token, pkg, tree, control) }
            ui {
                if (scanEpoch != epoch || scanningPackage != pkg) return@ui
                exportTask = null
                exportControl = null
                timeout?.let(main::removeCallbacks); timeout = null
                result.onSuccess { exported ->
                    adaptation = adaptation?.copy(exportLocation = exported.location)
                    LogStore.record(context, "Export", "${exported.files} 个 DEX 已导出到 ${exported.location}", pkg = pkg)
                }.onFailure { error ->
                    val warning = "Dex 导出失败：${error.message ?: "请检查目录授权"}"
                    adaptation = adaptation?.copy(dumpWarning = listOfNotNull(adaptation?.dumpWarning, warning).joinToString("\n"))
                }
                if (dumpOnly) {
                    val files = adaptation?.dexFiles ?: 0
                    releaseScan()
                    finishAdaptation(result.isSuccess, result.fold({ "已提取并导出 $files 个 DEX" }, { "DEX 导出失败：${it.message}" }))
                    scanNext()
                } else scanProfile(pkg, profile, scanEpoch)
            }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {
            failScan(pkg, "导出目录仍未响应，请更换目录或重启 Hookit 后重试", scanEpoch)
            null
        }
    }
    private fun scanProfile(pkg: String, p: AppProfile, currentEpoch: Int) {
        adaptation = adaptation?.copy(phase = ScanPhase.SCANNING, detail = "正在启动 DexKit", progress = 0, total = 0)
        val request = p.copy(fingerprint = null, rules = p.rules.map { rule ->
            if (rule.presetId == null) rule.copy(descriptor = AdaptationPolicy.configuredDescriptor(rule))
            else rule.copy(descriptor = null)
        })
        val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (closed || currentEpoch != epoch || scanningPackage != pkg) return@Handler true
            if (message.what == 3) {
                adaptation = adaptation?.copy(detail = message.data.getString("stage").orEmpty(), progress = message.data.getInt("done"), total = message.data.getInt("total"))
                return@Handler true
            }
            try {
                message.data.getString("diagnostic")?.let { detail ->
                    LogStore.record(context, "DexKit", detail, "ERROR", pkg)
                }
                message.data.getString("error")?.let { error(it) }
                val result = ProfileCodec.decode(requireNotNull(message.data.getString("profile")))
                check(result.packageName == pkg)
                check(profiles[pkg]?.revision == p.revision) { "设置已改变，请重新适配" }
                expectedScanFingerprint?.let { check(result.fingerprint == it) { "Dump 期间宿主发生变化，请重试" } }
                val warning = message.data.getString("warning")
                val missing = result.rules.count {
                    it.enabled && it.descriptor == null && it.action != HookAction.PRESET_AUX
                }
                if (missing > 0) {
                    scanErrors = scanErrors + (pkg to (warning ?: "$missing 项未找到唯一方法"))
                } else {
                    // A successful rescan supersedes warnings from older revisions.
                    scanErrors = scanErrors - pkg
                }
                releaseScan()
                val located = result.rules.count { it.descriptor != null }
                val total = result.rules.count { it.action != HookAction.PRESET_AUX }
                val detail = listOfNotNull(warning ?: "适配完成，已定位 $located / $total 项", adaptation?.dumpWarning).joinToString("\n")
                val savingEpoch = epoch
                adaptation = adaptation?.copy(phase = ScanPhase.PREPARING, detail = "正在保存适配结果")
                if (!persist(result, onSaved = { saved ->
                    if (epoch == savingEpoch && adaptation?.packageName == pkg) {
                        if (saved) { stalePackages = stalePackages - pkg; promptedChanges.remove(pkg) }
                        finishAdaptation(saved, if (saved) detail else "适配结果保存失败")
                    }
                })) finishAdaptation(false, "适配结果保存失败")
            } catch (e: Exception) {
                releaseScan(); scanErrors = scanErrors + (pkg to (e.message ?: "适配失败"))
                finishAdaptation(false, e.message ?: "适配失败")
            }
            scanNext()
            true
        })
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (closed || currentEpoch != epoch) return
                try { Messenger(binder).send(Message.obtain(null, 2).apply {
                    replyTo = reply; data = Bundle().apply {
                        putString("profile", ProfileCodec.encode(request)); putString("dumpToken", dumpToken)
                    }
                }) } catch (_: Exception) { failScan(pkg, "扫描连接失败", currentEpoch) }
            }
            override fun onServiceDisconnected(name: ComponentName) { failScan(pkg, "扫描进程已退出", currentEpoch) }
            override fun onBindingDied(name: ComponentName) { failScan(pkg, "扫描连接失效", currentEpoch) }
            override fun onNullBinding(name: ComponentName) { failScan(pkg, "扫描服务不可用", currentEpoch) }
        }
        connection = conn
        try {
            check(context.bindService(Intent(context, ScanService::class.java), conn, Context.BIND_AUTO_CREATE))
            timeout = Runnable { failScan(pkg, "适配超时，可重新尝试", currentEpoch) }.also { main.postDelayed(it, 120000) }
        } catch (_: Exception) { failScan(pkg, "无法启动扫描服务", currentEpoch) }
    }
    private fun failScan(pkg: String, message: String, scanEpoch: Int) {
        if (closed || scanEpoch != epoch || scanningPackage != pkg) return
        releaseScan(); scanErrors = scanErrors + (pkg to message)
        finishAdaptation(false, message)
        scanNext()
    }
    private fun scanNext() {
        if (closed) return
        // Post after unbinding so the old scanner service can finish its lifecycle.
        main.post {
            if (!closed && scanningPackage == null && adaptation == null) {
                while (queuedPackages.isNotEmpty() && adaptation == null) {
                    val next = queuedPackages.first()
                    val hostWindow = queuedScans.getValue(next)
                    queuedScans = queuedScans - next
                    // Automatic work is offered by that host's next poll. It must
                    // not reserve the coordinator while the app stays in background.
                    if (!hostWindow) scan(next, "重新定位方法")
                }
            }
        }
    }
    private fun releaseScan() {
        val oldToken = dumpToken
        val oldPackage = scanningPackage
        if (oldToken != null && oldPackage != null) worker.execute {
            runCatching { FrameworkAccess.clearDumpRequest(oldPackage, oldToken) }
        }
        epoch++
        pendingDumpSession.getAndSet(null)?.let(DumpSessions::discard)
        exportControl?.cancel(); exportControl = null
        exportTask?.cancel(true); exportTask = null
        timeout?.let(main::removeCallbacks); timeout = null
        dumpRepublish?.let(main::removeCallbacks); dumpRepublish = null
        connection?.let { runCatching { context.unbindService(it) } }; connection = null
        scanningPackage = null
        dumpToken = null; expectedScanFingerprint = null
        DumpSessions.clear()
    }
    fun changeAppearance(value: Appearance) {
        appearance = value
        worker.execute {
            store.prefs.edit().putString("appearance", value.name).apply()
            applyNightMode(value)
        }
    }
    private fun applyNightMode(value: Appearance) {
        runCatching { context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(when (value) {
            // For application mode, AUTO clears the package's night override and inherits
            // system configuration (UiModeManagerService maps it to UI_MODE_NIGHT_UNDEFINED).
            Appearance.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO; Appearance.LIGHT -> UiModeManager.MODE_NIGHT_NO; Appearance.DARK -> UiModeManager.MODE_NIGHT_YES
        }) }
    }
    fun setReducedMotion(value: Boolean) { reduceMotion = value; worker.execute { store.prefs.edit().putBoolean("reduceMotion", value).apply() } }
    fun changeLiquidGlass(value: Boolean) { liquidGlass = value; worker.execute { store.prefs.edit().putBoolean("liquidGlass", value).apply() } }
    fun changeFloatingBar(value: Boolean) { floatingBar = value; worker.execute { store.prefs.edit().putBoolean("floatingBar", value).apply() } }
    fun changePredictiveBack(value: Boolean) { predictiveBack = value; worker.execute { store.prefs.edit().putBoolean("predictiveBack", value).apply() } }
    fun saveCustomRule(rule: AppRule, onSaved: (Boolean) -> Unit): Boolean {
        val p = profile ?: return false
        if (!canEdit(p.packageName) || rule.presetId != null) return false
        val descriptor = AdaptationPolicy.configuredDescriptor(rule)
        if (descriptor == null) {
            showNotice("自定义规则需要完整的方法签名")
            return false
        }
        val saved = rule.copy(descriptor = descriptor)
        val rules = p.rules.filterNot { it.id == rule.id && it.presetId == null } + saved
        return persist(p.copy(rules = rules), onSaved = { persisted ->
            if (persisted) {
                LogStore.record(context, "Rule", "保存规则 ${rule.name}：${rule.action.title}", pkg = p.packageName)
                profiles[p.packageName]?.takeIf(::isCustomOnlyProfile)?.let { current ->
                    if (current.fingerprint == null || current.packageName in stalePackages) {
                        refreshDirectCustomFingerprint(current.packageName, current.revision)
                    }
                }
            }
            onSaved(persisted)
        })
    }
    fun deleteCustomRule(id: String) {
        val p = profile ?: return
        if (!canEdit(p.packageName)) return
        val rules = p.rules.filterNot { it.id == id && it.presetId == null }
        persist(p.withRemainingRules(rules))
    }
    fun setCustomExtension(extension: CustomExtension, enabled: Boolean) {
        val p = profile ?: return
        if (!canEdit(p.packageName) || enabled == (extension in p.enabledExtensions)) return
        if (enabled) {
            val problem = when (extension) {
                CustomExtension.BLOCK_POPUP -> if (p.extensionSettings.popupKeywords.isEmpty() && p.extensionSettings.popupIds.isEmpty()) "请先配置弹窗关键词或资源 ID" else null
                CustomExtension.SPOOF_SIGNATURE -> if (p.extensionSettings.signatures.isEmpty()) "请先配置签名替换证书" else null
                CustomExtension.HOT_FIX -> if (p.extensionSettings.patches.isEmpty()) "请先配置 DEX 补丁路径与校验值" else null
                else -> null
            }
            if (problem != null) { showNotice(problem); return }
        }
        persistExtensionChange(p.withExtension(extension, enabled))
    }
    fun setExtensionAlgorithms(extension: CustomExtension, algorithms: Set<String>) {
        val p = profile ?: return
        if (!canEdit(p.packageName) || extension !in p.enabledExtensions) return
        val next = p.withExtensionAlgorithms(extension, algorithms)
        if (next != p) persistExtensionChange(next)
    }
    fun readExtensionSignature(pkg: String, completed: (String?, String?) -> Unit) {
        if (closed) { completed(null, "管理会话已关闭"); return }
        try {
            exportWorker.execute {
                val result = runCatching {
                    val info = context.packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                    requireNotNull(info.signingInfo?.apkContentsSigners?.firstOrNull()) { "无法读取应用签名" }.toCharsString()
                }
                ui { completed(result.getOrNull(), result.exceptionOrNull()?.message) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            completed(null, "已有文件操作尚未结束，请稍后重试")
        }
    }
    fun importExtensionPatch(pkg: String, uri: android.net.Uri, draftPaths: List<String>, completed: (ExtensionPatch?, String?) -> Unit) {
        if (!canEdit(pkg)) { completed(null, "当前应用正在保存，请稍后重试"); return }
        try {
            exportWorker.execute {
                val result = runCatching {
                    val directory = java.io.File(context.filesDir, "extension-patches/$pkg")
                    val retained = store.profile(pkg)?.extensionSettings?.patches.orEmpty().map { it.path }.toSet() + draftPaths
                    ExtensionPatchStore.pruneUnused(directory, retained)
                    val input = context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
                    input.use { ExtensionPatchStore.import(directory, it) }
                }
                ui { completed(result.getOrNull(), result.exceptionOrNull()?.message) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            completed(null, "已有文件操作尚未结束，请稍后重试")
        }
    }
    fun saveExtensionSettings(settings: ExtensionSettings, onSaved: (Boolean) -> Unit): Boolean {
        val p = profile ?: return false
        if (!canEdit(p.packageName)) return false
        val valid = runCatching { settings.validate(); ProfileCodec.encode(p.copy(extensionSettings = settings)) }
        if (valid.isFailure) { showNotice(valid.exceptionOrNull()?.message ?: "扩展配置无效或过大"); return false }
        return persist(p.copy(extensionSettings = settings), onSaved = onSaved, onCurrentSaved = { saved ->
            showNotice("扩展设置已保存并安排同步；重启目标应用后完整生效")
            if (saved.activeExtensions.isNotEmpty() && (saved.enabled || isCustomOnlyProfile(saved))) ensureProfileReady(saved)
        })
    }
    fun setExtensionsEnabled(enabled: Boolean) {
        val p = profile ?: return
        if (!canEdit(p.packageName) || enabled == p.extensionsEnabled) return
        persistExtensionChange(p.copy(extensionsEnabled = enabled))
    }
    private fun persistExtensionChange(next: AppProfile) {
        persist(next, onCurrentSaved = { saved ->
            if (saved.activeExtensions.isNotEmpty() && (saved.enabled || isCustomOnlyProfile(saved))) ensureProfileReady(saved)
        })
    }
    fun saveAdvanced(subprocesses: Boolean, delay: Int, retries: Int, diagnostics: Boolean,
        dump: DumpPolicy, onSaved: (Boolean) -> Unit): Boolean {
        val p = profile ?: return false
        if (!canEdit(p.packageName)) return false
        return persist(p.copy(subprocesses = subprocesses, delayMs = delay, retryCount = retries,
            diagnostics = diagnostics, dump = dump), onSaved = onSaved)
    }

    val canBackupConfiguration get() = !closed && !busy && savingProfiles.isEmpty() &&
        !savingGlobalStealth && scanningPackage == null && adaptation == null && queuedScans.isEmpty() && !batchActive
    val canRestoreConfiguration get() = canBackupConfiguration

    fun writeConfigurationBackup(output: java.io.OutputStream) {
        check(canBackupConfiguration) { "当前有配置或适配任务正在进行，请稍后备份" }
        ConfigBackupCodec.write(output, store.prefs, context.filesDir)
    }

    /** Validate and commit the complete archive before publishing any imported profile to the UI. */
    internal fun restoreConfigurationBackup(staged: StagedConfigBackup, onComplete: (Boolean) -> Unit = {}) {
        if (!canRestoreConfiguration) {
            showNotice("当前有配置或适配任务正在进行，请稍后还原")
            onComplete(false)
            return
        }
        worker.execute {
            val result = runCatching {
                ConfigBackupCodec.restore(store, staged, context.filesDir)
            }
            ui {
                result.onSuccess { restored ->
                    val saved = restored.profiles
                    val global = restored.globalStealth
                    profiles = saved
                    profileWrites = ProfileWrites(saved)
                    generation = maxOf(generation, saved.values.maxOfOrNull { it.revision } ?: 0L)
                    globalStealth = global
                    suppressedHostPrompts = HostPromptPreferences.decode(store.prefs.all)
                    syncedRevisions = emptyMap()
                    syncStates = emptyMap()
                    receipts = emptyMap()
                    runtimeStates = emptyMap()
                    stalePackages = emptySet()
                    val prefs = store.prefs.all
                    val restoredAppearance = runCatching {
                        Appearance.valueOf(prefs["appearance"] as? String ?: "SYSTEM")
                    }.getOrDefault(Appearance.SYSTEM)
                    applyNightMode(restoredAppearance)
                    appearance = restoredAppearance
                    exportDump = prefs["exportDump"] as? Boolean ?: true
                    reduceMotion = prefs["reduceMotion"] as? Boolean ?: false
                    liquidGlass = prefs["liquidGlass"] as? Boolean ?: true
                    floatingBar = prefs["floatingBar"] as? Boolean ?: true
                    predictiveBack = prefs["predictiveBack"] as? Boolean ?: true
                    verifyInstalledProfiles()
                    refresh(true)
                    if (status.canSync) {
                        worker.execute { runCatching { FrameworkAccess.syncGlobalStealth(global) } }
                        syncPending()
                    }
                    showNotice("配置已还原，共 ${saved.size} 个应用规则；设备专属导出目录和运行记录已保留")
                    onComplete(true)
                }.onFailure {
                    showNotice("配置还原失败：${it.message ?: it.javaClass.simpleName}")
                    onComplete(false)
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true; frameworkSubscription?.close(); runCatching { context.unregisterReceiver(packagesChanged) }
        worker.execute { store.prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
        main.removeCallbacksAndMessages(null)
        queuedScans = emptyMap()
        releaseScan(); worker.shutdown(); appWorker.shutdownNow(); receiptWorker.shutdownNow(); rootWorker.shutdownNow(); exportWorker.shutdownNow()
        fingerprintWorker.shutdownNow(); exportCanceller.shutdown()
    }
}
