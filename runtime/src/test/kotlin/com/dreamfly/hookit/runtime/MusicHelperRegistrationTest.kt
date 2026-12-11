package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.HookBackend
import com.dreamfly.hookit.core.HookLease
import com.dreamfly.hookit.core.MethodQuery
import com.dreamfly.hookit.core.PresetRuntimeTargets
import com.tencent.qqmusic.ui.SearchInputAnimationView
import java.lang.reflect.Method
import org.junit.Assert.*
import org.junit.Test

class MusicHelperRegistrationTest {
    @Test fun aRejectedSearchTargetKeepsTheOtherHandleAndDisablesItsCallback() {
        for (rejected in listOf("setHint", "h")) {
            val hooks = linkedMapOf<Method, (Any?, Array<Any?>, () -> Any?) -> Any?>()
            var failures = 0
            val backend = object : HookBackend {
                override fun install(method: Method, interceptor: (Array<Any?>, () -> Any?) -> Any?): HookLease =
                    error("context required")

                override fun installContext(method: Method,
                    interceptor: (Any?, Array<Any?>, () -> Any?) -> Any?): HookLease {
                    if (method.declaringClass == SearchInputAnimationView::class.java && method.name == rejected)
                        throw IllegalStateException("framework rejected $rejected")
                    hooks[method] = interceptor
                    return HookLease { hooks.remove(method) }
                }
            }
            val id = PresetRuntimeTargets.MUSIC_SEARCH_SUGGEST
            val cleanup = MusicMyPageCleanup(
                AppProfile("com.tencent.qqmusic", rules = listOf(AppRule(id, id, enabled = true,
                    query = MethodQuery(), presetId = id))),
                javaClass.classLoader!!,
            ) { failures++ }
            val leases = cleanup.installHelpers(backend)
            val search = hooks.filterKeys { it.declaringClass == SearchInputAnimationView::class.java }
            assertEquals(1, failures)
            assertEquals(1, search.size)
            val hook = search.values.single()
            val arguments = arrayOf<Any?>("promotion", "promotion", true)
            var calls = 0
            assertEquals("result", hook(null, arguments) { calls++; "result" })
            assertArrayEquals(arrayOf<Any?>("搜索", "", false), arguments)
            assertEquals(1, calls)

            // No rows were bound: disabling from a worker does not initialize Android's Handler.
            cleanup.disable()
            val unchanged = arrayOf<Any?>("ordinary", "hint", true)
            hook(null, unchanged) { calls++; null }
            assertArrayEquals(arrayOf<Any?>("ordinary", "hint", true), unchanged)
            assertEquals(2, calls)
            leases.forEach(HookLease::remove)
            assertTrue("all successful registrations must remain removable", hooks.isEmpty())
        }
    }
}
