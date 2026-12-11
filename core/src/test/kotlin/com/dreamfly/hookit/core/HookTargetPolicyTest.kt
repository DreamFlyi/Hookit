package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class HookTargetPolicyTest {
    @Test fun rejectsBothPlatformLoadClassOverloads() {
        listOf(
            ClassLoader::class.java.getDeclaredMethod("loadClass", String::class.java),
            ClassLoader::class.java.getDeclaredMethod("loadClass", String::class.java, Boolean::class.javaPrimitiveType),
            ClassLoader::class.java.getDeclaredMethod("findClass", String::class.java)
        ).forEach { method ->
            assertThrows(IllegalArgumentException::class.java) { HookTargetPolicy.validate(method) }
        }
    }

    @Test fun rejectsOverridesDeclaredByHostLoaders() {
        LoaderFixture::class.java.declaredMethods.filter { it.name in setOf("loadClass", "findClass") }.also { methods ->
            assertEquals(2, methods.size)
            methods.forEach { method ->
                assertThrows(IllegalArgumentException::class.java) { HookTargetPolicy.validate(method) }
            }
        }
    }

    @Test fun ordinaryBusinessMethodsWithSameNamesRemainSupported() {
        HookTargetPolicy.validate(BusinessFixture::class.java.getDeclaredMethod("loadClass", String::class.java))
        HookTargetPolicy.validate(BusinessFixture::class.java.getDeclaredMethod("findClass", String::class.java))
        HookTargetPolicy.validate(RuleFixture::class.java.getDeclaredMethod("flag"))
    }

    @Test fun resolverRejectsConfiguredClassLoaderHooksBeforeInstallation() {
        val owner = LoaderFixture::class.java.name
        val rule = AppRule("loader", "loader", query = MethodQuery(owner, "loadClass", "java.lang.Class", listOf("java.lang.String")),
            descriptor = "L${owner.replace('.', '/')};->loadClass(Ljava/lang/String;)Ljava/lang/Class;")
        val error = assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(rule, javaClass.classLoader)
        }
        assertTrue(error.message.orEmpty().contains("ClassLoader"))
    }

    class LoaderFixture : ClassLoader() {
        override fun loadClass(name: String): Class<*> = super.loadClass(name)
        public override fun findClass(name: String): Class<*> = super.findClass(name)
    }
    class BusinessFixture {
        fun loadClass(name: String): String = name
        fun findClass(name: String): String = name
    }
}
