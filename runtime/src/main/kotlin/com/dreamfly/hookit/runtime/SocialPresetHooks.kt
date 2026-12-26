/* SPDX-License-Identifier: GPL-3.0-only
 * Kotlin port of the ad-only boundaries from MrxSiN's TwitterHideAds and YouTubeHideAds.
 * See docs/social-presets/NOTICE.md. No upstream binary policy runtime is bundled.
 */
package com.dreamfly.hookit.runtime

import android.view.View
import com.dreamfly.hookit.core.*
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class SocialPresetHooks(private val config: AppProfile, private val loader: ClassLoader, private val failed: () -> Unit) {
    private val active = AtomicBoolean(true)
    private val enabled = config.rules.filter { it.enabled && it.descriptor != null && SocialPresets.owns(it) }.mapTo(hashSetOf()) { it.id }
    private val fields = ConcurrentHashMap<Class<*>, List<Field>>()
    private val components = ConcurrentHashMap<String, ComponentBinding>()
    private val copyApis = ConcurrentHashMap<Class<*>, List<Pair<Method, Method>>>()
    private val rtbBindings = ConcurrentHashMap<String, RtbBinding>()
    private val panelIdentifiers = ConcurrentHashMap<String, Method>()
    private val helperMethods = mutableSetOf<Method>()
    fun disable() { active.set(false) }

    internal data class HelperInstallation(val leases: List<HookLease>, val waiting: Boolean = false)

    @Synchronized fun installHelpers(backend: HookBackend, loaders: List<ClassLoader>): HelperInstallation {
        if (!active.get()) return HelperInstallation(emptyList())
        if (config.packageName == SocialPresets.YOUTUBE) return installPremiumOffer(backend, loaders)
        if (config.packageName != SocialPresets.X || SocialPresets.X_PROMOTED !in enabled)
            return HelperInstallation(emptyList())
        val rule = config.rules.first { it.id == SocialPresets.X_PROMOTED }
        val leases = mutableListOf<HookLease>()
        var waiting = false
        val bindings = SocialPresets.bindings(rule)
        require(bindings.size <= 17)
        for ((role, descriptor) in bindings) {
            if (!role.startsWith("render")) continue
            var resolved = false
            for (candidate in loaders) try {
                val query = MethodSignature.parse(descriptor)
                require(SocialPresets.renderShape(query))
                val method = resolve(descriptor, candidate)
                require(Modifier.isStatic(method.modifiers) && !method.isSynthetic)
                if (method in helperMethods) { resolved = true; continue }
                leases += backend.installContext(method) { _, args, original ->
                    if (!active.get()) original() else HookRecovery.invoke(original, failed) { proceed ->
                        if (post(args.firstOrNull()) == SocialContentPolicy.Post.PROMOTED) null else proceed()
                    }
                }
                helperMethods += method
                resolved = true
            } catch (_: ClassNotFoundException) { }
            catch (_: NoClassDefFoundError) { }
            catch (_: NoSuchMethodException) { }
            catch (_: Exception) { failed() }
            catch (_: LinkageError) { failed() }
            if (!resolved) waiting = true
        }
        return HelperInstallation(leases, waiting)
    }

    /** 21.49+ has no such View. Absence is normal and never blocks adaptation. */
    private fun installPremiumOffer(backend: HookBackend, loaders: List<ClassLoader>): HelperInstallation {
        if (SocialPresets.YT_PREMIUM !in enabled) return HelperInstallation(emptyList())
        val leases = mutableListOf<HookLease>()
        for (candidate in loaders) try {
            val type = Class.forName(SocialPresets.PREMIUM_OFFER_VIEW, false, candidate)
            val method = premiumMeasure(type) ?: continue
            if (method in helperMethods) continue
            leases += backend.installContext(method) { receiver, _, original ->
                if (!active.get()) original() else HookRecovery.invoke(original, failed) { proceed ->
                    collapsePremiumOffer(receiver, proceed)
                }
            }
            helperMethods += method
        } catch (_: ClassNotFoundException) { }
        catch (_: NoClassDefFoundError) { }
        catch (_: Exception) { failed() }
        catch (_: LinkageError) { failed() }
        return HelperInstallation(leases)
    }

    internal fun premiumMeasure(type: Class<*>): Method? {
        if (type.name != SocialPresets.PREMIUM_OFFER_VIEW || !View::class.java.isAssignableFrom(type)) return null
        return runCatching { type.getDeclaredMethod("onMeasure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }
            .getOrNull()?.takeIf { it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) &&
                !Modifier.isAbstract(it.modifiers) && !Modifier.isNative(it.modifiers) }?.apply { isAccessible = true }
    }

    private fun collapsePremiumOffer(receiver: Any?, original: () -> Any?): Any? {
        val view = receiver as? View ?: return original()
        val setMeasured = View::class.java.getDeclaredMethod("setMeasuredDimension", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        setMeasured.isAccessible = true
        setMeasured.invoke(view, 0, 0)
        return null
    }

    /** The caller wraps this in HookRecovery, preserving host exceptions and at-most-once calls. */
    fun invoke(rule: AppRule, receiver: Any?, args: Array<Any?>, original: () -> Any?): Any? {
        if (!active.get() || rule.id !in enabled || !SocialPresets.owns(rule)) return original()
        return when (rule.id) {
            SocialPresets.X_PROMOTED -> if (post(args.firstOrNull()) == SocialContentPolicy.Post.PROMOTED) null else original()
            SocialPresets.X_VIDEO -> {
                filterVideo(rule, args)
                original()
            }
            SocialPresets.X_RTB -> {
                val binding = rtbBindings.getOrPut(requireNotNull(rule.descriptor)) { rtbBinding(rule) }
                val item = args.getOrNull(binding.item)
                if (item != null && item.javaClass.name in binding.types) binding.empty else original()
            }
            SocialPresets.YT_VIDEO, SocialPresets.YT_LAYOUT, SocialPresets.YT_SHORTS_ADS -> null
            SocialPresets.YT_FULLSCREEN -> {
                val bytes = args.firstOrNull() as? ByteArray
                if (bytes != null && bytes.size <= 1_048_576 && String(bytes, Charsets.ISO_8859_1).contains("_interstitial")) null else original()
            }
            SocialPresets.YT_PANEL -> {
                val request = args.firstOrNull() ?: return original()
                val identifier = panelIdentifiers.getOrPut(requireNotNull(rule.descriptor)) {
                    val bindings = SocialPresets.bindings(rule)
                    require(bindings.keys == setOf("main", "identifier"))
                    val main = resolve(bindings.getValue("main"))
                    resolve(bindings.getValue("identifier")).also {
                        require(Modifier.isStatic(it.modifiers) && it.returnType == String::class.java &&
                            it.parameterTypes.contentEquals(arrayOf(main.parameterTypes[0])))
                    }
                }.invoke(null, request) as? String
                if (identifier != null && identifier.length < 1024 &&
                    (identifier.contains("PAproduct") || SocialPresets.YT_PREMIUM in enabled && identifier.contains("jumpahead"))) null else original()
            }
            in SocialPresets.componentIds -> {
                // The host builds the ConversionContext path while parsing. Run it once first.
                val result = original()
                val binding = components.getOrPut(requireNotNull(rule.descriptor)) { componentBinding(rule) }
                val context = args.getOrNull(1) ?: return result
                val path = (binding.path.get(context) as? StringBuilder)?.toString() ?: return result
                val feed = binding.height != null && binding.touch != null &&
                    (binding.height.get(context) == null || binding.touch.get(context) == null)
                val root = path.substringBefore('|').substringBefore(".e")
                val payload = if (root in setOf("horizontal_shelf", "horizontal_shelf_slots", "horizontal_shelf_content", "shelf_header", "chips_shelf", "more_drawer")) {
                    val element = args.getOrNull(2)
                    val serializer = binding.serializer
                    if (element != null && serializer != null && serializer.declaringClass.isInstance(element)) {
                        (serializer.invoke(element) as? ByteArray)?.takeIf { it.size <= 1_048_576 }?.let { String(it, Charsets.ISO_8859_1) }
                    } else null
                } else null
                if (!SocialContentPolicy.hideYoutube(path, enabled, feed, payload)) return result
                val wrapper = binding.factory.invoke(null, args.getOrNull(0)) ?: return result
                val replacement = binding.component.get(wrapper) ?: return result
                if (binding.returnType.isInstance(replacement)) replacement else result
            }
            else -> original()
        }
    }

    private fun rtbBinding(rule: AppRule): RtbBinding {
        val bindings = SocialPresets.bindings(rule)
        require(bindings.keys.all { it in setOf("main", "empty") || it.matches(Regex("type[0-9]+")) })
        val method = resolve(bindings.getValue("main"))
        val descriptor = bindings.getValue("empty")
        val owner = descriptor.substringAfter('L').substringBefore(';').replace('/', '.')
        require(!owner.startsWith("android.") && !owner.startsWith("java."))
        val type = Class.forName(owner, false, loader)
        val field = type.getDeclaredField(descriptor.substringAfter(";->").substringBefore(':'))
        require(Modifier.isStatic(field.modifiers) && field.type == type && method.returnType.isAssignableFrom(type))
        require(descriptor.substringAfter(':') == "L${owner.replace('.', '/')};")
        field.isAccessible = true
        val empty = requireNotNull(field.get(null))
        val types = bindings.filterKeys { it.startsWith("type") }.values.toSet()
        require(types.size in 1..12 && types.all { it.startsWith("com.x.models.timelines.items.") })
        val item = method.parameterTypes.indices.single { method.parameterTypes[it].name.startsWith("com.x.models.timelines.items.") }
        return RtbBinding(item, types, empty)
    }

    private fun componentBinding(rule: AppRule): ComponentBinding {
        val bindings = SocialPresets.bindings(rule)
        require(bindings.keys.all { it in setOf("main", "factory", "height", "touch", "serializer") })
        val parser = resolve(bindings.getValue("main"))
        require(SocialPresets.accepts(rule.id, MethodSignature.parse(bindings.getValue("main"))))
        val context = parser.parameterTypes[1]
        val path = instanceFields(context).single { it.type == StringBuilder::class.java }
        val factory = resolve(bindings.getValue("factory"))
        require(Modifier.isStatic(factory.modifiers) && Modifier.isPublic(factory.modifiers) &&
            factory.parameterTypes.contentEquals(arrayOf(parser.parameterTypes[0])))
        val output = factory.returnType.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.single()
        require(parser.returnType.isAssignableFrom(output.type))
        output.isAccessible = true
        val height = bindings["height"]?.let { boundField(it, context, "java.lang.Integer") }
        val touch = bindings["touch"]?.let { boundField(it, context) }
        if (touch != null) require(touch.type.isInterface && touch.type.methods.any {
            it.returnType == Boolean::class.javaPrimitiveType && it.parameterTypes.map(Class<*>::getName).let { params ->
                params.size == 2 && params[0] in setOf("androidx.recyclerview.widget.RecyclerView", "android.support.v7.widget.RecyclerView") && params[1] == "android.view.MotionEvent"
            }
        })
        val serializer = bindings["serializer"]?.let(::resolve)?.also {
            require(!Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == ByteArray::class.java)
        }
        return ComponentBinding(path, factory, output, parser.returnType, height, touch, serializer)
    }
    private fun boundField(descriptor: String, owner: Class<*>, expected: String? = null): Field {
        require(descriptor.startsWith("L${owner.name.replace('.', '/')};->"))
        val name = descriptor.substringAfter(";->").substringBefore(':')
        require(name.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*")))
        val field = owner.getDeclaredField(name)
        require(!Modifier.isStatic(field.modifiers) && (expected == null || field.type.name == expected))
        // Validate the type suffix as well; never silently accept a stale field name.
        val type = if (field.type.isArray) field.type.name.replace('.', '/') else "L${field.type.name.replace('.', '/')};"
        require(descriptor.substringAfter(':') == type)
        return field.apply { isAccessible = true }
    }
    private fun resolve(descriptor: String, targetLoader: ClassLoader = loader): Method {
        val q = MethodSignature.parse(descriptor)
        val method = MethodResolver.resolve(AppRule("social-binding", "社交应用适配依赖", query = q, descriptor = descriptor), targetLoader)
        method.isAccessible = true
        return method
    }
    private fun instanceFields(type: Class<*>): List<Field> = fields.getOrPut(type) {
        generateSequence(type as Class<*>?) { it.superclass }.take(8).flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.take(128)
            .mapNotNull { runCatching { it.apply { isAccessible = true } }.getOrNull() }.toList()
    }

    internal fun post(model: Any?): SocialContentPolicy.Post {
        if (model == null || !(model.javaClass.name.startsWith(SocialPresets.POST_PACKAGE) ||
            model.javaClass.name.startsWith("com.x.models.timelines.items."))) return SocialContentPolicy.Post.UNKNOWN
        var organic = false
        var ambiguous = false
        for (field in instanceFields(model.javaClass)) {
            val value = field.get(model) ?: continue
            if (value.javaClass.name.endsWith("PromotedMetadata")) return SocialContentPolicy.Post.PROMOTED
            if (value is CharSequence) {
                when (SocialContentPolicy.entry(value)) {
                    SocialContentPolicy.Post.PROMOTED -> return SocialContentPolicy.Post.PROMOTED
                    SocialContentPolicy.Post.ORGANIC -> organic = true
                    SocialContentPolicy.Post.UNKNOWN -> if (value.length <= 256 && value.contains("promoted", true)) ambiguous = true
                }
            }
        }
        if (organic && !ambiguous) return SocialContentPolicy.Post.ORGANIC
        return when {
            hasPromotedAction(model, typedOnly = organic) -> SocialContentPolicy.Post.PROMOTED
            organic -> SocialContentPolicy.Post.ORGANIC
            else -> SocialContentPolicy.Post.UNKNOWN
        }
    }
    private fun hasPromotedAction(root: Any, typedOnly: Boolean): Boolean {
        val queue = java.util.ArrayDeque<Pair<Any, Int>>()
        val visited = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        queue.add(root to 0)
        var examined = 0
        while (queue.isNotEmpty() && examined < 160) {
            val (value, depth) = queue.removeFirst()
            if (depth > 5) continue
            val text = when (value) { is Enum<*> -> value.name; is String -> value; else -> null }
            if (text != null) {
                // A normal post may quote an action name in its text. Only a typed action can
                // override an already-confirmed organic entry; unknown models keep the fallback.
                if ((!typedOnly || value is Enum<*> || value.javaClass.name == "com.x.models.PostActionType") &&
                    SocialContentPolicy.promotedAction(text, value.javaClass.name == "com.x.models.PostActionType")) return true
                continue
            }
            if (!visited.add(value)) continue
            examined++
            val children: Sequence<Any?> = when (value) {
                is Collection<*> -> value.asSequence().take(24)
                is Array<*> -> value.asSequence().take(24)
                is Map<*, *> -> value.values.asSequence().take(24)
                else -> if (value.javaClass.name.startsWith("com.x.")) instanceFields(value.javaClass).asSequence().map { it.get(value) } else emptySequence()
            }
            children.filterNotNull().forEach { if (queue.size < 256) queue.add(it to depth + 1) }
        }
        return false
    }
    private fun filterVideo(rule: AppRule, args: Array<Any?>) {
        val list = args.getOrNull(1) as? List<*> ?: return
        if (list.size !in 3..255) return
        val classified = list.map(::post)
        if (classified.none { it == SocialContentPolicy.Post.PROMOTED } || classified.none { it == SocialContentPolicy.Post.ORGANIC }) return
        if (Throwable().stackTrace.take(48).none { it.className.startsWith("com.x.video.tab.") }) return
        val kept = list.filterIndexed { i, _ -> classified[i] != SocialContentPolicy.Post.PROMOTED }
        val declared = resolve(SocialPresets.primaryDescriptor(rule)).parameterTypes[1]
        val copy = listCopy(list, declared, kept) ?: return
        val verify = copy as? List<*> ?: return
        if (verify.size != kept.size || verify.indices.any { verify[it] !== kept[it] }) return
        args[1] = copy
    }
    /** Preserve immutable host lists: build a new list through its own builder, never edit the input. */
    @Suppress("UNCHECKED_CAST")
    internal fun listCopy(original: List<*>, declared: Class<*>, kept: List<*>): Any? {
        if (declared.isAssignableFrom(ArrayList::class.java)) return ArrayList(kept)
        val apis = copyApis.getOrPut(original.javaClass) {
            val types = namespaceTypes(original.javaClass)
            val persistent = types.filter { it.isInterface }
            fun isPersistent(type: Class<*>) = persistent.any { it.isAssignableFrom(type) }
            types.flatMap { it.declaredMethods.toList() }.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic &&
                it.parameterCount == 0 && it.returnType.name.startsWith("kotlinx.collections.immutable.") &&
                List::class.java.isAssignableFrom(it.returnType) && !isPersistent(it.returnType) }.flatMap { builder ->
                namespaceTypes(builder.returnType).flatMap { it.declaredMethods.toList() }.filter {
                    !Modifier.isStatic(it.modifiers) && !it.isSynthetic && it.parameterCount == 0 && isPersistent(it.returnType)
                }.map { builder to it }
            }.distinct().onEach { it.first.isAccessible = true; it.second.isAccessible = true }
        }
        for ((builder, build) in apis) {
            val mutable = builder.invoke(original) as? MutableList<Any?> ?: continue
            if (mutable === original) continue
            mutable.clear(); mutable.addAll(kept)
            val result = build.invoke(mutable)
            if (declared.isInstance(result)) return result
        }
        return null
    }
    private fun namespaceTypes(root: Class<*>): List<Class<*>> {
        val seen = linkedSetOf<Class<*>>()
        fun visit(type: Class<*>?) {
            if (type == null || !seen.add(type) || seen.size > 32) return
            type.interfaces.forEach(::visit); visit(type.superclass)
        }
        visit(root)
        return seen.filter { it.name.startsWith("kotlinx.collections.immutable.") }
    }
    private data class ComponentBinding(val path: Field, val factory: Method, val component: Field,
        val returnType: Class<*>, val height: Field?, val touch: Field?, val serializer: Method?)
    private data class RtbBinding(val item: Int, val types: Set<String>, val empty: Any)
}
