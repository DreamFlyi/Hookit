package com.dreamfly.hookit.ui

import org.junit.Assert.*
import org.junit.Test

class DestinationTest {
    @Test fun nestedPagesReturnToTheirOwner() {
        assertEquals(Destination.CUSTOM_RULES, Destination.RULE.parent)
        assertEquals(Destination.CUSTOM_APP, Destination.CUSTOM_RULES.parent)
        assertEquals(Destination.CUSTOM_RULES, Destination.CUSTOM_LOGS.backTarget("example-rule"))
        assertEquals(Destination.CUSTOM_APP, Destination.CUSTOM_LOGS.backTarget(null))
        assertEquals(Destination.CUSTOM_APP, Destination.ADVANCED.parent)
        assertEquals(Destination.CUSTOM_APP, Destination.EXTENSIONS.parent)
        assertEquals(Destination.EXTENSIONS, Destination.EXTENSION_LOGS.parent)
        assertEquals(Destination.EXTENSIONS, Destination.PATCH_ENTRIES.parent)
        assertEquals(Destination.APP, Destination.APP_ADVANCED.parent)
        assertEquals(Destination.ABOUT, Destination.COMPONENTS.parent)
        assertNull(Destination.LOGS.parent)
    }

    @Test fun transitionDepthKeepsEachDetailAboveItsReturningParent() {
        assertEquals(1, Destination.CUSTOM_APP.detailDepth(null))
        assertEquals(2, Destination.CUSTOM_RULES.detailDepth(null))
        assertEquals(3, Destination.CUSTOM_LOGS.detailDepth("example-rule"))
        assertEquals(2, Destination.CUSTOM_LOGS.detailDepth(null))
        assertEquals(3, Destination.EXTENSION_LOGS.detailDepth(null))
    }

    @Test fun appSettingsAreScopedToTheirPackage() {
        listOf(Destination.APP, Destination.CUSTOM_APP, Destination.CUSTOM_RULES, Destination.ADVANCED, Destination.APP_ADVANCED,
            Destination.EXTENSIONS, Destination.EXTENSION_LOGS, Destination.PATCH_ENTRIES).forEach {
            assertNotEquals(it.stateKey("example.one", 0), it.stateKey("example.two", 0))
        }
    }

    @Test fun separateRuleSessionsHaveSeparateState() {
        assertNotEquals(Destination.RULE.stateKey("example.one", 1), Destination.RULE.stateKey("example.one", 2))
        listOf(Destination.APP_ADVANCED, Destination.ADVANCED).forEach { page ->
            assertNotEquals(page.stateKey("example.one", 1), page.stateKey("example.one", 2))
        }
        assertTrue(Destination.RULE.transientEditor)
        assertTrue(Destination.APP_ADVANCED.transientEditor)
        assertFalse(Destination.CUSTOM.transientEditor)
    }

    @Test fun onlyAppRoutesKeepPackageBoundState() {
        for (page in Destination.entries) {
            assertEquals(page.stateKey("pkg.a", 1) != page.stateKey("pkg.b", 1), page.scopedToApp)
        }
    }

    @Test fun tabDestinationsAreStable() {
        assertEquals(listOf(Destination.HOME, Destination.PRESETS, Destination.CUSTOM, Destination.SETTINGS),
            (0..3).map(Destination::tab))
        assertEquals(Destination.HOME, Destination.tab(-1))
    }
}
