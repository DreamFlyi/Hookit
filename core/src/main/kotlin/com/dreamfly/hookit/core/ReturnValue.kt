package com.dreamfly.hookit.core

/** Parse only values which can be passed to the declared return type without host code. */
object ReturnValue {
    private val primitives = setOf("boolean", "byte", "short", "int", "long", "float", "double", "char")
    fun parse(type: String, value: String): Any? {
        require(type != "void" && type.isNotBlank()) { "void 方法没有返回值，请选择跳过执行" }
        if (type == "java.lang.String") return value
        if (value == "null" && type !in primitives) return null
        return when (type) {
            "boolean", "java.lang.Boolean" -> value.toBooleanStrictOrNull()
            "byte", "java.lang.Byte" -> value.toByteOrNull()
            "short", "java.lang.Short" -> value.toShortOrNull()
            "int", "java.lang.Integer" -> value.toIntOrNull()
            "long", "java.lang.Long" -> value.toLongOrNull()
            "float", "java.lang.Float" -> value.toFloatOrNull()?.takeIf { it.isFinite() }
            "double", "java.lang.Double" -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
            "char", "java.lang.Character" -> value.singleOrNull()
            else -> throw IllegalArgumentException("对象或数组返回值只支持 null")
        } ?: throw IllegalArgumentException("返回值与 $type 不匹配或超出范围")
    }
}
