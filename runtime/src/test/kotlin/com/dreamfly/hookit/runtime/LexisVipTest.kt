package com.dreamfly.hookit.runtime

import cn.com.langeasy.LangEasyLexis.bean.Privileges
import com.dreamfly.hookit.core.AppProfile
import org.junit.Assert.*
import org.junit.Test

/** Verifies the two non-trivial answers of the unpacked-host membership chain. */
class LexisVipTest {
    private val loader = javaClass.classLoader!!
    private var failures = 0
    private fun vip() = LexisVip(AppProfile("cn.com.langeasy.LangEasyLexis"), loader) { failures++ }

    @Test fun productUserTypeIsNoLongerRewritten() {
        // Forcing 0 → 1 moved the 真题/近义 readers onto a purchased branch whose payload still
        // comes from the server, which is what left those panels intermittently empty.
        assertEquals(0, vip().invoke("lexis-product-user-type", arrayOf(1)) { 0 })
        assertEquals(5, vip().invoke("lexis-product-user-type", arrayOf(1)) { 5 })
    }

    @Test fun forgedPrivilegeIsAStableInstance() {
        val subject = vip()
        val first = subject.invoke("lexis-privileges-bbvip", emptyArray()) { null }
        val second = subject.invoke("lexis-privileges-bbvip", emptyArray()) { null }
        assertSame(first, second)
    }

    @Test fun missingPrivilegeObjectIsFilledWithALifetimeOne() {
        val forged = vip().invoke("lexis-privileges-bbvip", emptyArray()) { null } as Privileges.Privilege
        assertEquals(4102416000000L, forged.getExpireDate())
        assertTrue(forged.isGranted())
        assertFalse(forged.isTrial())
        assertEquals(1, forged.getUserType())
        assertEquals(0, failures)
    }

    @Test fun hostPrivilegeObjectIsPassedThrough() {
        val host = Privileges.Privilege()
        assertSame(host, vip().invoke("lexis-privileges-bbvip", emptyArray()) { host })
    }

    @Test fun onlyTheNotLegalVerdictSkipsTheHostWhileAccountExpiryReachesIt() {
        // 30175 RESULT_NOT_LEGAL is a statement, not a session problem: the host path (which clears the
        // session and blocks with a dialog) must not run.
        var notLegalRan = false
        assertNull(vip().invoke("lexis-tamper-dialog", arrayOf(30175, "msg")) { notLegalRan = true; null })
        assertFalse("host session cleanup must not run for 30175", notLegalRan)
        // 30104 RESULT_ACCOUNT_EXPIRE2 means the server already rejected the session. Swallowing it only
        // fakes a login while every online request keeps failing, so the host has to handle it.
        for (code in listOf(30104, 30176, 30102, 30108, 30109)) {
            var ran = false
            vip().invoke("lexis-tamper-dialog", arrayOf(code, "msg")) { ran = true; "host" }
            assertTrue("host answer dropped for $code", ran)
        }
    }

    @Test fun unrelatedIdsNeverReplaceTheHostResult() {
        assertEquals("host", vip().invoke("lexis-unknown", emptyArray()) { "host" })
    }

    @Test fun hostFailuresPropagateWithoutRetryingOrReportingAnAdapterFailure() {
        for (id in listOf("lexis-product-user-type", "lexis-privileges-bbvip", "lexis-unknown")) {
            var calls = 0
            val expected = IllegalStateException("host failure")
            val actual = assertThrows(IllegalStateException::class.java) {
                vip().invoke(id, emptyArray()) { calls++; throw expected }
            }
            assertSame(expected, actual)
            assertEquals(1, calls)
        }
        assertEquals(0, failures)
    }

    @Test fun failedPrivilegeAdaptationReusesTheOriginalNullResult() {
        val missingTypes = object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith("cn.com.langeasy.LangEasyLexis.bean.")) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        val vip = LexisVip(AppProfile("cn.com.langeasy.LangEasyLexis"), missingTypes) { failures++ }
        var calls = 0
        assertNull(vip.invoke("lexis-privileges-bbvip", emptyArray()) { calls++; null })
        assertEquals(1, calls)
        assertEquals(1, failures)
    }
}
