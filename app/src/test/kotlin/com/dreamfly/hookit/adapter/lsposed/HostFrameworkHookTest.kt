package com.dreamfly.hookit.adapter.lsposed

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Method
import java.lang.reflect.Executable
import java.lang.reflect.Proxy
import java.util.Collections

/** Verifies our API102 boundary with interface doubles, without claiming device hook execution. */
class HostFrameworkHookTest {
    private class Target { fun value(argument: String): String = argument }
    private val method = Target::class.java.getDeclaredMethod("value", String::class.java)

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> proxy(crossinline invoke: (Method, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            invoke(method, args ?: emptyArray())
        } as T

    private inner class Framework {
        var executable: Executable = method
        var hooker: XposedInterface.Hooker? = null
        var registrationFailure: Throwable? = null
        var priority: Int? = null
        var mode: XposedInterface.ExceptionMode? = null
        var unhooks = 0
        val handle = proxy<XposedInterface.HookHandle> { call, _ ->
            when (call.name) {
                "getExecutable" -> executable
                "getId" -> null
                "unhook" -> { unhooks++; null }
                else -> error(call.name)
            }
        }
        val builder: XposedInterface.HookBuilder by lazy {
            proxy { call, args ->
                when (call.name) {
                    "setPriority" -> { priority = args[0] as Int; builder }
                    "setExceptionMode" -> { mode = args[0] as XposedInterface.ExceptionMode; builder }
                    "intercept" -> {
                        registrationFailure?.let { throw it }
                        hooker = args[0] as XposedInterface.Hooker
                        handle
                    }
                    else -> error(call.name)
                }
            }
        }
        val api = proxy<XposedInterface> { call, args ->
            check(call.name == "hook") { call.name }
            assertSame(executable, args[0])
            builder
        }
    }

    private fun chain(receiver: Any?, arguments: List<Any?>, proceed: (Array<out Any?>) -> Any?): XposedInterface.Chain =
        proxy { call, args ->
            when (call.name) {
                "getExecutable" -> method
                "getThisObject" -> receiver
                "getArgs" -> Collections.unmodifiableList(arguments)
                "getArg" -> arguments[args[0] as Int]
                "proceed" -> {
                    @Suppress("UNCHECKED_CAST")
                    proceed(if (args.isEmpty()) arguments.toTypedArray() else args[0] as Array<out Any?>)
                }
                else -> error(call.name)
            }
        }

    @Test fun forwardsReceiverAndModifiedArgumentsAndRemovesTheActualHandle() {
        val framework = Framework()
        HostFramework.attach(framework.api)
        val receiver = Target()
        val lease = HostFramework.installContext(method) { instance, args, original ->
            assertSame(receiver, instance)
            args[0] = "modified"
            original()
        }
        var calls = 0
        val source = listOf<Any?>("original")
        val result = framework.hooker!!.intercept(chain(receiver, source) { args -> calls++; args[0] })
        assertEquals("modified", result)
        assertEquals(listOf("original"), source)
        assertEquals(1, calls)
        assertEquals(XposedInterface.PRIORITY_DEFAULT, framework.priority)
        assertEquals(XposedInterface.ExceptionMode.PASSTHROUGH, framework.mode)
        lease.remove()
        assertEquals(1, framework.unhooks)
    }

    @Test fun intentionalAndDownstreamExceptionsKeepTheirIdentityWithoutFallback() {
        for (fromHost in listOf(false, true)) {
            val framework = Framework()
            HostFramework.attach(framework.api)
            val expected = IllegalArgumentException("host-visible")
            HostFramework.installContext(method) { _, _, original -> if (fromHost) original() else throw expected }
            var calls = 0
            val actual = assertThrows(IllegalArgumentException::class.java) {
                framework.hooker!!.intercept(chain(Target(), listOf("x")) { calls++; throw expected })
            }
            assertSame(expected, actual)
            assertEquals(if (fromHost) 1 else 0, calls)
        }
    }

    @Test fun rejectedRegistrationReturnsNoLeaseAndCanBeRetried() {
        val framework = Framework()
        HostFramework.attach(framework.api)
        val expected = UnsupportedOperationException("unavailable target")
        framework.registrationFailure = expected
        val actual = assertThrows(UnsupportedOperationException::class.java) {
            HostFramework.installContext(method) { _, _, original -> original() }
        }
        assertSame(expected, actual)
        assertNull(framework.hooker)
        framework.registrationFailure = null
        HostFramework.installContext(method) { _, _, original -> original() }.remove()
        assertNotNull(framework.hooker)
        assertEquals(1, framework.unhooks)
    }

    @Test fun frameworkHookFailureRetainsItsCauseForRuntimeDiagnostics() {
        val framework = Framework()
        HostFramework.attach(framework.api)
        val expected = HookFailedError("framework bug")
        framework.registrationFailure = expected
        val actual = assertThrows(IllegalStateException::class.java) {
            HostFramework.installContext(method) { _, _, original -> original() }
        }
        assertSame(expected, actual.cause)
        assertNull(framework.hooker)
    }

    @Test fun constructorGuardIsConfinedToTheSelectedThreadAndReportsRegistrationFailures() {
        val framework = Framework()
        val constructor = Target::class.java.getDeclaredConstructor()
        framework.executable = constructor
        HostFramework.attach(framework.api)
        val expected = HookFailedError("constructor unavailable")
        framework.registrationFailure = expected
        assertSame(expected, assertThrows(IllegalStateException::class.java) {
            HostFramework.blockConstructor(constructor, Thread.currentThread())
        }.cause)
        framework.registrationFailure = null
        HostFramework.blockConstructor(constructor, Thread.currentThread())
        assertThrows(com.dreamfly.hookit.core.ConstructorInvocationBlocked::class.java) {
            framework.hooker!!.intercept(chain(Target(), emptyList()) { fail("guard must block") })
        }
        HostFramework.blockConstructor(constructor, Thread())
        var calls = 0
        assertEquals("host", framework.hooker!!.intercept(chain(Target(), emptyList()) { calls++; "host" }))
        assertEquals(1, calls)
        assertEquals(XposedInterface.PRIORITY_HIGHEST, framework.priority)
    }
}
