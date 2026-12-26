package com.dreamfly.hookit.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64

/**
 * Anti-forensics switches for the host process.
 *
 * Three groups live here:
 *  - `proactive = false`: opt-in reductions of Hookit's own trace (diagnostics, thread names,
 *    files and `/proc` reads). Each one carries a functional cost, so they stay off.
 *  - `proactive = true`: known Java detection entry points, enabled by default.
 *  - `native = true`: optional libc/linker hooks through the framework's native API.
 */
enum class StealthFeature(val title: String, val description: String, val proactive: Boolean = false,
    val native: Boolean = false) {
    HIDE_TRAFFIC("减少日志记录",
        "关闭目标应用中的 Hook 日志"),
    HIDDEN_THREADS("隐藏线程名称",
        "伪装 Hookit 工作线程名称"),
    NO_FILE_TRACE("减少临时文件",
        "不向目标应用的私有目录写入模块缓存或解压库文件"),
    MINIMAL_PROC("减少内存信息读取",
        "关闭内存映射扫描和 ROOT 提取回退，可能导致 Dex Dump不完整"),
    HIDE_ROOT_FILES("特征文件隐藏",
        "Java File Api Hook", proactive = true),
    HIDE_HOOK_PACKAGES("隐藏模块与框架应用",
        "隐藏模块、框架及自定义应用的包名查询、安装目录与 Android/data 残留", proactive = true),
    FILTER_STACK_TRACE("过滤堆栈中的框架帧",
        "从应用读取的堆栈中移除模块、LSPosed/LSPlant 生成类与框架条目，保留应用自身的帧", proactive = true),
    FILTER_PROC_MAPS("隐藏内存列表中的框架信息",
        "从 Java 层读取的本进程 maps/smaps 中隐藏模块与框架映射", proactive = true),
    FILTER_CLASS_LOADER_COUNTS("隐藏模块类加载器统计",
        "在 VMDebug 的实例枚举与计数中排除模块加载器，不改动 ART 内部链表"),
    BLOCK_HOOK_PROBES("拦截环境检测",
        "隐藏 Java 调试状态，阻止su探测", proactive = true),
    NATIVE_FILE_PROBES("底层特征文件隐藏",
        "改写已加载库的导入表，隐藏特征文件与 fd 列表；libc 自身入口与字节保持原样", native = true),
    NATIVE_PROC_MAPS("底层内存列表过滤",
        "向读取 maps/smaps 的库隐藏框架映射，可执行段标记为 ART JIT 区并合并 inline hook 碎片", native = true),
    NATIVE_LIBRARY_LIST("底层库列表过滤",
        "从 dl_iterate_phdr 的已加载库列表中隐藏模块和框架库", native = true);


    companion object {
        private val retired = setOf("JITTERED_INSTALL", "PACKER_PROBES")
        val maxWireFeatures get() = entries.size + retired.size
        /** Ignore only recognized retired switches; unknown names still fail validation. */
        fun fromWire(name: String): StealthFeature? = if (name in retired) null else valueOf(name)
        /** Default selection; users can exclude incompatible hosts or disable individual features. */
        val proactiveDefaults: Set<StealthFeature> = entries.filter { it.proactive }.toSet()
        /** Optional Java hooks must participate in reconciliation without becoming defaults. */
        val javaHookFeatures: Set<StealthFeature> = proactiveDefaults + FILTER_CLASS_LOADER_COUNTS
    }
}

/** The user's selection for one app. Immutable, so it travels safely inside [AppProfile]. */
data class AppStealth(val features: Set<StealthFeature> = emptySet()) {
    fun enabled(feature: StealthFeature) = feature in features
    fun toggle(feature: StealthFeature, on: Boolean) = copy(features = if (on) features + feature else features - feature)
    fun validate() = require(features.size <= StealthFeature.entries.size)
}

