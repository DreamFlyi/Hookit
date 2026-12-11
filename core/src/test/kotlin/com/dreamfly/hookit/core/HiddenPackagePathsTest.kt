package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class HiddenPackagePathsTest {
    private val packages = setOf("com.example.scene")

    @Test fun packageDirectoriesAnswerAbsentAcrossStorageLayouts() {
        for (path in listOf("/data/data/com.example.scene", "/data/user/0/com.example.scene/files/x",
            "/data/user_de/0/com.example.scene", "/data/app/~~abc/com.example.scene-xyz/base.apk",
            "/data/app/com.example.scene-2/base.apk", "/storage/emulated/0/Android/data/com.example.scene",
            "/storage/emulated/0/Android/obb/com.example.scene", "/sdcard/Android/data/com.example.scene/cache",
            "/storage/self/primary/Android/data/com.example.scene")) assertTrue(path, HiddenPackagePaths.matches(path, packages))
        for (path in listOf("/data/data/com.example.sceneholder", "/data/app/~~abc/com.example.other-1/base.apk",
            "/storage/emulated/0/Android/data/com.example.other", "/data/data/com.example", "relative/com.example.scene")) {
            assertFalse(path, HiddenPackagePaths.matches(path, packages))
        }
        assertFalse(HiddenPackagePaths.matches("/data/data/com.example.scene", emptyList()))
    }

    @Test fun ignorableCodePointsDoNotBypassMatching() {
        assertTrue(HiddenPackagePaths.matches("/sdcard/Android/data/com.example\u200B.scene", packages))
        assertTrue(HiddenPackagePaths.matches("/sdcard/Android/data\uFEFF/com.example.scene", packages))
        assertTrue(HiddenPackagePaths.matches("/data/data/com\u00AD.example.scene", packages))
        assertEquals("com.example.scene", HiddenPackagePaths.stripIgnorable("com.example\u200D.scene"))
    }

    @Test fun builtInRiskyCatalogIsWellFormedAndHiddenByDefault() {
        val risky = HardeningMarks.riskyPackages
        assertEquals(126, risky.size)
        assertTrue(risky.all { it.matches(GlobalStealthSettings.PACKAGE_NAME) })
        assertEquals(risky.size, HardeningMarks.riskyPackageGroups.sumOf { it.second.size })
        assertTrue(risky.containsAll(listOf("com.omarea.vtools", "moe.shizuku.privileged.api", "com.topjohnwu.magisk",
            "io.github.qauxv", "com.tsng.hidemyapplist", "org.lsposed.manager")))
        val byDefault = HardeningMarks.hiddenByDefault
        assertEquals(byDefault.size, byDefault.distinct().size)
        assertTrue(byDefault.containsAll(risky))
        assertTrue(byDefault.containsAll(HardeningMarks.packages))
        assertFalse(byDefault.contains("com.dreamfly.hookit.notes"))
    }

    @Test fun globalSettingsCarryHiddenPackagesThroughTheWire() {
        val settings = GlobalStealthSettings(hiddenPackages = linkedSetOf("com.example.b", "com.example.a"))
        assertEquals(settings, GlobalStealthCodec.decode(GlobalStealthCodec.encode(settings)))
        assertThrows(IllegalArgumentException::class.java) { settings.copy(hiddenPackages = setOf("bad name")).validate() }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(hiddenPackages = setOf("com.example..bad")).validate() }
        assertEquals(setOf("com.example.a"), StealthPolicy.of(AppStealth(), setOf("com.example.a")).hiddenPackages)
    }
}
