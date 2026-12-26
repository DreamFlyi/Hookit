package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.*
import com.x.urt.items.post.Action
import com.x.urt.items.post.PostModel
import host.social.Component
import host.social.Context
import host.social.Element
import host.social.Path
import org.junit.Assert.*
import org.junit.Test

class SocialPresetHooksTest {
    private val loader = javaClass.classLoader!!
    private fun xHooks() = SocialPresetHooks(AppProfile(SocialPresets.X), loader) { error("unexpected failure") }
    @Test fun promotedClassifierPreservesOrganicAndHandlesCyclicActionGraphs() {
        val hooks = xHooks()
        assertEquals(SocialContentPolicy.Post.PROMOTED, hooks.post(PostModel("promoted-tweet-123")))
        assertEquals(SocialContentPolicy.Post.ORGANIC, hooks.post(PostModel("tweet-123", body = "PromotedDismissAd")))
        val action = Action("PromotedReportAd").also { it.next = it }
        assertEquals(SocialContentPolicy.Post.PROMOTED, hooks.post(PostModel("unknown", action)))
        assertEquals(SocialContentPolicy.Post.UNKNOWN, hooks.post("promoted-tweet-123"))
    }
    @Test fun listCopyDoesNotMutateInputOrDropPagingObjects() {
        val hooks = xHooks()
        val cursor = Any()
        val input = listOf("tweet-1", "promoted-tweet-2", cursor)
        val copy = hooks.listCopy(input, List::class.java, listOf(input[0], cursor)) as List<*>
        assertEquals(3, input.size)
        assertEquals(2, copy.size)
        assertSame(cursor, copy[1])
        assertNull(hooks.listCopy(input, Set::class.java, copy))
    }
    private fun componentRule() = SocialPresets.entries.last().rules.first { it.id == SocialPresets.YT_ADS }.copy(
        descriptor = "Lhost/social/Parser;->parse(Lhost/social/Context;Lhost/social/Path;IIII)Lhost/social/Component;\nfactory=Lhost/social/EmptyFactory;->create(Lhost/social/Context;)Lhost/social/Wrapper;")
    @Test fun componentReplacementCallsOriginalOnceAndHonorsDisable() {
        val rule = componentRule()
        val hooks = SocialPresetHooks(AppProfile(SocialPresets.YOUTUBE, rules = listOf(rule)), loader) { error("unexpected failure") }
        val args = arrayOf<Any?>(Context(), Path(StringBuilder("full_width_square_image_layout.eml|id|CellType|")), 0, 0, 0, 0)
        var calls = 0
        val original = Component("original")
        val result = hooks.invoke(rule, null, args) { calls++; original } as Component
        assertEquals("empty", result.value)
        assertEquals(1, calls)
        hooks.disable()
        assertSame(original, hooks.invoke(rule, null, args) { calls++; original })
        assertEquals(2, calls)
    }
    @Test fun missingFactoryFallsBackWithoutRepeatingOriginalAndHostExceptionsStayIntact() {
        val rule = componentRule().copy(descriptor = componentRule().descriptor!!.substringBefore('\n'))
        var failures = 0
        var calls = 0
        val hooks = SocialPresetHooks(AppProfile(SocialPresets.YOUTUBE, rules = listOf(rule)), loader) { failures++ }
        val original = Component("original")
        val result = HookRecovery.invoke({ calls++; original }, { failures++ }) { proceed ->
            hooks.invoke(rule, null, arrayOf(Context(), Path(StringBuilder("product_item.eml|id|")), 0, 0, 0, 0), proceed)
        }
        assertSame(original, result)
        assertEquals(1, calls)
        assertEquals(1, failures)
        val hostError = IllegalStateException("host failure")
        val caught = assertThrows(IllegalStateException::class.java) {
            HookRecovery.invoke({ throw hostError }, { failures++ }) { proceed -> hooks.invoke(rule, null, emptyArray(), proceed) }
        }
        assertSame(hostError, caught)
        assertEquals(1, failures)
    }

