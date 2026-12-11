package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.MethodQuery
import org.junit.Assert.*
import org.junit.Test

class PresetHooksClassLoaderTest {
    private val parent = javaClass.classLoader!!

    private fun isolated(name: String): ClassLoader = object : ClassLoader(parent) {
        override fun loadClass(className: String, resolve: Boolean): Class<*> = synchronized(this) {
            if (className != name) return@synchronized super.loadClass(className, resolve)
            val result = findLoadedClass(className) ?: parent.getResourceAsStream(className.replace('.', '/') + ".class")!!.use {
                val bytes = it.readBytes()
                defineClass(className, bytes, 0, bytes.size)
            }
            if (resolve) resolveClass(result)
            result
        }
    }

    @Test fun sharedLifecycleHelpersKeepPrivilegeObjectsInTheDefiningLoader() {
        for ((pkg, id, type) in listOf(
            Triple("cn.wps.moffice_eng", "wps-cache", "cn.wps.api.Privilege"),
            Triple("cn.com.langeasy.LangEasyLexis", "lexis-privileges-bbvip", "cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege"),
        )) {
            val config = AppProfile(pkg)
            val shared = PresetHooks(config, parent) { fail("shared helper failed") }
            val rule = AppRule(id, id, query = MethodQuery("", "", "java.lang.Object", emptyList()))
            // Initialize the common instance first, as another hooked method would do.
            assertSame(parent, shared.invoke(rule, null, emptyArray()) { null }!!.javaClass.classLoader)
            val loader = isolated(type)
            val local = PresetHooks(config, loader, shared) { fail("local helper failed") }
            val result = local.invoke(rule, null, emptyArray()) { null }
            assertNotNull(result)
            assertSame(loader, result!!.javaClass.classLoader)
            local.disable()
            assertNull(local.invoke(rule, null, emptyArray()) { null })
        }
    }
}
