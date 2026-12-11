package com.dreamfly.hookit.runtime

/** A container background or a constraint/spacer node alone does not keep a removed card row alive. */
internal object MusicViewContent {
    fun <T> hasContent(node: T, visible: (T) -> Boolean, placeholder: (T) -> Boolean,
        children: (T) -> List<T>?): Boolean {
        if (!visible(node) || placeholder(node)) return false
        val descendants = children(node) ?: return true
        return descendants.any { hasContent(it, visible, placeholder, children) }
    }
}
