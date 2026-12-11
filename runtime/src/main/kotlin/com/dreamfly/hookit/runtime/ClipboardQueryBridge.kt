package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.HookTargetPolicy
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Infer the obfuscated SQL builder from the DAO ABI instead of guessing its owner or return type. */
internal object ClipboardQueryBridge {
    fun limitMethod(dao: Class<*>): Method {
        val query = dao.getMethod("x")
        require(!Modifier.isStatic(query.modifiers) && !query.returnType.isPrimitive)
        val method = query.returnType.getMethod("f", Int::class.javaPrimitiveType)
        require(!Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) && !Modifier.isNative(method.modifiers))
        require(method.returnType == Void.TYPE || method.declaringClass.isAssignableFrom(method.returnType))
        HookTargetPolicy.validate(method)
        return method
    }
}
