/* SPDX-License-Identifier: GPL-3.0-only
 * Adapted from MrxSiN/TwitterHideAds and MrxSiN/YouTubeHideAds.
 * See docs/social-presets/NOTICE.md for sources and port boundaries.
 */
package com.dreamfly.hookit.core

/** Social presets are located by structure in the manager, never by scanning the host at startup. */
object SocialPresets {
    const val X = "com.twitter.android"
    const val YOUTUBE = "com.google.android.youtube"
    const val X_PROMOTED = "x-promoted"
    const val X_VIDEO = "x-video"
    const val X_RTB = "x-rtb"
    const val YT_VIDEO = "yt-video-activation"
    const val YT_LAYOUT = "yt-video-layout"
    const val YT_SHORTS_ADS = "yt-shorts-ad-selection"
    const val YT_ADS = "yt-feed-ads"
    const val YT_PREMIUM = "yt-premium-components"
    const val YT_PREMIUM_MEASURE = "yt-premium-measure"
    const val YT_SHORTS = "yt-feed-shorts"
    const val YT_POSTS = "yt-feed-posts"
    const val YT_GAMES = "yt-games"
    const val YT_SHORTS_ACTIONS = "yt-shorts-actions"
    const val YT_FULLSCREEN = "yt-fullscreen"
    const val YT_PANEL = "yt-shopping-panel"
    const val YT_PREVIEWS = "yt-feed-previews"
    const val YT_TOPICS = "yt-feed-topics"
    const val POST_PACKAGE = "com.x.urt.items.post."
    const val COMPOSER = "androidx.compose.runtime.Composer"
    val componentIds = setOf(YT_ADS, YT_PREMIUM, YT_SHORTS, YT_POSTS, YT_GAMES, YT_SHORTS_ACTIONS, YT_PREVIEWS, YT_TOPICS)
    private val details = mutableMapOf<String, PresetFeature>()
    private fun rule(id: String, title: String, category: String, description: String,
        query: MethodQuery, enabled: Boolean = true): AppRule {
        details[id] = PresetFeature(category, description)
        return AppRule(id, title, enabled, query = query, action = HookAction.PRESET,
            failurePolicy = FailurePolicy.QUARANTINE_SESSION, presetId = id)
    }
    private val parser = MethodQuery(strings = listOf("Element missing correct type extension", "Element missing type"))
    val entries = listOf(
        AppPreset(X, "X / Twitter", "结构适配", 0, null, "过滤信息流和视频流中的推广内容", listOf(
            rule(X_PROMOTED, "信息流推广", "广告过滤", "移除时间线中的推广帖子，保留普通帖子和回复",
                MethodQuery(className = "com.x.urt.items.post")),
            rule(X_VIDEO, "视频流推广", "广告过滤", "从视频列表移除推广内容，保留正常视频和翻页位置",
                MethodQuery(className = "com.x.urt")),
            rule(X_RTB, "第三方推广卡片", "广告过滤", "移除首页中的第三方竞价广告，保留普通推荐",
                MethodQuery(className = "com.x.models.timelines.items", strings = listOf("UrtTimelineRtb")))
        )),
        AppPreset(YOUTUBE, "YouTube", "结构适配", 0, null, "去除播放广告、推广内容和多余栏目", listOf(
            rule(YT_VIDEO, "视频广告请求", "广告过滤", "阻止视频开始前和播放中的广告",
                MethodQuery(strings = listOf("TriggerBundle doesn't have the required metadata specified by the trigger ",
                    "Ping migration no associated ping bindings for activated trigger: "))),
            rule(YT_LAYOUT, "视频广告画面", "广告过滤", "移除播放器中的广告画面",
                MethodQuery(strings = listOf("Bootstrapped layout construction resulted in non PlayerBytesLayout. PlayerAds count: "))),
            rule(YT_SHORTS_ADS, "Shorts 广告", "广告过滤", "关闭 Shorts 播放过程中插入的广告",
                MethodQuery(strings = listOf("startAdSelection received minTsla is empty, return early",
                    "MaybeStartAdSelection() received.  sequenceItemAdSelectionRenderer is null: "))),
            rule(YT_ADS, "首页与搜索广告", "广告过滤", "移除推荐流、搜索结果中的广告卡片和购物推广", parser),
            rule(YT_PREMIUM, "Premium 推广卡片", "推广精简", "隐藏付费订阅推广，保留订阅管理页面", parser),
            rule(YT_PREMIUM_MEASURE, "Premium 推广横幅", "推广精简", "收起页面中的 Premium 促销横幅",
                MethodQuery("com.google.android.apps.youtube.app.red.presenter.CompactYpcOfferModuleView", "onMeasure", "void", listOf("int", "int"))),
            rule(YT_FULLSCREEN, "全屏推广弹窗", "推广精简", "关闭全屏广告和插屏推广，保留普通对话框",
                MethodQuery(className = "com.google.android.youtube")),
            rule(YT_PANEL, "购物推广面板", "推广精简", "关闭视频中的购物推广面板", MethodQuery(strings = listOf(
                "EngagementPanelController: cannot show EngagementPanel before EngagementPanelController.init() has been called."))),
            rule(YT_SHORTS, "首页 Shorts 栏目", "推荐页精简", "隐藏推荐流中的短视频栏目，仍可打开 Shorts 页面", parser, false),
            rule(YT_POSTS, "首页社区帖子", "推荐页精简", "隐藏推荐流中的社区帖子，保留视频和评论", parser),
            rule(YT_GAMES, "小游戏推荐", "推荐页精简", "隐藏小游戏推荐卡片和游戏栏目", parser),
            rule(YT_PREVIEWS, "视频预览推荐", "推荐页精简", "隐藏“发现带预览的视频”栏目，保留普通推荐", parser),
            rule(YT_TOPICS, "更多主题推荐", "推荐页精简", "隐藏“探索更多主题”栏目，保留历史记录筛选", parser),
            rule(YT_SHORTS_ACTIONS, "Shorts 购物入口", "Shorts 精简", "隐藏商品标签和购物入口，保留点赞、评论和分享", parser)
        ))
    )
    private val recipes by lazy { entries.flatMap { it.rules }.associateBy { it.id } }
    fun feature(id: String?): PresetFeature? = details[id]
    fun owns(rule: AppRule): Boolean = rule.presetId == rule.id && recipes[rule.id]?.let {
        it.query == rule.query && it.action == rule.action && it.value == rule.value
    } == true
    fun dynamic(rule: AppRule) = owns(rule) && rule.id != YT_PREMIUM_MEASURE

