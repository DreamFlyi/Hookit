package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.*
import com.x.urt.items.post.PostModel
import java.lang.reflect.Method
import org.junit.Assert.*
import org.junit.Test

class SocialHelperClassLoaderTest {
    private val parent = javaClass.classLoader!!
    private val targets = setOf("host.social.FirstRender", "host.social.SecondRender")
    private val hidden = object : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name in targets) throw ClassNotFoundException(name)
            return super.loadClass(name, resolve)
        }
    }

    private fun isolated(target: String): ClassLoader = object : ClassLoader(hidden) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(this) {
            if (name != target) return@synchronized super.loadClass(name, resolve)
            val result = findLoadedClass(name) ?: parent.getResourceAsStream(name.replace('.', '/') + ".class")!!.use {
                val bytes = it.readBytes()
                defineClass(name, bytes, 0, bytes.size)
            }
            if (resolve) resolveClass(result)
            result
        }
    }

    @Test fun missingSiblingRetriesWithNewLoadersAndEachDefiningMethodInstallsOnce() {
        fun descriptor(owner: String) = "Lhost/social/$owner;->render(Lcom/x/urt/items/post/PostModel;Landroidx/compose/runtime/Composer;I)V"
        val rule = PresetCatalog.find(SocialPresets.X)!!.rules.first { it.id == SocialPresets.X_PROMOTED }.copy(
            descriptor = SocialPresets.encode(descriptor("PrimaryRender"), linkedMapOf(
                "render0" to descriptor("FirstRender"), "render1" to descriptor("SecondRender"))))
        var failures = 0
        val hooks = PresetHooks(AppProfile(SocialPresets.X, rules = listOf(rule)), hidden) { failures++ }
        val callbacks = linkedMapOf<Method, (Array<Any?>, () -> Any?) -> Any?>()
        val backend = HookBackend { method, interceptor ->
            assertNull(callbacks.put(method, interceptor))
            HookLease { }
        }
        val second = isolated("host.social.SecondRender")
        val firstAttempt = hooks.installSocialHelpers(backend, listOf(hidden, second))
        assertEquals(1, firstAttempt.leases.size)
        assertTrue(firstAttempt.waiting)
        assertSame(second, callbacks.keys.single().declaringClass.classLoader)

        val first = isolated("host.social.FirstRender")
        val delegatesToSecond = object : ClassLoader(second) { }
        val loaders = listOf(hidden, second, first, delegatesToSecond)
        val retry = hooks.installSocialHelpers(backend, loaders)
        assertEquals(1, retry.leases.size)
        assertFalse(retry.waiting)
        assertEquals(setOf(first, second), callbacks.keys.map { it.declaringClass.classLoader }.toSet())
        assertTrue(hooks.installSocialHelpers(backend, loaders).leases.isEmpty())

        // The same class name in another defining loader is a distinct interception target.
        val separateFirst = isolated("host.social.FirstRender")
        assertEquals(1, hooks.installSocialHelpers(backend, loaders + separateFirst).leases.size)
        assertEquals(3, callbacks.size)
        assertEquals(0, failures)

        var calls = 0
        callbacks.values.forEach { callback ->
            callback(arrayOf(PostModel("promoted-tweet-123")), { calls++; null })
        }
        assertEquals(0, calls)
        hooks.disable()
        callbacks.values.forEach { callback ->
            callback(arrayOf(PostModel("promoted-tweet-123")), { calls++; null })
        }
        assertEquals(3, calls)
        assertTrue(hooks.installSocialHelpers(backend, loaders).leases.isEmpty())
    }
}
