/* SPDX-License-Identifier: GPL-3.0-only; see docs/social-presets/NOTICE.md. */
package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.SocialPresets
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** Manager-only structural resolver. Every dependency is resolved from the same APK input. */
object SocialPresetResolver {
    private val cache = WeakHashMap<DexKitBridge, MutableMap<String, List<String>>>()
    fun locate(bridge: DexKitBridge, rule: AppRule): List<String>? {
        if (!SocialPresets.dynamic(rule)) return null
        checkActive()
        val key = if (rule.id in SocialPresets.componentIds) "components" else rule.id
        return synchronized(cache) { cache.getOrPut(bridge) { mutableMapOf() }.getOrPut(key) { resolve(bridge, rule) } }
    }
    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("适配已取消")
    }
    private fun eligible(m: MethodData): Boolean {
        checkActive()
        return m.isMethod && !Modifier.isAbstract(m.modifiers) && !Modifier.isNative(m.modifiers)
    }
    private fun resolve(bridge: DexKitBridge, rule: AppRule): List<String> = when (rule.id) {
        SocialPresets.X_PROMOTED -> {
            val targets = bridge.findMethod { matcher { modifiers(Modifier.STATIC); returnType("void") } }
                .asSequence()
                .filter { eligible(it) && it.modifiers and 0x1000 == 0 }
                .mapNotNull { method ->
                    SocialSearchPolicy.renderSignature(method.descriptor)?.let { method to it }
                }
                .map { (method, signature) -> method to SocialSearchPolicy.renderScore(signature, Modifier.isInterface(method.paramTypes[0].modifiers)) }
                .filter { it.second >= 310 }
                .sortedWith(compareByDescending<Pair<MethodData, Int>> { it.second }.thenBy { it.first.descriptor })
                .map { it.first.descriptor }.distinct().toList()
            // These are independent render surfaces, not ambiguous answers to a unique role.
            SocialSearchPolicy.renderBindings(targets)?.let(::listOf).orEmpty()
        }
        SocialPresets.X_VIDEO -> {
            val targets = bridge.findMethod { searchPackages("com.x.urt"); matcher { modifiers(Modifier.STATIC) } }
                .filter { eligible(it) && it.modifiers and 0x1040 == 0 && SocialSearchPolicy.accepts(rule.id, it.descriptor) }
            SocialSearchPolicy.videoCandidates(targets.map { target ->
                target.descriptor to target.callers.any { it.className.startsWith("com.x.video.tab.") }
            })
        }
        in SocialPresets.componentIds -> component(bridge, rule)
        SocialPresets.X_RTB -> rtb(bridge)
        SocialPresets.YT_FULLSCREEN -> bridge.findMethod { matcher { returnType("void"); paramCount(2) } }.filter {
            eligible(it) && Modifier.isPublic(it.modifiers) && Modifier.isFinal(it.modifiers) &&
                SocialSearchPolicy.accepts(rule.id, it.descriptor) &&
                it.invokes.any { invoke -> invoke.descriptor == "Landroid/app/Activity;->isDestroyed()Z" } &&
                it.invokes.any { invoke -> invoke.name == "show" && invoke.paramCount == 0 && invoke.returnTypeName == "void" }
        }.map { it.descriptor }
        SocialPresets.YT_PANEL -> bridge.findMethod { matcher { usingStrings(*rule.query.strings.toTypedArray()); paramCount(4) } }.filter {
            eligible(it) && Modifier.isPrivate(it.modifiers) && Modifier.isFinal(it.modifiers) && SocialSearchPolicy.accepts(rule.id, it.descriptor)
        }.mapNotNull { panel ->
            val identifier = panel.invokes.filter { Modifier.isStatic(it.modifiers) && it.returnTypeName == "java.lang.String" &&
                it.paramTypeNames == listOf(panel.paramTypeNames[0]) }.distinctBy { it.descriptor }.singleOrNull() ?: return@mapNotNull null
            SocialPresets.encode(panel.descriptor, mapOf("identifier" to identifier.descriptor))
        }
        else -> bridge.findMethod { matcher { usingStrings(*rule.query.strings.toTypedArray()); returnType("void") } }
            .filter { eligible(it) && SocialSearchPolicy.accepts(rule.id, it.descriptor) }
            .filter { rule.id != SocialPresets.YT_SHORTS_ADS || Modifier.isPrivate(it.modifiers) && Modifier.isFinal(it.modifiers) }
            .map { it.descriptor }
    }
    private fun rtb(bridge: DexKitBridge): List<String> {
        val types = bridge.findMethod { searchPackages("com.x.models.timelines.items"); matcher { name("toString"); returnType("java.lang.String") } }
            .filter { it.usingStrings.any { text -> text.startsWith("UrtTimelineRtb") } }.map { it.className }.toSet()
        if (types.isEmpty() || types.size > 12) return emptyList()
        val factories = bridge.findMethod { searchPackages("com.x.googlessp"); matcher { } }
            .filter { it.paramTypeNames.any(types::contains) }
        val candidates = factories.flatMap { it.callers }.distinctBy { it.descriptor }.filter { caller ->
            eligible(caller) && !caller.className.startsWith("com.x.googlessp") &&
                SocialSearchPolicy.accepts(SocialPresets.X_RTB, caller.descriptor)
        }.mapNotNull { caller ->
            val singleton = caller.usingFields.map { it.field }.distinctBy { it.descriptor }.filter {
                Modifier.isStatic(it.modifiers) && it.className == it.typeName && assignable(it.type, caller.returnTypeName)
            }.singleOrNull() ?: return@mapNotNull null
            val dependencies = linkedMapOf("empty" to singleton.descriptor)
            types.sorted().forEachIndexed { i, name -> dependencies["type$i"] = name }
            SocialPresets.encode(caller.descriptor, dependencies)
        }
        // A mapper is a unique role; never choose an arbitrary candidate.
        return candidates.distinct()
    }
    private fun component(bridge: DexKitBridge, rule: AppRule): List<String> {
        val parser = bridge.findMethod { matcher { usingStrings(*rule.query.strings.toTypedArray()); paramCount(6) } }
            .filter { eligible(it) && SocialSearchPolicy.accepts(rule.id, it.descriptor) }.singleOrNull() ?: return emptyList()
        val context = parser.paramTypes[1]
        if (context.fields.count { !Modifier.isStatic(it.modifiers) && it.typeName == "java.lang.StringBuilder" } != 1) return emptyList()
        val empty = bridge.findMethod { matcher { name("<init>"); paramCount(0); usingStrings("EmptyComponent") } }
            .filter { Modifier.isPrivate(it.modifiers) }.singleOrNull() ?: return emptyList()
        val emptyOwner = empty.declaredClass ?: return emptyList()
        val factory = emptyOwner.methods.filter { eligible(it) && Modifier.isPublic(it.modifiers) &&
            Modifier.isStatic(it.modifiers) && it.paramTypeNames == listOf(parser.paramTypeNames[0]) }.singleOrNull() ?: return emptyList()
        val wrapperType = factory.returnType ?: return emptyList()
        val wrapper = wrapperType.fields.filter { !Modifier.isStatic(it.modifiers) }
        if (wrapper.size != 1 || !assignable(wrapper[0].type, parser.returnTypeName)) return emptyList()
        val deps = linkedMapOf("factory" to factory.descriptor)
        val serializers = bridge.findMethod { matcher { returnType("byte[]"); paramCount(0) } }.filter {
            eligible(it) && !Modifier.isStatic(it.modifiers) && it.invokes.any { invoked ->
                invoked.descriptor == "Lcom/google/android/libraries/elements/adl/UpbMessage;->jniEncode(JJ)[B"
            }
        }
        serializers.singleOrNull()?.let { deps["serializer"] = it.descriptor }
        // Feed filters require the upstream ConversionContext witness; unknown layouts keep content.
        val formatter = context.methods.filter { it.returnTypeName == "java.lang.String" && it.paramCount == 0 &&
            it.usingStrings.containsAll(listOf(", widthConstraint=", ", heightConstraint=", ", horizontalCollectionSwipeProtector=")) }.singleOrNull()
        if (formatter != null) {
            val fields = formatter.usingFields.map { it.field }.filter { it.className == context.name && !Modifier.isStatic(it.modifiers) }.distinctBy { it.descriptor }
            val bounds = fields.filter { it.typeName == "java.lang.Integer" }
            val touch = fields.filter { Modifier.isInterface(it.type.modifiers) && it.type.methods.any { method ->
                method.returnTypeName == "boolean" && method.paramCount == 2 &&
                    method.paramTypeNames[0] in setOf("androidx.recyclerview.widget.RecyclerView", "android.support.v7.widget.RecyclerView") &&
                    method.paramTypeNames[1] == "android.view.MotionEvent"
            } }
            if (bounds.size == 2 && touch.size == 1) { deps["height"] = bounds[1].descriptor; deps["touch"] = touch[0].descriptor }
        }
        return SocialPresets.encode(parser.descriptor, deps)?.let(::listOf).orEmpty()
    }
    private fun assignable(type: org.luckypray.dexkit.result.ClassData, expected: String, depth: Int = 0): Boolean =
        type.name == expected || depth < 12 && (type.interfaces.any { assignable(it, expected, depth + 1) } ||
            type.superClass?.let { assignable(it, expected, depth + 1) } == true)
}
