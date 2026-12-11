package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.*
import com.x.urt.items.post.Action
import com.x.urt.items.post.PostModel
import host.social.Component
import host.social.Context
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
}
