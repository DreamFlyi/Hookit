package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class HardeningMarksCatalogTest {
    @Test fun reportCatalogRemainsCoveredInItsOriginalCategories() {
        assertEquals(124, reportCatalog.values.sumOf { it.size })
        assertEquals(reportCatalog.keys.toList(), HardeningMarks.riskyPackageGroups.map { it.first })
        val actual = HardeningMarks.riskyPackageGroups.toMap()
        for ((category, expected) in reportCatalog) {
            val packages = actual.getValue(category)
            assertTrue("$category missing ${expected.toSet() - packages.toSet()}", packages.containsAll(expected))
        }
        // Preserve the existing additions plus the two packages confirmed on the scan device:
        // the BetterVia module and MT Manager Plus (bin.mt.plus, UID 10325 in the report).
        assertEquals(reportCatalog.values.flatten().toSet() + setOf(
            "com.flass.layoutinspect", "me.yxp.qfun", REPORT_MODULE, "bin.mt.plus",
        ), HardeningMarks.riskyPackages.toSet())
    }

    @Test fun catalogEntriesStayUniqueWellFormedAndCaseSensitive() {
        val grouped = HardeningMarks.riskyPackageGroups.flatMap { it.second }
        assertEquals(128, grouped.size)
        assertEquals(grouped.size, grouped.toSet().size)
        assertEquals(HardeningMarks.packages.size, HardeningMarks.packages.toSet().size)
        val hidden = HardeningMarks.hiddenByDefault
        assertEquals(137, hidden.size)
        assertEquals(hidden.size, hidden.toSet().size)
        assertEquals(HardeningMarks.packages.toSet() + grouped.toSet(), hidden.toSet())
        for (pkg in hidden) assertTrue(pkg, pkg.matches(GlobalStealthSettings.PACKAGE_NAME))
        assertTrue(hidden.contains("Hook.JiuWu.Xp"))
        assertFalse(hidden.contains("hook.jiuwu.xp"))
        assertFalse(hidden.contains("com.jiguro.bettervia.companion"))
        assertFalse(hidden.contains("com.jiguro.BetterVia"))
    }

    @Test fun newlyBuiltInModuleUsesExactInputMatchingAndKeepsLegacySettingsReadable() {
        assertThrows(IllegalArgumentException::class.java) {
            GlobalStealthSettings.extraHiddenPackages(listOf(" $REPORT_MODULE "))
        }
        val distinctPackages = setOf("$REPORT_MODULE.companion", "com.jiguro.BetterVia")
        assertEquals(distinctPackages, GlobalStealthSettings.extraHiddenPackages(distinctPackages))
        val legacy = GlobalStealthSettings(hiddenPackages = setOf(REPORT_MODULE, "com.example.privateapp"))
        assertEquals(legacy, GlobalStealthCodec.decode(GlobalStealthCodec.encode(legacy)))
    }

    @Test fun newlyBuiltInModuleIsCoveredByDefaultPackagePaths() {
        val hidden = HardeningMarks.hiddenByDefault
        for (path in listOf("/data/data/$REPORT_MODULE/files", "/data/user/0/$REPORT_MODULE",
            "/data/app/~~random/$REPORT_MODULE-suffix/base.apk",
            "/storage/emulated/0/Android/data/com.jiguro.better\u200Bvia")) {
            assertTrue(path, HiddenPackagePaths.matches(path, hidden))
        }
        for (path in listOf("/data/data/$REPORT_MODULE.companion", "/data/data/com.jiguro.BetterVia")) {
            assertFalse(path, HiddenPackagePaths.matches(path, hidden))
        }
    }

    companion object {
        private const val REPORT_MODULE = "com.jiguro.bettervia"

        // Frozen package-only facts from the 2026-12-25 report's 124-target, 12-category catalog.
        // Keep this fixture local: running the regression must not need the report or reference checkout.
        private val reportCatalog = linkedMapOf(
            "Hook 框架" to listOf(
                "org.lsposed.manager", "org.lsposed.lspatch", "de.robv.android.xposed.installer",
                "io.github.vvb2060.magisk", "com.topjohnwu.magisk", "me.weishu.exp",
                "me.simpleHook", "top.hookvip.pro", "Hook.JiuWu.Xp", "com.bug.hookvip", "lin.xposed",
            ),
            "应用隐藏" to listOf(
                "com.tsng.hidemyapplist", "org.frknkrc44.hma_oss", "com.tsng.pzyhrx.hma",
                "com.topmiaohan.hidebllist", "zako.zako.zako",
            ),
            "Root 工具" to listOf(
                "eu.chainfire.supersu", "com.noshufou.android.su", "com.koushikdutta.superuser",
                "com.thirdparty.superuser", "com.yellowes.su", "com.kingroot.kinguser", "com.kingo.root",
                "com.smedialink.oneclickroot", "me.weishu.kernelsu", "com.rifsxd.ksunext",
                "io.github.a13e300.ksuwebui", "com.sukisu.ultra", "com.resukisu.resukisu",
                "com.linux.permissionmanager", "me.bmax.apatch", "com.rootmynothing.app",
                "dev.busung.s25uroot", "com.alex193a.rootmypixel",
            ),
            "位置模拟" to listOf("com.lerist.fakelocation", "com.zhufucyd.motion_emulator"),
            "破解与修改" to listOf(
                "com.cshlolss.vipkill", "com.modify.installer", "lucky.patcher", "com.chelpus.lackypatch",
                "com.android.vending.billing.InAppBillingService.LUCK", "ru.maximoff.apktool", "bin.mt.termex",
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
            "冻结与后台" to listOf("nep.timeline.freezer", "cn.myflv.noactive", "web1n.stopapp"),
            "终端与开发" to listOf("com.termux", "com.didjdk.adbhelper"),
            "其他" to listOf(
                "me.bingyue.IceCore", "o.dyoo", "com.demo.serendipity", "me.teble.xposed.autodaily",
                "moe.fuqiuluo.portal", "com.github.tianma8023.xposed.smscode", "xzr.hkf", "xzr.konabess",
                "com.xayah.databackup.foss", "com.byyoung.setting", "com.junge.algorithmAidePro",
                "tmgp.atlas.toolbox", "com.wn.app.np", "top.bienvenido.saas.i18n", "com.syyf.quickpay",
                "tornaco.apps.shortx.ext", "com.mio.kitchen", "eu.faircode.xlua", "com.dna.tools",
                "cn.myflv.monitor.noactive", "com.yuanwofei.cardemulator.pro", "com.suqi8.oshin", "me.hd.wauxv",
                "have.fun", "miko.client", "com.kooritea.fcmfix", "com.twifucker.hachidori",
                "com.luckyzyx.luckytool", "cn.lyric.getter", "com.parallelc.micts", "me.plusne",
                "com.hchen.appretention", "com.hchen.switchfreeform", "cn.aodlyric.xiaowine",
                "nep.timeline.re_telegram", "com.fuck.android.rimet", "cn.kwaiching.hook", "cn.android.x",
                "cc.aoeiuv020.iamnotdisabled.hook", "vn.kwaiching.tao", "com.nnnen.plusne", "one.yufz.hmspush",
                "cn.fuckhome.xiaowine", "com.fankes.tsbattery", "com.rkg.IAMRKG", "com.ddm.qute",
                "kk.dk.anqu", "com.qq.qcxm", "com.wei.vip", "dknb.con", "dknb.coo8", "com.tencent.jingshi",
                "com.tencent.JYNB", "com.apocalua.run", "io.github.Retmon403.oppotheme",
                "com.fankes.enforcehighrefreshrate", "es.chiteroman.bootloaderspoofer", "com.hchai.rescueplan",
            ),
        )
    }
}
