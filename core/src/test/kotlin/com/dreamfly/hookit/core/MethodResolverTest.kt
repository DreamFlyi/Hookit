package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class MethodResolverTest {
    private fun rule(returnType: String, descriptorType: String) = AppRule(
        "bridge", "Bridge method", query = MethodQuery(StringValueProvider::class.java.name, "value", returnType),
        descriptor = "L${StringValueProvider::class.java.name.replace('.', '/')};->value()$descriptorType",
    )

    @Test fun covariantImplementationAndGeneratedBridgeResolveIndependently() {
        val loader = StringValueProvider::class.java.classLoader
        val implementation = MethodResolver.resolve(rule("java.lang.String", "Ljava/lang/String;"), loader)
        val bridge = MethodResolver.resolve(rule("java.lang.Object", "Ljava/lang/Object;"), loader)

        assertEquals(String::class.java, implementation.returnType)
        assertFalse(implementation.isBridge)
        assertEquals(Any::class.java, bridge.returnType)
        assertTrue(bridge.isBridge)
        assertNotEquals(implementation, bridge)
    }

    @Test fun selectingABridgeStillRejectsDescriptorAndQueryDrift() {
        val loader = StringValueProvider::class.java.classLoader
        assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(rule("java.lang.Object", "Ljava/lang/String;"), loader)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MethodResolver.resolve(rule("int", "I"), loader)
        }
    }
}

interface ValueProvider<T> { fun value(): T }
class StringValueProvider : ValueProvider<String> { override fun value() = "value" }
