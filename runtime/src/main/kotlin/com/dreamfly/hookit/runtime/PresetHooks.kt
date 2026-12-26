package com.dreamfly.hookit.runtime

import android.app.Activity
import android.text.InputFilter
import android.text.Spanned
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.widget.EditText
import android.widget.TextView
import com.dreamfly.hookit.core.*
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean

/** Version-pinned adapters. All reflection targets come from the reviewed APK recipes. */
internal class PresetHooks(private val config: AppProfile, private val loader: ClassLoader,
    private val sharedHelpers: PresetHooks? = null, private val failed: () -> Unit) {
    private val active = AtomicBoolean(true)
    companion object {
        private val lengthScope = ThreadLocal<Boolean>()
        private val clipboardSaveReads = ClipboardSaveReadScope<EditText, android.text.Editable>()
        private val clipboardLimits = ClipboardQueryLimits()
    }
    private val invocationLoader = ThreadLocal<ClassLoader>()
    private val quarantined = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val count get() = config.rules.find { it.id == "clipboard-count" && it.presetId != null && it.enabled }?.value?.toIntOrNull() ?: 5000
    private val length get() = config.rules.find { it.id == "clipboard-length" && it.presetId != null && it.enabled }?.value?.toIntOrNull() ?: 50000
    private val musicCleanupDelegate = lazy { sharedHelpers?.musicCleanup ?: MusicMyPageCleanup(config, loader, failed) }
    private val musicCleanup: MusicMyPageCleanup by musicCleanupDelegate
    // DTOs and callback interfaces belong to the method's defining loader. Sharing these
    // across independently loaded copies of the host creates incompatible return objects.
    private val wpsDelegate: Lazy<WpsUnlock> = lazy { sharedHelpers?.takeIf { it.loader === loader }?.wps ?: WpsUnlock(config, loader, failed) }
    private val lexisDelegate: Lazy<LexisVip> = lazy { sharedHelpers?.takeIf { it.loader === loader }?.lexis ?: LexisVip(config, loader, failed) }
    private val wps: WpsUnlock by wpsDelegate
    private val lexis: LexisVip by lexisDelegate
    private val socialDelegate = lazy { SocialPresetHooks(config, loader, failed) }
    private val social: SocialPresetHooks by socialDelegate
    fun disable() {
        active.set(false)
        if (musicCleanupDelegate.isInitialized()) musicCleanup.disable()
        if (wpsDelegate.isInitialized()) wps.disable()
        if (lexisDelegate.isInitialized()) lexis.disable()
        if (socialDelegate.isInitialized()) social.disable()
    }

    fun installHelpers(backend: HookBackend): List<HookLease> {
        val leases = mutableListOf<HookLease>()
        leases += musicCleanup.installHelpers(backend)
        leases += activityRedirects(backend)
        val queries = config.rules.filter { it.id in setOf("clipboard-query", "clipboard-sync-query") &&
            it.presetId != null && it.enabled && it.descriptor != null }
        if (queries.isNotEmpty()) {
            val installedMethods = mutableSetOf<java.lang.reflect.Method>()
            val daoNames = queries.map { if (it.id == "clipboard-query") "RecentClipboardEntityDao" else "ClipboardEntityDao" }
            daoNames.distinct().forEach { daoName ->
                try {
                    val method = ClipboardQueryBridge.limitMethod(klass("com.baidu.input.clipboard.datamanager.db.dao.$daoName"))
                    if (method !in installedMethods) {
                        leases += backend.installContext(method) { _, args, original ->
                            if (active.get()) args[0] = clipboardLimits.adjust(args[0] as Int)
                            original()
                        }
                        installedMethods += method
                    }
                } catch (_: Exception) { failed() } catch (_: LinkageError) { failed() }
            }
        }
        if (config.rules.any { it.id == "clipboard-save" && it.presetId != null && it.enabled && it.descriptor != null }) {
            try {
                val getText = EditText::class.java.declaredMethods.single {
                    it.name == "getText" && it.parameterCount == 0 && it.returnType == android.text.Editable::class.java
                }
                leases += backend.installContext(getText) { receiver, _, original ->
                    if (active.get() && receiver is EditText) clipboardSaveReads.replacement(receiver) ?: original()
                    else original()
                }
            } catch (_: Exception) { failed() } catch (_: LinkageError) { failed() }
        }
        if (config.rules.none { it.id == "clipboard-length" && it.presetId != null && it.enabled && it.descriptor != null }) return leases
        try {
        val filter = InputFilter.LengthFilter::class.java.getDeclaredMethod("filter", CharSequence::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Spanned::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        leases += backend.installContext(filter) { _, args, original ->
            if (!active.get() || "clipboard-length" in quarantined || lengthScope.get() != true) original() else {
                // The host calls toString() unconditionally; Android's null means "accept all".
                lengthScope.set(false)
                try {
                    HookRecovery.invoke(original, { quarantined.add("clipboard-length"); failed() }) {
                        val source = args[0] as CharSequence
                        InputFilter.LengthFilter(length).filter(source, args[1] as Int, args[2] as Int,
                            args[3] as Spanned, args[4] as Int, args[5] as Int)
                            ?: source.subSequence(args[1] as Int, args[2] as Int)
                    }
                } finally { lengthScope.set(true) }
            }
        }
        } catch (_: Exception) { failed() } catch (_: LinkageError) { failed() }
        return leases
    }

    internal fun installSocialHelpers(backend: HookBackend, loaders: List<ClassLoader>): SocialPresetHooks.HelperInstallation =
        if (config.packageName in setOf(SocialPresets.X, SocialPresets.YOUTUBE)) social.installHelpers(backend, loaders)
        else SocialPresetHooks.HelperInstallation(emptyList())

    /**
     * 保护页跳转的两个宿主都不亲自调用 `Activity.startActivity`：京东把跳转交给 `BaseDesJump$1`，
     * 淘宝交给 `Nav`，两者持有的往往只是 Application Context，虚拟分派落到 `ContextImpl`，
     * 只挂 `Activity.startActivity` 等于没挂。`Instrumentation.execStartActivity` 是所有 Activity
     * 启动的唯一收口，方法名稳定、参数里一定带 Intent，按名字反射即可跨版本取到。
     */
    private fun activityRedirects(backend: HookBackend): List<HookLease> {
        val enabled = config.rules.any { it.enabled && it.presetId == it.id &&
            it.id in setOf(ActivityRedirectPolicy.TAOBAO_DETAIL, ActivityRedirectPolicy.JD_DETAIL) }
        if (!enabled) return emptyList()
        val leases = mutableListOf<HookLease>()
        fun install(method: java.lang.reflect.Method) {
            val lease = runCatching {
                backend.installContext(method) { receiver, args, original ->
                    if (!active.get()) return@installContext original()
                    val index = args.indexOfFirst { it is android.content.Intent }
                    val intent = args.getOrNull(index) as? android.content.Intent
                    val target = intent?.component?.className
                    if (!ActivityRedirectPolicy.targetsGuard(config.packageName, target)) return@installContext original()
                    val source = (receiver as? Activity)?.javaClass?.name
                        ?: (args.firstOrNull { it is Activity } as? Activity)?.javaClass?.name
                        ?: TopActivity.resumedName()
                    if (ActivityRedirectPolicy.shouldBlock(config.packageName, source, target, intent)) null else original()
                }
            }.getOrNull() ?: return
            leases += lease
        }
        listOf(
            Activity::class.java.getDeclaredMethod("startActivity", android.content.Intent::class.java),
            Activity::class.java.getDeclaredMethod("startActivity", android.content.Intent::class.java, android.os.Bundle::class.java),
            Activity::class.java.getDeclaredMethod("startActivityForResult", android.content.Intent::class.java, Int::class.javaPrimitiveType),
            Activity::class.java.getDeclaredMethod("startActivityForResult", android.content.Intent::class.java,
                Int::class.javaPrimitiveType, android.os.Bundle::class.java),
        ).forEach { method -> runCatching { install(method) } }
        android.app.Instrumentation::class.java.declaredMethods
            .filter { it.name == "execStartActivity" && it.parameterTypes.any { type -> type == android.content.Intent::class.java } }
            .forEach { method -> runCatching { install(method) } }
        return leases
    }

    fun invoke(rule: AppRule, receiver: Any?, args: Array<Any?>, original: () -> Any?): Any? {
        if (!active.get() || rule.id in quarantined) return original()
        val previous = invocationLoader.get()
        invocationLoader.set(receiver?.javaClass?.classLoader ?: loader)
        return try {
            // WPS performs adapter recovery before invoking host callbacks. Wrapping the delivery
            // in another recovery block would swallow callback failures and replay the host method.
            if (rule.id.startsWith("wps-")) wps.invoke(rule.id, receiver, args, original)
            else HookRecovery.invoke(original, {
                quarantined.add(rule.id); failed()
            }) { proceed ->
                if (SocialPresets.owns(rule)) social.invoke(rule, receiver, args, proceed)
                else dispatch(rule, receiver, args, proceed)
            }
        }
        finally { if (previous == null) invocationLoader.remove() else invocationLoader.set(previous) }
    }

    private fun dispatch(rule: AppRule, receiver: Any?, args: Array<Any?>, original: () -> Any?): Any? = when (rule.id) {
        PresetRuntimeTargets.MUSIC_PULL_COIN -> if (MusicCoinDestination.matches(args.getOrNull(1) as? String)) null else original()
        PresetRuntimeTargets.MUSIC_MY_PAGE -> original().also {
            (receiver as? android.view.View)?.let(musicCleanup::onAttached)
        }
        "jd-feed" -> {
            val items = original() as? List<*>
            items?.let { ArrayList(it.filterNot { item -> item != null && field(item, "source") == "1" }) }
        }
        "taobao-detail-guard" -> skipTaobaoGuard(receiver, (receiver as? Activity)?.intent, original)
        "taobao-detail-guard-new" -> skipTaobaoGuard(receiver, args.firstOrNull() as? android.content.Intent, original)
        "clipboard-query", "clipboard-sync-query" -> clipboardLimits.within(count, original)
        "clipboard-cross" -> { if (args[0] != null) args[0] = count; original() }
        "clipboard-counter" -> { setField(requireNotNull(receiver), "d", count); original() }
        "clipboard-length" -> {
            val previous = lengthScope.get()
            lengthScope.set(true)
            try { original() } finally { if (previous == null) lengthScope.remove() else lengthScope.set(previous) }
        }
        "clipboard-editor" -> original().also {
            val edit = field(requireNotNull(receiver), "e") as EditText
            edit.filters = edit.filters.filterNot { it is InputFilter.LengthFilter }.toTypedArray() + InputFilter.LengthFilter(length)
        }
        "clipboard-editor-counter" -> {
            val size = args[1] as Int
            val text = SpannableString("$size/$length")
            if (size > length - 10) text.setSpan(ForegroundColorSpan(android.graphics.Color.RED), 0, size.toString().length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            (args[0] as TextView).text = text
            null
        }
        "clipboard-save" -> saveClipboard(requireNotNull(receiver), original)
        else -> when {
            lexis.matches(rule.id) -> lexis.invoke(rule.id, args, original)
            else -> original()
        }
    }

    /** 保护页 H5 落地即结束：不进入 WebView，也不改变全局未成年人模式。 */
    private fun skipTaobaoGuard(receiver: Any?, intent: android.content.Intent?, original: () -> Any?): Any? {
        if (!ActivityRedirectPolicy.isTaobaoGuard(intent)) return original()
        (receiver as? Activity)?.finish()
        return null
    }

    private fun saveClipboard(listener: Any, original: () -> Any?): Any? {
        val activity = field(listener, "a") as Activity
        val editor = field(activity, "e") as EditText
        val text = editor.text.toString()
        val preview = ClipboardSavePreview.create(text, length) ?: return original()
        // In the verified listener the first read is used only for empty/7000-character
        // validation. Both persistence branches read the editor again before copying the DTO.
        // Keep those native DTO, encryption, DAO and notification paths intact across R8 moves.
        return clipboardSaveReads.within(editor, android.text.SpannableStringBuilder(preview), original)
    }

    private fun klass(name: String): Class<*> = try { Class.forName(name, false, invocationLoader.get() ?: loader) }
        catch (_: ClassNotFoundException) { Class.forName(name, false, loader) }
    private fun field(target: Any, name: String): Any? = fields(target.javaClass, name).get(target)
    private fun setField(target: Any, name: String, value: Any?) = fields(target.javaClass, name).set(target, value)
    private fun fields(type: Class<*>, name: String): java.lang.reflect.Field {
        var current: Class<*>? = type
        while (current != null) {
            try { return current.getDeclaredField(name).apply { isAccessible = true } }
            catch (_: NoSuchFieldException) { current = current.superclass }
        }
        throw NoSuchFieldException(name)
    }
    private fun call(target: Any, name: String, vararg args: Any?): Any? = invoke(target.javaClass, target, name, args)
    private fun static(owner: String, name: String, vararg args: Any?): Any? = invoke(klass(owner), null, name, args)
    private fun invoke(type: Class<*>, target: Any?, name: String, args: Array<out Any?>): Any? {
        val methods = generateSequence(type) { it.superclass }.flatMap { it.declaredMethods.asSequence() }.filter {
            it.name == name && it.parameterCount == args.size && it.parameterTypes.zip(args).all { (type, value) ->
                value == null && !type.isPrimitive || value != null && (type.isInstance(value) ||
                    type == Int::class.javaPrimitiveType && value is Int || type == Long::class.javaPrimitiveType && value is Long ||
                    type == Boolean::class.javaPrimitiveType && value is Boolean)
            }
        }.toList()
        val method = methods.firstOrNull() ?: throw NoSuchMethodException("${type.name}.$name")
        return try { method.isAccessible = true; method.invoke(target, *args) }
        catch (e: InvocationTargetException) { throw e.targetException }
    }
}