    private fun premiumRule() = SocialPresets.entries.last().rules.single { it.id == SocialPresets.YT_PREMIUM }.copy(
        descriptor = "Lhost/social/Parser;->parseElement(Lhost/social/Context;Lhost/social/Path;Lhost/social/Element;IIZ)Lhost/social/Component;\n" +
            "factory=Lhost/social/EmptyFactory;->create(Lhost/social/Context;)Lhost/social/Wrapper;\n" +
            "serializer=Lhost/social/Element;->serialize()[B")

    @Test fun premiumSlotsSerializeOnlyTheirOwnElementAndReuseTheExistingEmptyFactory() {
        val rule = premiumRule()
        val hooks = SocialPresetHooks(AppProfile(SocialPresets.YOUTUBE, rules = listOf(rule)), loader) { fail("unexpected failure") }
        val original = Component("original")
        var calls = 0
        fun invoke(path: String, payload: String) = hooks.invoke(rule, null,
            arrayOf(Context(), Path(StringBuilder(path)), Element(payload), 0, 0, false)) { calls++; original }
        assertEquals("empty", (invoke("horizontal_shelf_slots.eml|id|CellType|", "SPunlimited") as Component).value)
        assertEquals(1, calls)
        assertEquals("empty", (invoke("horizontal_shelf_slots.e|id|CellType|", "SPunlimited") as Component).value)
        assertSame(original, invoke("horizontal_shelf_slots.eml|id|CellType|", "FEhistory SPunlimited"))
        assertSame(original, invoke("horizontal_shelf.eml|id|CellType|", "FEplaylist_aggregation SPunlimited"))
        assertSame(original, invoke("horizontal_shelf.eml|id|CellType|video_lockup.eml|id|CellType|", "SPunlimited"))
        assertEquals(5, calls)
    }

    @Test fun anAbsentLegacyPremiumViewIsOptionalAndCanAppearInALaterLoader() {
        val rule = premiumRule()
        var failures = 0
        val hooks = PresetHooks(AppProfile(SocialPresets.YOUTUBE, rules = listOf(rule)), loader) { failures++ }
        val callbacks = linkedMapOf<java.lang.reflect.Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()
        val backend = object : HookBackend {
            override fun install(method: java.lang.reflect.Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease = error("context required")
            override fun installContext(method: java.lang.reflect.Method,
                interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
                assertNull(callbacks.put(method, interceptor))
                return HookLease { callbacks.remove(method) }
            }
        }
        val withoutOffer = object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == SocialPresets.PREMIUM_OFFER_VIEW) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        val missing = hooks.installSocialHelpers(backend, listOf(withoutOffer))
        assertTrue(missing.leases.isEmpty())
        assertFalse(missing.waiting)
        val installed = hooks.installSocialHelpers(backend, listOf(withoutOffer, loader))
        assertEquals(1, installed.leases.size)
        assertFalse(installed.waiting)
        assertEquals("onMeasure", callbacks.keys.single().name)
        assertEquals(SocialPresets.PREMIUM_OFFER_VIEW, callbacks.keys.single().declaringClass.name)
        assertTrue(hooks.installSocialHelpers(backend, listOf(loader)).leases.isEmpty())
        val callback = callbacks.values.single()
        val expected = Any()
        var calls = 0
        assertSame(expected, callback(null, arrayOf(1, 2)) { calls++; expected })
        hooks.disable()
        assertSame(expected, callback(null, arrayOf(1, 2)) { calls++; expected })
        assertEquals(2, calls)
        assertEquals(0, failures)
        installed.leases.forEach { it.remove() }
        assertTrue(callbacks.isEmpty())
    }

    @Test fun disabledPremiumPromotionsDoNotInstallTheLegacyViewHelper() {
        var attempts = 0
        val rule = premiumRule().copy(enabled = false)
        val hooks = SocialPresetHooks(AppProfile(SocialPresets.YOUTUBE, rules = listOf(rule)), loader) { fail("unexpected failure") }
        val backend = HookBackend { _, _ -> attempts++; HookLease { } }
        assertTrue(hooks.installHelpers(backend, listOf(loader)).leases.isEmpty())
        assertEquals(0, attempts)
        assertNull(hooks.premiumMeasure(host.social.Parser::class.java))
    }
}