    /**
     * A structural recipe may need more than one method (renderer siblings or an empty-component
     * factory). Bindings stay inside the fingerprinted adaptation result, with a 2 KiB wire limit.
     * The first line is always the actual intercepted DEX method. Following lines are named,
     * separately validated dependencies; they are never executed as text.
     */
    fun primaryDescriptor(rule: AppRule): String = requireNotNull(rule.descriptor).substringBefore('\n')
    fun bindings(rule: AppRule): Map<String, String> {
        require(owns(rule)) { "非内置社交应用规则" }
        val text = requireNotNull(rule.descriptor)
        require(text.length <= 2048)
        val lines = text.split('\n')
        val result = linkedMapOf("main" to lines.first())
        for (line in lines.drop(1)) {
            val split = line.indexOf('=')
            require(split in 1..24) { "适配依赖格式无效" }
            val key = line.substring(0, split)
            require(key.matches(Regex("[a-z][a-z0-9]*")) && key !in result)
            result[key] = line.substring(split + 1)
        }
        return result
    }
    fun encode(primary: String, dependencies: Map<String, String> = emptyMap()): String? =
        (listOf(primary) + dependencies.map { "${it.key}=${it.value}" }).joinToString("\n").takeIf { it.length <= 2048 }

    /** Only exact shipped recipes can use structural signatures; custom rules retain exact checks. */
    fun resolvedRule(rule: AppRule): AppRule? {
        if (!dynamic(rule)) return null
        val descriptor = primaryDescriptor(rule)
        val query = MethodSignature.parse(descriptor)
        require(accepts(rule.id, query)) { "社交应用适配结果与功能不匹配" }
        validateBindings(rule, query)
        return rule.copy(query = query, descriptor = descriptor, presetId = null)
    }
    private fun validateBindings(rule: AppRule, main: MethodQuery) {
        val all = bindings(rule)
        require(all.size <= 17)
        fun method(key: String): MethodQuery = MethodSignature.parse(all.getValue(key)).also {
            require(!it.className.startsWith("android.") && !it.className.startsWith("java.") && !it.className.startsWith("dalvik."))
        }
        fun field(key: String, owner: String? = null) {
            val value = all.getValue(key)
            require(value.matches(Regex("L[A-Za-z_$][A-Za-z0-9_$/]*;->[A-Za-z_$][A-Za-z0-9_$]*:L[A-Za-z_$][A-Za-z0-9_$/]*;")))
            if (owner != null) require(value.startsWith("L${owner.replace('.', '/')};->"))
        }
        when (rule.id) {
            X_PROMOTED -> {
                require(all.keys.all { it == "main" || it.matches(Regex("render[0-9]+")) })
                require(all.values.distinct().size == all.size)
                all.keys.filter { it != "main" }.forEach { require(renderShape(method(it))) }
            }
            X_RTB -> {
                require(all.keys.all { it in setOf("main", "empty") || it.matches(Regex("type[0-9]+")) })
                field("empty")
                val types = all.filterKeys { it.startsWith("type") }.values
                require(types.size in 1..12 && types.all { it.startsWith("com.x.models.timelines.items.") && it.matches(Regex("[A-Za-z0-9_.$]+")) })
            }
            in componentIds -> {
                require(all.keys.all { it in setOf("main", "factory", "height", "touch", "serializer") })
                val factory = method("factory")
                require(factory.parameters == listOf(main.parameters[0]) && isReference(factory.returnType))
                for (key in listOf("height", "touch")) if (key in all) field(key, main.parameters[1])
                if ("serializer" in all) require(method("serializer").let { it.returnType == "byte[]" && it.parameters.isEmpty() })
            }
            YT_PANEL -> {
                require(all.keys == setOf("main", "identifier"))
                require(method("identifier").let { it.parameters == listOf(main.parameters[0]) && it.returnType == "java.lang.String" })
            }
            else -> require(all.keys == setOf("main"))
        }
    }
    fun accepts(id: String, q: MethodQuery): Boolean {
        if (q.className.startsWith("android.") || q.className.startsWith("java.") ||
            q.className.startsWith("dalvik.") || q.className.startsWith("com.dreamfly.hookit.")) return false
        return when (id) {
            X_PROMOTED -> renderShape(q)
            X_VIDEO -> videoShape(q)
            X_RTB -> isReference(q.returnType) && q.parameters.count { it.startsWith("com.x.models.timelines.items.") } == 1
            YT_VIDEO, YT_LAYOUT -> q.returnType == "void" && q.parameters.size == 1 && isReference(q.parameters[0])
            YT_SHORTS_ADS -> q.returnType == "void" && q.parameters.isEmpty()
            YT_FULLSCREEN -> q.returnType == "void" && q.parameters.size == 2 && q.parameters[0] == "byte[]" && isReference(q.parameters[1])
            YT_PANEL -> isReference(q.returnType) && q.parameters.size == 4 && q.parameters.take(2).all(::isReference) && q.parameters.drop(2) == listOf("boolean", "boolean")
            in componentIds -> q.parameters.size == 6 && isReference(q.returnType) &&
                isReference(q.parameters[0]) && isReference(q.parameters[1])
            else -> false
        }
    }
    fun renderShape(q: MethodQuery): Boolean {
        val composer = q.parameters.indexOf(COMPOSER)
        return q.returnType == "void" && q.parameters.firstOrNull()?.startsWith(POST_PACKAGE) == true &&
            composer >= 1 && q.parameters.size - composer in 2..3 && q.parameters.drop(composer + 1).all { it == "int" }
    }
    fun videoShape(q: MethodQuery): Boolean = q.className.substringBeforeLast('.') == "com.x.urt" &&
        q.returnType.startsWith("com.x.urt.") && q.parameters.size in 4..8 && q.parameters[0] == q.returnType &&
        (q.parameters[1] == "java.util.List" || q.parameters[1].startsWith("kotlinx.collections.immutable.")) &&
        "boolean" in q.parameters.drop(2) && "int" in q.parameters.drop(2)
    fun isReference(type: String) = type !in setOf("void", "boolean", "byte", "short", "int", "long", "float", "double", "char")
}
