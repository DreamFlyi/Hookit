/* SPDX-License-Identifier: GPL-3.0-only; see docs/social-presets/NOTICE.md. */
package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.MethodQuery
import com.dreamfly.hookit.core.MethodSignature
import com.dreamfly.hookit.core.SocialPresets

internal object SocialSearchPolicy {
    /** A broad DEX search also sees unsupported signatures; one such candidate is not a failed scan. */
    fun signature(descriptor: String): MethodQuery? = try {
        MethodSignature.parse(descriptor)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun accepts(id: String, descriptor: String): Boolean = signature(descriptor)?.let {
        SocialPresets.accepts(id, it)
    } == true

    /** The first model parameter is stable even when the renderer's owner/name is obfuscated. */
    fun renderSignature(descriptor: String): MethodQuery? {
        // Most static void methods in X are unrelated to posts. Avoid parsing/allocating their
        // complete signatures while retaining renderers relocated outside the post package.
        if (!descriptor.contains("Lcom/x/urt/items/post/")) return null
        return signature(descriptor)?.takeIf(SocialPresets::renderShape)
    }

    /** Method spelling/publicity can change without changing the role. Only callers narrow it. */
    fun videoCandidates(candidates: List<Pair<String, Boolean>>): List<String> {
        val witnessed = candidates.filter { it.second }
        return (witnessed.ifEmpty { candidates }).map { it.first }.distinct()
    }

    /** Keep priority order, but a long signature must not crowd out later independent surfaces. */
    fun renderBindings(targets: List<String>): String? {
        val primary = targets.firstOrNull() ?: return null
        if (SocialPresets.encode(primary) == null) return null
        val dependencies = linkedMapOf<String, String>()
        for (target in targets.drop(1).distinct().filter { it != primary }) {
            if (dependencies.size == 15) break
            val key = "render${dependencies.size}"
            dependencies[key] = target
            if (SocialPresets.encode(primary, dependencies) == null) dependencies.remove(key)
        }
        return SocialPresets.encode(primary, dependencies)
    }

    /** Renderers are separate surfaces. Structural evidence ranks them only for the size bound. */
    fun renderScore(query: MethodQuery, modelIsInterface: Boolean): Int {
        if (!SocialPresets.renderShape(query)) return 0
        val middle = query.parameters.subList(1, query.parameters.indexOf(SocialPresets.COMPOSER))
        return 215 + (if (query.className.substringBeforeLast('.') == SocialPresets.POST_PACKAGE.dropLast(1)) 80 else 25) +
            (if (modelIsInterface) 15 else 0) +
            (if (middle.any { it == "androidx.compose.ui.Modifier" }) 35 else 0) +
            (if (middle.any { it.startsWith("androidx.compose.foundation.layout.") }) 35 else 0) +
            (if (middle.any { it.startsWith(SocialPresets.POST_PACKAGE) }) 20 else 0)
    }
}