/**
 * Global stealth controls.
 *
 * [allApps] decides the default reach: when true (the default) every scoped application receives
 * [features] unless it is named in [blacklist], which then reads as an exclusion list. The
 * default is opt-in: only apps selected in [blacklist] are covered.
 */
data class GlobalStealthSettings(
    val features: Set<StealthFeature> = StealthFeature.proactiveDefaults,
    val blacklist: Set<String> = emptySet(),
    val allApps: Boolean = false,
    /** Extra packages hidden by HIDE_HOOK_PACKAGES: queries, install directories and shared-storage residue. */
    val hiddenPackages: Set<String> = emptySet(),
) {
    fun validate() {
        require(features.size <= StealthFeature.entries.size)
        require(blacklist.size <= 512 && blacklist.all { it.matches(PACKAGE_NAME) })
        require(hiddenPackages.size <= 256 && hiddenPackages.all { it.matches(PACKAGE_NAME) }) { "隐藏应用的包名无效或过多" }
    }

    fun appliesTo(packageName: String) = if (allApps) packageName !in blacklist else packageName in blacklist
    fun toggle(feature: StealthFeature, on: Boolean) =
        copy(features = if (on) features + feature else features - feature)
    fun togglePackage(packageName: String, on: Boolean) = copy(
        blacklist = if (allApps) {
            if (on) blacklist - packageName else blacklist + packageName
        } else {
            if (on) blacklist + packageName else blacklist - packageName
        })
    fun appStealth(packageName: String) = AppStealth(if (appliesTo(packageName)) features else emptySet())

    companion object {
        val PACKAGE_NAME = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")
        /** Validate manager input without rejecting legacy configurations during decode. */
        fun extraHiddenPackages(packages: Collection<String>): Set<String> {
            val next = packages.map(String::trim).filter(String::isNotEmpty).toSet()
            require(next.size <= 256 && next.all { it.matches(PACKAGE_NAME) }) { "包名格式无效或超过 256 个" }
            val builtIn = next.intersect(HardeningMarks.hiddenByDefault.toSet())
            require(builtIn.isEmpty()) { "内置名单已覆盖，无需重复添加：" + builtIn.joinToString(limit = 8) }
            return next
        }
        /** True when [packageName] would receive [feature] under this policy. */
        fun covers(settings: GlobalStealthSettings, packageName: String, feature: StealthFeature) =
            settings.appliesTo(packageName) && feature in settings.features
    }
}

/**
 * Small checksummed transport used by the manager for the global setting stored in preferences.
 * Version 2 added [GlobalStealthSettings.allApps]; version 1 payloads decode as opt-in so an
 * upgrade never silently starts applying hooks to applications the user never selected.
 */
object GlobalStealthCodec {
    private const val VERSION = 3
    private const val MAX_SIZE = 32768

    fun encode(settings: GlobalStealthSettings): String {
        settings.validate()
        val bytes = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(VERSION)
                data.writeInt(settings.features.size)
                settings.features.sortedBy(StealthFeature::ordinal).forEach { data.writeUTF(it.name) }
                data.writeBoolean(settings.allApps)
                data.writeInt(settings.blacklist.size)
                settings.blacklist.sorted().forEach(data::writeUTF)
                data.writeInt(settings.hiddenPackages.size)
                settings.hiddenPackages.sorted().forEach(data::writeUTF)
            }
        }.toByteArray()
        return (SnapshotCodec.sha256(bytes) + ":" + Base64.getEncoder().encodeToString(bytes)).also {
            require(it.length <= MAX_SIZE)
        }
    }

    fun decode(encoded: String): GlobalStealthSettings {
        require(encoded.length in 66..MAX_SIZE && encoded[64] == ':') { "隐蔽性配置格式无效" }
        val bytes = Base64.getDecoder().decode(encoded.substring(65))
        require(SnapshotCodec.sha256(bytes) == encoded.substring(0, 64)) { "隐蔽性配置校验失败" }
        return DataInputStream(ByteArrayInputStream(bytes)).use { data ->
            val version = data.readInt()
            require(version in 1..VERSION) { "未知隐蔽性配置版本" }
            val features = LinkedHashSet<StealthFeature>()
            repeat(data.readInt().also { require(it in 0..StealthFeature.maxWireFeatures) }) {
                StealthFeature.fromWire(data.readUTF())?.let(features::add)
            }
            val allApps = if (version >= 2) data.readBoolean() else false
            val blacklist = LinkedHashSet<String>()
            repeat(data.readInt().also { require(it in 0..512) }) {
                val packageName = data.readUTF()
                require(packageName.matches(GlobalStealthSettings.PACKAGE_NAME))
                blacklist += packageName
            }
            val hidden = LinkedHashSet<String>()
            if (version >= 3) repeat(data.readInt().also { require(it in 0..256) }) {
                hidden += data.readUTF()
            }
            require(data.available() == 0) { "隐蔽性配置含多余数据" }
            GlobalStealthSettings(features, blacklist, allApps, hidden).also(GlobalStealthSettings::validate)
        }
    }
}

