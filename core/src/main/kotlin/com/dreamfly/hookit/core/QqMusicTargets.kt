package com.dreamfly.hookit.core

/** Narrow signature boundaries for QQ Music recipes whose owners/parameter classes are obfuscated. */
object QqMusicTargets {
    const val PACKAGE = "com.tencent.qqmusic"
    const val BANNER_PACKAGE = "$PACKAGE.business.ad.recommend.banner."
    const val MODE_PACKAGE = "$PACKAGE.business.ad.vipearningmode."
    const val HEADER_PACKAGE = "$PACKAGE.ui.desktopheader."
    const val LOGO_ASSET = "pag/ai_agent_logo_search_input.pag"
    val bannerMarkers = mapOf(
        "music-bid" to "[checkAndRequestYiFlow] 触发来源=",
        "music-slot" to "[showReadySlot] 推荐数据未就绪，跳过, triggerSource=",
    )
    private val ids = bannerMarkers.keys + setOf("music-free", "music-free-icon", "music-header")

    fun dynamic(rule: AppRule): Boolean = rule.presetId == rule.id && rule.id in ids &&
        PresetCatalog.find(PACKAGE)?.rules?.find { it.id == rule.id }?.let {
            it.query == rule.query && it.action == rule.action && it.value == rule.value
        } == true

    /** Validate stored scan results again before reflection; arbitrary custom rules cannot opt in. */
    fun resolvedRule(rule: AppRule): AppRule? {
        if (!dynamic(rule)) return null
        val query = MethodSignature.parse(requireNotNull(rule.descriptor))
        require(accepts(rule.id, query)) { "QQ 音乐适配结果与功能不匹配" }
        return rule.copy(query = query, presetId = null)
    }

    fun accepts(id: String, query: MethodQuery): Boolean = when (id) {
        in bannerMarkers -> query.className.startsWith(BANNER_PACKAGE) &&
            query.returnType == (if (id == "music-bid") "void" else "boolean") &&
            query.parameters.size == 5 && query.parameters[0] == "java.util.ArrayList" &&
            query.parameters[1].startsWith("$PACKAGE.modular.module.musichall.views.") &&
            query.parameters[2] == "boolean" && query.parameters[3] == "java.lang.Boolean" &&
            query.parameters[4] == "${BANNER_PACKAGE}YiFlowTriggerSource"
        "music-free", "music-free-icon" -> query.className.startsWith(MODE_PACKAGE) &&
            query.returnType == "boolean" && query.parameters.isEmpty()
        "music-header" -> query.className.startsWith(HEADER_PACKAGE) &&
            query.returnType == "void" && query.parameters == listOf("boolean")
        else -> false
    }
}
