package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class HiddenPackageInputTest {
    @Test fun customPackagesAreTrimmedAndDeduplicated() {
        assertEquals(setOf("com.example.privateapp"), GlobalStealthSettings.extraHiddenPackages(
            listOf(" com.example.privateapp ", "", "com.example.privateapp")))
    }

    @Test fun everyBuiltInPackageIsRejectedBeforeSaving() {
        for (pkg in HardeningMarks.hiddenByDefault) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                GlobalStealthSettings.extraHiddenPackages(listOf("com.example.privateapp", " $pkg "))
            }
            assertTrue(error.message.orEmpty().contains(pkg))
        }
    }

    @Test fun matchingUsesWholeCaseSensitivePackageNames() {
        assertEquals(setOf("org.lsposed.manager.backup"),
            GlobalStealthSettings.extraHiddenPackages(listOf("org.lsposed.manager.backup")))
        assertEquals(setOf("com.example.MixedCase"),
            GlobalStealthSettings.extraHiddenPackages(listOf("com.example.MixedCase")))
    }

    @Test fun invalidAndOversizedListsStillFail() {
        for (input in listOf(listOf("invalid"), listOf("com.example.*"), (0..256).map { "com.example.app$it" })) {
            assertThrows(IllegalArgumentException::class.java) { GlobalStealthSettings.extraHiddenPackages(input) }
        }
    }

    @Test fun legacyDuplicateConfigurationsRemainReadable() {
        val legacy = GlobalStealthSettings(hiddenPackages = setOf("org.lsposed.manager", "com.example.privateapp"))
        assertEquals(legacy, GlobalStealthCodec.decode(GlobalStealthCodec.encode(legacy)))
    }
}
