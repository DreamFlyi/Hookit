package com.dreamfly.hookit.control

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import com.dreamfly.hookit.platform.DumpProtocol
import com.dreamfly.hookit.platform.HostFingerprint
import com.dreamfly.hookit.platform.RootAccess
import com.dreamfly.hookit.core.DexImage
import com.dreamfly.hookit.core.DexArchive
import com.dreamfly.hookit.core.DumpPolicy
import com.dreamfly.hookit.core.Fingerprint
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal object DumpSessions {
    data class Session(val token: String, val pkg: String, val uid: Int, val fingerprint: Fingerprint,
        val mode: Int, val owners: List<String>, val directory: File, @Volatile var deadline: Long, val rootGranted: Boolean,
        val extractionPolicy: DumpPolicy,
        val update: (DumpUpdate) -> Unit,
        @Volatile var accepted: Boolean = false, @Volatile var transferred: Long = 0,
        @Volatile var received: Int = 0, @Volatile var bytes: Long = 0,
        @Volatile var files: Int = 0, @Volatile var uploading: Boolean = false,
        @Volatile var inputPipe: ParcelFileDescriptor? = null, @Volatile var sealed: Boolean = false,
        @Volatile var cancelled: Boolean = false, @Volatile var problem: String? = null, @Volatile var rootPass: Int = 0,
        @Volatile var hostPid: Int = 0,
        @Volatile var rootCommand: RootAccess.Command? = null,
        var expiry: ScheduledFuture<*>? = null,
        var host: IBinder? = null, var death: IBinder.DeathRecipient? = null) {
        val archive = DexArchive(directory, DumpProtocol.MAX_FILES, DumpProtocol.MAX_TOTAL)
        @Volatile var uploadCompletion: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
        fun stopHost(detail: String) {
            uploadCompletion.completeExceptionally(java.io.IOException(detail))
            // shutdown wakes a blocked read/write immediately, including when another thread
            // still owns the descriptor. Closing a pipe alone cannot guarantee that wakeup.
            inputPipe?.let { input -> runCatching {
                android.system.Os.shutdown(input.fileDescriptor, android.system.OsConstants.SHUT_RDWR)
            } }
            val target = host ?: return
            val data = Parcel.obtain()
            try {
                data.writeString(token)
                target.transact(DumpProtocol.CANCEL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: RemoteException) { } finally { data.recycle() }
        }
        fun progress(detail: String, done: Int = 0, total: Int = 0) =
            update(DumpUpdate(detail, done, total, files, bytes))
    }
    private val cleaner = Executors.newSingleThreadExecutor()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val drafts = ConcurrentHashMap.newKeySet<File>()
    @Volatile var current: Session? = null

    /** Claim and terminal-state checks share the same lock as cancellation and host death. */
    internal fun claim(session: Session, token: String?, process: String?, pid: Int, now: () -> Long,
        bind: () -> Unit): Boolean = synchronized(session) {
        if (current !== session || session.sealed || session.cancelled || session.problem != null || now() >= session.deadline ||
            token != session.token || pid <= 0 || (session.hostPid != 0 && session.hostPid != pid) ||
            (process != session.pkg && process?.startsWith("${session.pkg}:") != true)) return@synchronized false
        bind()
        if (current !== session || session.sealed || session.cancelled || session.problem != null || now() >= session.deadline)
            return@synchronized false
        session.hostPid = pid
        true
    }

    /** Blocking preparation belongs on the controller worker. It never changes the active session. */
    fun prepare(context: Context, pkg: String, fingerprint: Fingerprint, mode: Int, owners: List<String>,
        rootGranted: Boolean = false, extractionPolicy: DumpPolicy = DumpPolicy(), update: (DumpUpdate) -> Unit): Session {
        require(fingerprint.packageName == pkg) { "Dump 应用与验证结果不一致" }
        val token = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "dex-dump/$token")
        // Register before mkdir so provider startup cleanup cannot delete a new draft.
        drafts.add(directory)
        try {
            val uid = requireNotNull(HostFingerprint.packageInfo(context, pkg).applicationInfo).uid
            check(directory.mkdirs()) { "无法创建 Dump 目录" }
            return Session(token, pkg, uid, fingerprint, mode, owners, directory,
                SystemClock.elapsedRealtime() + DumpProtocol.TIMEOUT_MS, rootGranted, extractionPolicy.clamped(), update)
        } catch (error: Exception) {
            drafts.remove(directory)
            runCatching { directory.deleteRecursively() }
            throw error
        }
    }

    /** No filesystem or PackageManager work: install only an unexpired prepared draft. */
    @Synchronized fun activate(session: Session) {
        if (session.sealed || session.directory !in drafts || SystemClock.elapsedRealtime() >= session.deadline) {
            discard(session)
            error("Dump 请求已失效，请重新扫描")
        }
        clear()
        current = session
        drafts.remove(session.directory)
        armTimeout(session)
    }

    fun armTimeout(session: Session) = synchronized(session) {
        session.expiry?.cancel(false)
        session.expiry = watchdog.schedule({
            val detail = synchronized(session) {
                if (current !== session || session.sealed) return@schedule
                val timeout = if (session.hostPid == 0) HOST_RESPONSE_TIMEOUT
                    else "DEX 提取超时，已停止"
                session.problem = timeout
                session.sealed = true
                session.stopHost(timeout)
                session.rootCommand?.cancel()
                session.inputPipe?.let { runCatching { it.closeWithError("Extraction timed out") } }
                session.death?.let { death -> runCatching { session.host?.unlinkToDeath(death, 0) } }
                timeout
            }
            session.update(if (session.files > 0) DumpUpdate(detail, files = session.files, bytes = session.bytes,
                complete = true, warning = detail) else DumpUpdate(detail, error = detail))
        }, (session.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1), TimeUnit.MILLISECONDS)
    }

    /** Cancellation can dispose a draft on the UI thread without deleting its files there. */
    @Synchronized fun discard(session: Session) {
        if (current === session) return
        drafts.remove(session.directory)
        synchronized(session) {
            if (session.sealed) return
            session.sealed = true
        }
        cleaner.execute { session.directory.deleteRecursively() }
    }

    fun isManaged(directory: File): Boolean = directory in drafts || current?.directory == directory
    @Synchronized fun clear() {
        val old = current
        current = null
        old?.let { session ->
            synchronized(session) {
                if (!session.sealed) session.stopHost("Adaptation cancelled")
                session.sealed = true
                session.expiry?.cancel(false)
                session.death?.let { death -> runCatching { session.host?.unlinkToDeath(death, 0) } }
                session.inputPipe?.let { runCatching { it.closeWithError("Adaptation cancelled") } }
                session.rootCommand?.cancel()
            }
            cleaner.execute { session.directory.deleteRecursively() }
        }
    }
}

