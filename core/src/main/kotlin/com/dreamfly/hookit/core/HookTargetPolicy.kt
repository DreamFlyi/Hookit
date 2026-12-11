package com.dreamfly.hookit.core

import java.lang.reflect.Method

/** Yuki's bridge may need to resolve its own classes before entering a user interceptor. */
object HookTargetPolicy {
    fun validate(method: Method) {
        require(!(ClassLoader::class.java.isAssignableFrom(method.declaringClass) &&
            method.name in setOf("loadClass", "findClass"))) {
            "不支持拦截 ClassLoader.loadClass/findClass：可能在 Hook 桥接层递归导致栈溢出"
        }
    }
}