/** Resolved per-process switches. Cheap to build and safe to read from any thread. */
data class StealthPolicy(val features: Set<StealthFeature> = emptySet(),
    val hiddenPackages: Set<String> = emptySet()) {
    val quiet get() = StealthFeature.HIDE_TRAFFIC in features
    val hiddenThreads get() = StealthFeature.HIDDEN_THREADS in features
    val noFileTrace get() = StealthFeature.NO_FILE_TRACE in features
    val minimalProc get() = StealthFeature.MINIMAL_PROC in features
    val hideRootFiles get() = StealthFeature.HIDE_ROOT_FILES in features
    val hideHookPackages get() = StealthFeature.HIDE_HOOK_PACKAGES in features
    val filterStackTrace get() = StealthFeature.FILTER_STACK_TRACE in features
    val filterProcMaps get() = StealthFeature.FILTER_PROC_MAPS in features
    val blockHookProbes get() = StealthFeature.BLOCK_HOOK_PROBES in features
    val filterClassLoaderCounts get() = StealthFeature.FILTER_CLASS_LOADER_COUNTS in features
    /** Wire-independent JNI mask, kept in sync with native_policy.h. */
    val nativeMask get() =
        (if (StealthFeature.NATIVE_FILE_PROBES in features) 1 else 0) or
        (if (StealthFeature.NATIVE_PROC_MAPS in features) 2 else 0) or
        (if (StealthFeature.NATIVE_LIBRARY_LIST in features) 4 else 0)
    /** True when any Java or native hardening is selected. */
    val hardening get() = hideRootFiles || hideHookPackages || filterStackTrace || filterProcMaps ||
        blockHookProbes || filterClassLoaderCounts || nativeMask != 0
    companion object {
        val OFF = StealthPolicy()
        fun of(stealth: AppStealth, hiddenPackages: Set<String> = emptySet()) = StealthPolicy(stealth.features, hiddenPackages)
    }
}

/**
 * Stable, non-identifying aliases used while [StealthFeature.HIDDEN_THREADS] is active.
 * Derived from a per-process salt so two host processes never share an ambiguous name, while
 * dropping every marker that a packer rule could match on.
 */
object AliasNames {
    /** Frozen at first use so names stay consistent for the lifetime of the process. */
    private val salt by lazy { java.util.concurrent.ThreadLocalRandom.current().nextInt(100, 999) }
    @Volatile private var aliased = false
    @Volatile private var libraryAliased = false
    fun enable(threads: Boolean = true, library: Boolean = false) {
        if (threads) aliased = true
        if (library) libraryAliased = true
    }
    fun thread(name: String): String = if (!aliased) name else when {
        name.startsWith("Hookit-dump-poll") -> "pool-$salt-thread-1"
        name.startsWith("Hookit-dump-ui") -> "pool-$salt-thread-2"
        name.startsWith("Hookit-dump-prepare") -> "pool-$salt-thread-3"
        name.startsWith("Hookit-dump-invoke") -> "pool-$salt-thread-7"
        name.startsWith("Hookit-extract-timeout") -> "pool-$salt-thread-8"
        name.startsWith("Hookit-dump") -> "pool-$salt-thread-4"
        name.startsWith("Hookit-rules") -> "pool-$salt-thread-5"
        name.startsWith("Hookit-logs") -> "pool-$salt-thread-6"
        else -> name
    }
    /** Name of the file the native reader is extracted to when the APK path cannot be loaded. */
    fun library(): String = if (libraryAliased) "libimgmap.so" else "libhookit.so"
}