/** A short-lived, UID-bound transfer. Hosts can only write into the requested session. */
class DumpProvider : ContentProvider() {
    private val writer = Executors.newSingleThreadExecutor()
    private val coordinator = Binder()
    override fun onCreate(): Boolean {
        // Provider startup occurs on the UI thread. Large stale dumps are removed off-thread.
        writer.execute {
            File(requireNotNull(context).cacheDir, "dex-dump").listFiles().orEmpty().forEach {
                if (!DumpSessions.isManaged(it)) it.deleteRecursively()
            }
        }
        return true
    }
    private fun session(claiming: Boolean = false): DumpSessions.Session? = DumpSessions.current?.takeIf {
        it.uid == Binder.getCallingUid() && (if (it.hostPid == 0) claiming else it.hostPid == Binder.getCallingPid()) && SystemClock.elapsedRealtime() < it.deadline &&
            it.pkg in requireNotNull(context).packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == "adaptation") return HostAdaptation.call(requireNotNull(context), arg, extras)
        val s = session(claiming = method == "request") ?: return null
        if (method == "request" && arg == s.pkg) {
            val binder = extras?.getBinder("liveness") ?: return null
            var firstClaim = false
            try {
                if (!DumpSessions.claim(s, extras.getString("token"), extras.getString("process"),
                        Binder.getCallingPid(), SystemClock::elapsedRealtime) {
                    if (s.host == null) {
                        val death = IBinder.DeathRecipient { fail(s, "目标应用进程已退出；请重新打开应用后重试") }
                        binder.linkToDeath(death, 0); s.host = binder; s.death = death
                        s.deadline = minOf(s.deadline, SystemClock.elapsedRealtime() + DumpProtocol.EXTRACT_TIMEOUT_MS)
                        DumpSessions.armTimeout(s)
                        firstClaim = true
                    }
                    if (s.host?.isBinderAlive != true) throw DeadObjectException()
                }) return null
            } catch (_: RemoteException) { fail(s, "目标应用进程已退出"); return null }
            if (firstClaim) s.progress("宿主已回应，正在准备提取")
            return Bundle().apply {
                putBinder("coordinator", coordinator)
                putInt("passes", s.extractionPolicy.passes); putBoolean("heapScan", s.extractionPolicy.heapScan)
                putBoolean("objectScan", s.extractionPolicy.objectScan); putBoolean("forceRefill", s.extractionPolicy.forceRefill)
                putBoolean("stopWhenStable", s.extractionPolicy.stopWhenStable)
                putString("token", s.token); putInt("mode", s.mode); putStringArrayList("owners", ArrayList(s.owners))
                putLong("deadline", s.deadline); putInt("received", s.received); putBoolean("rootGranted", s.rootGranted)
            }
        }
        if (arg != s.token || s.sealed || s.problem != null) return null
        if (method == "await-upload") {
            val completion = synchronized(s) { s.uploadCompletion }
            try { completion.get((s.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1), TimeUnit.MILLISECONDS) }
            catch (error: Exception) {
                fail(s, "DEX 接收已取消、失败或超时")
                throw IllegalStateException(s.problem ?: "DEX 接收失败", error)
            }
            check(DumpSessions.current === s && !s.sealed && s.problem == null) { "提取会话已结束" }
            return snapshot(s)
        }
        if (method == "received") return snapshot(s)
        if (method == "root-dump") return rootDump(s, requireNotNull(extras))
        when (method) {
            "progress" -> s.progress(extras?.getString("text").orEmpty().take(180),
                extras?.getInt("done")?.coerceAtLeast(0) ?: 0, extras?.getInt("total")?.coerceAtLeast(0) ?: 0)
            "failure" -> fail(s, extras?.getString("error")?.take(200) ?: "宿主提取失败")
            "complete" -> finish(s, extras?.getString("text")?.takeIf { it.isNotBlank() }?.take(200))
            "cancel" -> { s.cancelled = true; fail(s, "宿主已取消 Dump") }
            else -> return null
        }
        return Bundle().apply {
            putInt("files", s.files); putLong("bytes", s.bytes)
        }
    }

    private fun snapshot(s: DumpSessions.Session): Bundle = synchronized(s) { Bundle().apply {
        putBoolean("accepted", s.accepted); putInt("count", s.received); putBoolean("uploading", s.uploading); putInt("rootPass", s.rootPass)
        putInt("files", s.files); putLong("bytes", s.bytes); putInt("revision", s.archive.revision)
    } }

    private fun rootDump(s: DumpSessions.Session, extras: Bundle): Bundle {
        check(s.rootGranted) { "宿主内存访问被系统拒绝；请在 Hookit 首页申请 ROOT 权限后重试" }
        val pid = Binder.getCallingPid()
        check(pid == s.hostPid && s.host?.isBinderAlive == true) { "宿主进程认证失败" }
        val cookies = requireNotNull(extras.getLongArray("cookies"))
        val width = extras.getInt("width")
        val pass = extras.getInt("pass")
        require(cookies.size in 0..8192 && width in listOf(4, 8))
        synchronized(s) {
            check(DumpSessions.current === s && !s.sealed && s.problem == null && !s.uploading && pass == s.rootPass + 1 && pass <= DumpProtocol.MAX_PASSES)
            s.uploading = true
            s.uploadCompletion = CompletableFuture()
        }
        writer.execute {
            try {
                val ctx = requireNotNull(context)
                fun active() {
                    check(DumpSessions.current === s && !s.sealed && s.problem == null &&
                        SystemClock.elapsedRealtime() < s.deadline && s.host?.isBinderAlive == true) { "ROOT Dump 已取消或宿主已退出" }
                }
                active()
                check(HostFingerprint.matchesForRuntime(ctx, s.fingerprint)) { "ROOT Dump 期间宿主发生变化" }
                s.progress("宿主内存受限，正在使用已授权 ROOT 读取 Dex")
                RootDexDump.read(ctx, pid, s.uid, s.pkg, width, cookies, s.deadline,
                    s.extractionPolicy.heapScan && extras.getBoolean("heapScan", true), ::active, { file ->
                    active()
                    synchronized(s) {
                        check(s.received < DumpProtocol.MAX_ATTEMPTS) { "Dump 超过传输预算" }
                        check(s.transferred + file.length() <= DumpProtocol.MAX_TRANSFER_BYTES) { "Dump 超过传输预算" }
                        s.transferred += file.length()
                        s.received++
                    }
                    s.accepted = accept(s, file)
                    if (s.accepted) s.progress("ROOT 已接收 ${s.files} 个 Dex（重复文件已合并）")
                    else s.progress("ROOT 已跳过无效 Dex")
                }, s.directory) { command -> s.rootCommand = command }
                check(HostFingerprint.matchesForRuntime(ctx, s.fingerprint)) { "ROOT Dump 期间宿主发生变化" }
                synchronized(s) { s.rootPass = pass }
            } catch (error: Exception) {
                fail(s, error.message?.take(200) ?: "ROOT 无法读取宿主 Dex")
            } finally { synchronized(s) {
                s.uploading = false; s.rootCommand = null
                s.uploadCompletion.complete(Unit)
            } }
        }
        return Bundle().apply { putBoolean("accepted", true) }
    }

    /** Returns false for an unreadable candidate while keeping the session alive. */
    private fun accept(s: DumpSessions.Session, file: File): Boolean {
        val (hash, layout) = try { DexImage.prepare(file, DumpProtocol.MAX_DEX) to DexImage.layoutKey(file, DumpProtocol.MAX_DEX) }
        catch (error: IllegalArgumentException) {
            LogStore.record(requireNotNull(context), "Dump", "跳过无效 Dex：${error.message ?: error.javaClass.simpleName}", "WARN", s.pkg)
            return false
        }
        synchronized(s) {
            check(DumpSessions.current === s && !s.sealed && s.problem == null && SystemClock.elapsedRealtime() < s.deadline)
            check(s.received <= DumpProtocol.MAX_ATTEMPTS) { "Dump 超过传输预算" }
            s.archive.accept(file, hash, layout)
            s.files = s.archive.files; s.bytes = s.archive.bytes
        }
        return true
    }
    private fun fail(s: DumpSessions.Session, error: String) {
        if (DumpSessions.current !== s) return
        synchronized(s) {
            if (s.problem != null || s.sealed) return
            s.problem = error
            s.stopHost(error)
            LogStore.record(requireNotNull(context), "Dump", error, "ERROR", s.pkg)
            s.inputPipe?.let { runCatching { it.closeWithError("Transfer stopped") } }
            s.rootCommand?.cancel()
        }
        finish(s, error)
    }
    private fun finish(s: DumpSessions.Session, warning: String?) {
        writer.execute {
            synchronized(s) {
                if (DumpSessions.current !== s || s.sealed) return@execute
                s.sealed = true
                s.expiry?.cancel(false)
                s.death?.let { death -> runCatching { s.host?.unlinkToDeath(death, 0) } }
            }
            val problem = s.problem ?: warning
            LogStore.record(requireNotNull(context), "Dump", "提取结束：${s.files} 个 DEX，${s.bytes} 字节${problem?.let { "；$it" }.orEmpty()}", if (s.files == 0) "ERROR" else "INFO", s.pkg)
            if (s.files == 0 || s.cancelled) s.update(DumpUpdate("Dump 失败", error = problem ?: "未发现可读 Dex；请进入目标功能页面后重试"))
            else s.update(DumpUpdate("已接收 ${s.files} 个 Dex", files = s.files, bytes = s.bytes,
                complete = true, warning = problem?.let { "$it；已保留成功接收的 DEX" }))
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val s = session() ?: throw java.io.FileNotFoundException("Dump session expired")
        require(mode == "w" && uri.pathSegments == listOf(s.token, "dex"))
        val pipe = synchronized(s) {
            check(DumpSessions.current === s && !s.sealed && s.problem == null && !s.uploading && s.received < DumpProtocol.MAX_ATTEMPTS)
            ParcelFileDescriptor.createReliableSocketPair().also {
                s.uploadCompletion = CompletableFuture()
                s.received++; s.accepted = false; s.uploading = true; s.inputPipe = it[0]
            }
        }
        writer.execute {
            val file = File(s.directory, "incoming.part")
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                    file.outputStream().buffered().use { output ->
                        val buffer = ByteArray(65536); var size = 0L; var lastProgress = 0L
                        while (true) {
                            check(DumpSessions.current === s && SystemClock.elapsedRealtime() < s.deadline && s.problem == null) { "Dump 请求已取消或超时" }
                            val n = input.read(buffer); if (n < 0) break
                            size += n
                            synchronized(s) {
                                s.transferred += n
                                check(s.transferred <= DumpProtocol.MAX_TRANSFER_BYTES) { "Dump 超过传输预算" }
                            }
                            check(size <= DumpProtocol.MAX_DEX) { "Dex 超过大小上限" }
                            output.write(buffer, 0, n)
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastProgress >= 250) {
                                lastProgress = now
                                s.progress("正在接收 Dex：${size / 1024} KiB")
                            }
                        }
                        pipe[0].checkError()
                        check(size >= 112) { "Dex 数据不完整" }
                    }
                    pipe[0].checkError()
                }
                s.progress("校验并去重 Dex")
                s.accepted = accept(s, file)
                if (s.accepted) s.progress("已接收 ${s.files} 个 Dex（重复文件已合并）")
                else s.progress("已跳过无效 Dex")
            } catch (error: Exception) {
                runCatching { pipe[0].closeWithError("Transfer failed") }
                // A host mapping may disappear while its pipe is being read. Discard only this
                // candidate; cancellation, disk errors and exhausted budgets still stop the session.
                if (error is java.io.IOException && error.message?.contains("Candidate mapping changed") == true) {
                    s.progress("已跳过变化中的 Dex，继续提取")
                } else fail(s, error.message?.take(200) ?: "Dex 传输中断")
            } finally {
                file.delete()
                runCatching { pipe[0].close() }
                synchronized(s) {
                    s.uploading = false; s.inputPipe = null
                    s.uploadCompletion.complete(Unit)
                }
                if (DumpSessions.current !== s) s.directory.deleteRecursively()
            }
        }
        return pipe[1]
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri) = "application/octet-stream"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
