package com.dreamfly.hookit.runtime

import cn.wps.api.MerchandisesInfo
import cn.wps.api.Privilege
import cn.wps.api.PrivilegeListener
import cn.wpsx.module.communication.vas.service.IPrivilegeAssembly
import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.MethodQuery
import org.junit.Assert.*
import org.junit.Test

/** Exercises the runtime answers WPS reads without any host code. */
class WpsUnlockTest {
    private val loader = javaClass.classLoader!!
    private var failures = 0
    private fun unlock() = WpsUnlock(AppProfile("cn.wps.moffice_eng"), loader) { failures++ }

    private class RecordingCallback : IPrivilegeAssembly.IdentityCallback {
        var success: String? = null
        var failure: String? = null
        override fun onSucceed(value: String?) { success = value }
        override fun onFailed(message: String?) { failure = message }
    }

    @Test fun memberLevelsSkipTheHostLoginGate() {
        val result = unlock().invoke("wps-member-list", null, emptyArray()) { error("host must not run") }
        // `privilege_package` is what isPrivilegeMember() looks for; the level itself is the first entry.
        assertEquals(listOf("vip_pro_plus", "privilege_package"), result)
    }

    @Test fun forgedPrivilegeIsUsableAndNeverExpires() {
        val privilege = unlock().invoke("wps-cache", null, emptyArray()) { error("host") } as Privilege
        assertTrue(privilege.c)
        assertTrue(privilege.a - privilege.b > 0)
        assertEquals(4102416000000L, privilege.d)
        assertFalse(privilege.e)
    }

    @Test fun merchandiseTableCarriesAnUnexpiredProPlusSkuAndNotifies() {
        val listener = PrivilegeListener()
        val info = unlock().invoke("wps-merchandises", null, arrayOf("0", listener)) { error("host") } as MerchandisesInfo
        val sku = requireNotNull(info.b).single { it.a == "vip_pro_plus" }
        // `type` must be "vip": isLoginNotVipMember() only accepts vip / company_vip.
        assertEquals("vip", sku.b)
        assertEquals("WPS Pro+", sku.c)
        assertEquals(4102416000000L, sku.d)
        // The list must carry real Merchandise instances; the host casts every element it reads.
        assertEquals(MerchandisesInfo.Merchandise::class.java, info.b!!.first()::class.java)
        assertTrue(info.a > 0)
        assertSame(info, listener.succeeded)
    }

    @Test fun privilegeQueryAnswersEveryRequestedNameAndNotifies() {
        val listener = PrivilegeListener()
        val map = unlock().invoke("wps-privileges", null,
            arrayOf("0", arrayOf("pdf_to_word", "ocr"), listener, true)) { error("host") } as Map<*, *>
        assertEquals(setOf("pdf_to_word", "ocr"), map.keys)
        map.values.forEach { assertTrue((it as Privilege).c) }
        assertSame(map, listener.succeeded)
    }

    @Test fun asyncIdentityCallbackOnlyCallsOnSucceed() {
        val callback = RecordingCallback()
        unlock().invoke("wps-identity-callback", null, arrayOf(callback)) { error("host") }
        assertEquals("vip_pro_plus", callback.success)
        // IdentityCallback also has onFailed(String); the callback is resolved by name, never guessed.
        assertNull(callback.failure)
    }

    @Test fun internationalRightsListCoversBothProAndPremium() {
        val rights = unlock().invoke("wps-en-list", null, emptyArray()) { error("host") } as List<*>
        assertTrue(rights.contains("wps_pro_vip"))
        assertTrue(rights.contains("wps_premium_vip"))
        assertTrue(rights.contains("ai_slides_premium"))
        // Both mobile namespaces are required by local feature gates.
        assertTrue(rights.contains("wps_pro_vip_mobile") && rights.contains("wps_premium_vip_mobile"))
    }

    @Test fun unknownRulesNeverReplaceTheHostResult() {
        assertEquals("host", unlock().invoke("wps-unknown", null, emptyArray()) { "host" })
        assertEquals(0, failures)
    }

    @Test fun retiredDisplayRulesOnlyExecuteTheHostOnce() {
        for (id in listOf("wps-ui-account-label", "wps-ui-home-icon", "wps-ui-tangram-label", "wps-data-root", "wps-cache-data", "wps-identity")) {
            val args = arrayOf<Any?>("original", "userPrivilege")
            var calls = 0
            assertEquals("host", unlock().invoke(id, null, args) { calls++; "host" })
            assertEquals(1, calls)
            assertEquals("original", args[0])
        }
    }

    @Test fun anOriginalFailureIsNeverExecutedTwice() {
        var calls = 0
        val expected = IllegalStateException("host")
        val actual = assertThrows(IllegalStateException::class.java) {
            unlock().invoke("wps-unknown", null, emptyArray()) { calls++; throw expected }
        }
        assertSame(expected, actual)
        assertEquals(1, calls)
        assertEquals(0, failures)
    }

    @Test fun identityCallbackFailurePropagatesWithoutReplayingOrQuarantining() {
        val expected = IllegalStateException("host callback")
        var callbacks = 0
        var originals = 0
        val callback = object : IPrivilegeAssembly.IdentityCallback {
            override fun onSucceed(value: String?) { callbacks++; throw expected }
            override fun onFailed(message: String?) { fail("unexpected failure callback") }
        }
        val config = AppProfile("cn.wps.moffice_eng")
        val adapter = PresetHooks(config, loader) { failures++ }
        val rule = AppRule("wps-identity-callback", "identity", query = MethodQuery("", "", "void", emptyList()))
        repeat(2) {
            val actual = assertThrows(IllegalStateException::class.java) {
                adapter.invoke(rule, null, arrayOf(callback)) { originals++; null }
            }
            assertSame(expected, actual)
        }
        assertEquals(2, callbacks)
        assertEquals(0, originals)
        assertEquals(0, failures)
    }

    @Test fun incompatibleCallbackFallsBackBeforeDelivering() {
        var originals = 0
        val result = unlock().invoke("wps-identity-callback", null, arrayOf(Any())) { originals++; "host" }
        assertEquals("host", result)
        assertEquals(1, originals)
        assertEquals(1, failures)
    }
}