/**
 * Marker vocabulary shared by the proactive bypasses and by the runtime hooks that install them.
 * Kept in `core` so the manager can show the same list in the settings UI.
 */
object HardeningMarks {
    val paths = listOf(
        "/su", "/sbin/su", "/system/su", "/system/bin/su", "/system/sbin/su", "/system/xbin/su",
        "/system/bin/.ext/.su", "/system/usr/we-need-root/su", "/vendor/bin/su", "/debug_ramdisk/su",
        "/system/app/Superuser.apk", "/system/app/SuperSU", "/sbin/.magisk", "/system/etc/init.d/99SuperSUDaemon",
        "/data/adb/magisk", "/data/adb/modules", "/data/adb/ksu", "/data/adb/ap",
        "/system/xbin/busybox", "/system/bin/busybox", "/data/local/tmp/frida-server",
        "/data/local/tmp/re.frida.server",
    )
    val packages = listOf(
        "de.robv.android.xposed", "de.robv.android.xposed.installer", "org.lsposed.manager",
        "org.lsposed.lspd", "com.solohsu.android.edxp.manager", "org.meowcat.edxposed.manager",
        "com.dreamfly.hookit", "io.github.lsposed.manager", "top.canyie.dreamland.manager",
        "com.elderdrivers.riru.edxp.manager", "org.lsposed.npatch",
    )
    /**
     * Apps that hooking, root and concealment detectors look for, grouped the way their catalogs
     * are grouped, plus module packages confirmed in device reports. HIDE_HOOK_PACKAGES hides
     * them by default; the host's own package is always removed from the set by the runtime.
     */
    val riskyPackageGroups: List<Pair<String, List<String>>> = listOf(
        "Hook 框架" to listOf(
            "org.lsposed.manager", "org.lsposed.lspatch", "de.robv.android.xposed.installer",
            "io.github.vvb2060.magisk", "com.topjohnwu.magisk", "me.weishu.exp",
            "me.simpleHook", "top.hookvip.pro", "Hook.JiuWu.Xp",
            "com.bug.hookvip", "lin.xposed",
        ),
        "应用隐藏" to listOf(
            "com.tsng.hidemyapplist", "org.frknkrc44.hma_oss", "com.tsng.pzyhrx.hma",
            "com.topmiaohan.hidebllist", "zako.zako.zako",
        ),
        "Root 工具" to listOf(
            "eu.chainfire.supersu", "com.noshufou.android.su", "com.koushikdutta.superuser",
            "com.thirdparty.superuser", "com.yellowes.su", "com.kingroot.kinguser",
            "com.kingo.root", "com.smedialink.oneclickroot", "me.weishu.kernelsu",
            "com.rifsxd.ksunext", "io.github.a13e300.ksuwebui", "com.sukisu.ultra",
            "com.resukisu.resukisu", "com.linux.permissionmanager", "me.bmax.apatch",
            "com.rootmynothing.app", "dev.busung.s25uroot", "com.alex193a.rootmypixel",
        ),
        "位置模拟" to listOf(
            "com.lerist.fakelocation", "com.zhufucyd.motion_emulator",
        ),
        "破解与修改" to listOf(
            "com.cshlolss.vipkill", "com.modify.installer", "lucky.patcher",
            "com.chelpus.lackypatch", "com.android.vending.billing.InAppBillingService.LUCK", "ru.maximoff.apktool",
            "bin.mt.termex", "bin.mt.plus",
        ),
        "QQ / 微信模块" to listOf(
            "io.github.qauxv", "com.fkzhang.wechatxposed", "me.iacn.biliroaming",
            "com.padi.hook.hookqq", "top.sacz.timtool",
        ),
        "系统修改" to listOf(
            "com.sevtinge.hyperceiler", "github.tornaco.android.thanos", "tornaco.apps.shortx",
            "com.omarea.vtools", "name.monwf.customiuizer", "com.coderstory.toolkit",
        ),
        "设备码修改" to listOf(
            "com.silverlab.app.deviceidchanger.free", "com.houvven.guise", "com.houvven.impad",
        ),
        "隐私绕过" to listOf(
            "cn.geektang.privacyspace", "moe.shizuku.privileged.api", "me.gm.cleaner",
            "moe.shizuku.redirectstorage",
        ),
        "冻结与后台" to listOf(
            "nep.timeline.freezer", "cn.myflv.noactive", "web1n.stopapp",
        ),
        "终端与开发" to listOf(
            "com.termux", "com.didjdk.adbhelper",
        ),
        "其他" to listOf(
            "me.bingyue.IceCore", "o.dyoo", "com.demo.serendipity",
            "me.teble.xposed.autodaily", "moe.fuqiuluo.portal", "com.github.tianma8023.xposed.smscode",
            "xzr.hkf", "xzr.konabess", "com.xayah.databackup.foss",
            "com.byyoung.setting", "com.junge.algorithmAidePro", "tmgp.atlas.toolbox",
            "com.wn.app.np", "top.bienvenido.saas.i18n", "com.syyf.quickpay",
            "tornaco.apps.shortx.ext", "com.mio.kitchen", "eu.faircode.xlua",
            "com.dna.tools", "cn.myflv.monitor.noactive", "com.yuanwofei.cardemulator.pro",
            "com.suqi8.oshin", "me.hd.wauxv", "have.fun",
            "miko.client", "com.kooritea.fcmfix", "com.twifucker.hachidori",
            "com.luckyzyx.luckytool", "cn.lyric.getter", "com.parallelc.micts",
            "me.plusne", "com.hchen.appretention", "com.hchen.switchfreeform",
            "cn.aodlyric.xiaowine", "nep.timeline.re_telegram", "com.fuck.android.rimet",
            "cn.kwaiching.hook", "cn.android.x", "cc.aoeiuv020.iamnotdisabled.hook",
            "vn.kwaiching.tao", "com.nnnen.plusne", "one.yufz.hmspush",
            "cn.fuckhome.xiaowine", "com.fankes.tsbattery", "com.rkg.IAMRKG",
            "com.ddm.qute", "kk.dk.anqu", "com.qq.qcxm",
            "com.wei.vip", "dknb.con", "dknb.coo8",
            "com.tencent.jingshi", "com.tencent.JYNB", "com.apocalua.run",
            "io.github.Retmon403.oppotheme", "com.fankes.enforcehighrefreshrate", "es.chiteroman.bootloaderspoofer",
            "com.hchai.rescueplan", "com.flass.layoutinspect", "me.yxp.qfun",
            // Reported as an Xposed module in the 2026-12-25 scan, outside its 124-app catalog.
            "com.jiguro.bettervia",
        ),
    )
    val riskyPackages: List<String> = riskyPackageGroups.flatMap { it.second }.distinct()
    /** Everything the package and filesystem views hide unless the user narrows it. */
    val hiddenByDefault: List<String> = (packages + riskyPackages).distinct()
    val stackMarkers = listOf("hookit", "xposed", "lsposed", "yukihook", "dexkit", "edxposed", "dreamland")
    val procMarkers = listOf("hookit", "xposed", "lsposed", "lspd", "lsphooker", "yukihook", "dexkit", "frida", "gadget",
        "magisk", "riru", "zygisk", "kernelsu", "apatch")
}
