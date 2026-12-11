package com.dreamfly.hookit.core

/** Strict import of Dex descriptors and Java/reflection signatures, without loading host classes. */
object MethodSignature {
    private val primitives = mapOf('V' to "void", 'Z' to "boolean", 'B' to "byte", 'S' to "short",
        'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double", 'C' to "char")
    fun parse(text: String): MethodQuery {
        val raw = text.trim().let { line ->
            if (line.startsWith("invoke-")) {
                val start = requireNotNull(Regex("L[^\\s;]+;->").find(line)) { "Smali 指令缺少方法签名" }.range.first
                line.substring(start).substringBefore(" #").trim()
            } else line
        }
        val s = raw.removeSuffix(";").trim()
        require(s.length in 1..8192) { "请输入完整方法签名" }
        return if (s.startsWith("L") && ";->" in s) parseDex(raw) else parseJava(s)
    }
    private fun parseDex(s: String): MethodQuery {
        val split = s.indexOf(";->")
        require(split > 1) { "Dex 类描述符无效" }
        val owner = s.substring(1, split).replace('/', '.')
        val open = s.indexOf('(', split + 3)
        val close = s.indexOf(')', open + 1)
        require(open > split + 3 && close > open) { "Dex 方法签名缺少参数括号" }
        var cursor = open + 1
        fun readType(allowVoid: Boolean): String {
            var dimensions = 0
            while (cursor < s.length && s[cursor] == '[') { dimensions++; cursor++ }
            require(dimensions <= 32 && cursor < s.length) { "数组类型无效" }
            val tag = s[cursor++]
            val name = if (tag == 'L') {
                val end = s.indexOf(';', cursor)
                require(end > cursor) { "对象类型缺少分号" }
                s.substring(cursor, end).replace('/', '.').also { cursor = end + 1 }
            } else requireNotNull(primitives[tag]) { "未知 Dex 类型：$tag" }
            require(name != "void" || allowVoid && dimensions == 0) { "参数或数组不能为 void" }
            return name + "[]".repeat(dimensions)
        }
        val args = mutableListOf<String>()
        while (cursor < close) args += readType(false)
        require(cursor == close) { "参数类型无效" }
        cursor++
        val result = readType(true)
        require(cursor == s.length) { "签名末尾含多余内容" }
        return checked(MethodQuery(owner, s.substring(split + 3, open), result, args))
    }
    private fun parseJava(s: String): MethodQuery {
        val open = s.indexOf('('); val close = s.lastIndexOf(')')
        require(open > 0 && close > open) { "格式应为 返回类型 完整类名.方法名(参数类型)" }
        val before = s.substring(0, open).trim().split(Regex("\\s+"))
        val member = before.last().replace('#', '.')
        val separator = member.lastIndexOf('.')
        require(separator > 0) { "签名需包含完整类名" }
        val tail = s.substring(close + 1).trim()
        val result = if (tail.startsWith(':')) tail.drop(1).trim() else {
            require(tail.isEmpty() || tail.startsWith("throws ")) { "返回类型格式无效" }
            require(before.size >= 2) { "签名缺少返回类型" }
            before[before.lastIndex - 1]
        }
        val params = s.substring(open + 1, close).trim().let { part ->
            if (part.isEmpty()) emptyList() else part.split(',').map { it.trim().removePrefix("final ").split(Regex("\\s+")).first() }
        }
        return checked(MethodQuery(member.substring(0, separator), member.substring(separator + 1), normalize(result), params.map(::normalize)))
    }
    private fun normalize(s: String): String {
        val type = s.replace("...", "[]")
        val base = type.substringBefore('[')
        return if (base == "String") "java.lang.String" + type.drop(base.length) else type
    }
    private fun checked(q: MethodQuery): MethodQuery {
        // Java identifier starts also include letter-numbers such as 〇, used by CamScanner's
        // obfuscator. Unicode category L alone incorrectly rejects these valid DEX signatures.
        fun identifier(value: String): Boolean = value.isNotEmpty() && Character.isJavaIdentifierStart(value[0]) &&
            value.all(Character::isJavaIdentifierPart)
        fun qualified(value: String) = value.split('.').all(::identifier)
        require(qualified(q.className)) { "类名无效" }
        require(identifier(q.methodName)) { "方法名无效或不支持构造方法" }
        (q.parameters + q.returnType).forEach { type ->
            val base = type.substringBefore('[')
            require(qualified(base) && type.drop(base.length).let { it.length % 2 == 0 && it.chunked(2).all { part -> part == "[]" } }) {
                "类型无效：$type；泛型请使用擦除后的类型"
            }
            require(type.substringBefore('[') != "void" || type == "void") { "数组不能为 void" }
        }
        require(q.parameters.none { it == "void" }) { "参数不能为 void" }
        return q.also(MethodQuery::validate)
    }
}
