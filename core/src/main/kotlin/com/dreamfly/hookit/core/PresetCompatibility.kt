package com.dreamfly.hookit.core

/** Reviewed relocation boundaries shared by DexKit and reflection. This is not a version guarantee. */
object PresetCompatibility {
    enum class Kind(val title: String) {
        EXACT("精确签名"), ANCHORED("字符串与结构"), CLASS_SHAPE("固定类与结构"),
        STRUCTURAL("专用结构定位"), RUNTIME("运行时入口")
    }
    data class Plan(
        val kind: Kind,
        val owner: String,
        val namespace: String? = null,
        val method: String? = null,
        val anchors: List<String> = emptyList(),
        val parameterNamespaces: Map<Int, String> = emptyMap(),
    ) {
        val relocates get() = kind == Kind.ANCHORED || kind == Kind.CLASS_SHAPE
        fun accepts(expected: MethodQuery, actual: MethodQuery): Boolean =
            (if (namespace == null) owner.isBlank() || actual.className == owner else actual.className.startsWith(namespace)) &&
                (method.isNullOrBlank() || actual.methodName == method) && actual.returnType == expected.returnType &&
                actual.parameters.size == expected.parameters.size && expected.parameters.indices.all { index ->
                    parameterNamespaces[index]?.let { prefix ->
                        actual.parameters[index].startsWith(prefix) && !actual.parameters[index].endsWith("[]")
                    } ?: (actual.parameters[index] == expected.parameters[index])
                }
    }

    // A namespace ends in '.', so similarly named packages cannot match. Shared log tags alone
    // never establish a role. This allowlist deliberately excludes "0", "user" and Kotlin errors.
    private val namespaces = mapOf(
        "music-cold-v1" to "com.tencent.qqmusic.business.ad.splash.config.",
        "music-hot-v1" to "com.tencent.qqmusic.business.ad.splash.config.",
        "music-vip" to "com.tencent.qqmusic.business.ad.splash.config.",
        "music-union" to "com.tencent.qqmusic.business.ad.splash.config.",
        "music-mask-q" to "com.tencent.qqmusic.business.ad.recommend.",
        "music-oneshot" to "com.tencent.qqmusic.business.ad.recommend.oneshot.",
        "music-oneshot-focus" to "com.tencent.qqmusic.business.ad.recommend.oneshot.",
        "music-player" to "com.tencent.qqmusic.business.ad.player.",
        "music-player-union" to "com.tencent.qqmusic.business.ad.player.",
        "music-long-free" to "com.tencent.qqmusic.business.ad.media.longaudio.",
        "music-long-dialog" to "com.tencent.qqmusic.business.ad.media.longaudio.",
        "music-search-ai" to "com.tencent.qqmusic.fragment.search.",
        PresetRuntimeTargets.MUSIC_PULL_COIN to "com.tencent.qqmusic.fragment.mymusic.my.mytabpull.",
        "mail-preload-v1" to "com.tencent.qqmail.advertise.",
        "jd-splash-v1" to "com.jingdong.app.mall.",
        "jd-message-pop" to "com.jingdong.common.messagepop.",
        "clipboard-count" to "com.baidu.input.clipboard.config.",
        "clipboard-cross" to "com.baidu.input.clipboard.datamanager.clipboard.",
        "clipboard-length" to "com.baidu.input.clipboard.manager.",
        "cam-type" to "com.intsig.comm.account_data.",
        "days-truth" to "com.clover.daysmatter.",
    )
    // AccountHelper also reads the expiry key but returns a duration in days.
    // Only AccountPreference supplies the timestamp; keep its owner while allowing renames.
    private val anchoredOwners = setOf("wps-merchandises", "wps-identity-async", "wps-privileges",
        "cam-new-card", "cam-no-ad", "cam-remove-ad", "cam-expire")
    // These roles have a semantic, unobfuscated owner and a distinctive typed result/callback.
    // Inspect all matching methods: an old spelling never wins over a second valid candidate.
    private val classShapes = setOf("wps-cache-merchandises", "wps-cache", "wps-en-list", "music-reward")
    private val parameterScopes = mapOf(
        "music-oneshot-focus" to mapOf(3 to "com.tencent.qqmusic.business.ad.recommend."),
        "music-reward" to mapOf(0 to "com.tme.qqmusic.qmkuikly.pages.atoms.next.placeholder."),
    )
    val fragileIds = setOf("music-player-switch",
        "music-download", "music-download-switch", "clipboard-query", "clipboard-sync-query",
        "clipboard-truncate", "clipboard-editor-counter", "wps-en-feature")

    private val recipes by lazy { PresetCatalog.entries.flatMap { it.rules }.associateBy { it.id } }
    fun owns(rule: AppRule): Boolean {
        if (rule.presetId != rule.id) return false
        val recipe = recipes[rule.id] ?: return false
        return recipe.query == rule.query && recipe.action == rule.action && recipe.argumentEquals == rule.argumentEquals &&
            (recipe.value == rule.value || PresetCatalog.customizable(rule.id))
    }

    fun plan(rule: AppRule): Plan {
        val q = rule.query
        fun exact(kind: Kind = Kind.EXACT) = Plan(kind, q.className, method = q.methodName)
        if (!owns(rule)) return exact()
        if (rule.action == HookAction.PRESET_AUX || rule.id == PresetRuntimeTargets.MUSIC_MY_PAGE) return exact(Kind.RUNTIME)
        if (QqMusicTargets.dynamic(rule) || SocialPresets.dynamic(rule)) return exact(Kind.STRUCTURAL)
        // R8 moves this synthetic listener between short top-level packages. The save-only
        // message, click signature and captured editor witness establish its role in the scanner.
        if (rule.id == "clipboard-save") return Plan(Kind.ANCHORED, "", method = "onClick", anchors = q.strings)
        if (rule.id in classShapes) return Plan(Kind.CLASS_SHAPE, q.className,
            parameterNamespaces = parameterScopes[rule.id].orEmpty())
        if (rule.id in namespaces || rule.id in anchoredOwners) return Plan(Kind.ANCHORED, q.className,
            namespace = namespaces[rule.id], anchors = q.strings,
            parameterNamespaces = parameterScopes[rule.id].orEmpty())
        return exact()
    }

    /** Generic rules never use a stored descriptor to widen their own search contract. */
    fun resolvedRule(rule: AppRule): AppRule? {
        if (!owns(rule)) return null
        val plan = plan(rule)
        if (plan.kind == Kind.STRUCTURAL || plan.kind == Kind.RUNTIME) return null
        val query = MethodSignature.parse(requireNotNull(rule.descriptor))
        require(plan.accepts(rule.query, query)) { "适配结果超出该功能的定位范围" }
        return rule.copy(query = query, presetId = null)
    }

    /** Clear legacy guesses during migration without discarding the user's switches or custom rules. */
    fun sanitize(profile: AppProfile): AppProfile = profile.copy(rules = profile.rules.map { rule ->
        if (rule.descriptor == null || !owns(rule)) rule else {
            val valid = runCatching {
                when {
                    QqMusicTargets.dynamic(rule) -> QqMusicTargets.resolvedRule(rule)
                    SocialPresets.dynamic(rule) -> SocialPresets.resolvedRule(rule)
                    else -> resolvedRule(rule)
                }
            }.isSuccess
            if (valid) rule else rule.copy(descriptor = null)
        }
    })
}
