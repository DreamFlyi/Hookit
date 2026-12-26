package com.dreamfly.hookit.core

data class PresetOption(
    val id: String,
    val title: String,
    val description: String,
    val rules: List<AppRule>,
    val category: String = "功能设置",
) {
    val enabled get() = rules.all { it.enabled }
    val partial get() = !enabled && rules.any { it.enabled }
}

/** User-facing controls group related interception points without changing stored rule identities. */
object PresetOptions {
    fun groups(profile: AppProfile): List<PresetOption> {
        val rules = profile.rules.filter { it.presetId != null }
        val result = mutableListOf<PresetOption>()
        fun group(id: String, title: String, description: String, matches: (AppRule) -> Boolean) {
            val selected = rules.filter(matches)
            if (selected.isNotEmpty()) result += PresetOption(id, title, description, selected, category(profile.packageName, id))
        }
        fun ids(id: String, title: String, description: String, vararg members: String) = group(id, title, description) { it.id in members }
        when (profile.packageName) {
            "com.tencent.qqmusic" -> {
                group("splash", "跳过开屏广告", "打开应用或从后台返回时，直接进入应用") { PresetCatalog.feature(it).category == "开屏广告" }
                group("home", "移除首页广告", "隐藏首页的广告横幅、推广内容和遮挡页面的广告") { PresetCatalog.feature(it).category == "首页广告" }
                group("player", "移除播放广告", "隐藏播放器、有声内容和看广告领权益的弹窗") { PresetCatalog.feature(it).category == "播放广告" }
                ids("free", "隐藏免费模式", "移除“看广告免费听”的入口和图标", "music-free", "music-free-icon")
                ids("reward", "隐藏福利站", "移除会员星动福利卡片", "music-reward")
                ids("ai", "隐藏元宝入口", "移除首页、搜索和收藏页中的元宝入口", "music-header", "music-header-old", "music-favor-ai", "music-search-ai")
                ids("mypage", "精简“我的”页面", "隐藏会员中心推广卡", PresetRuntimeTargets.MUSIC_MY_PAGE)
                ids("suggest", "隐藏搜索框推荐词", "清空搜索框中的推荐内容", PresetRuntimeTargets.MUSIC_SEARCH_SUGGEST)
                ids("more", "精简“更多”页面", "隐藏推广入口和顶部卡片",
                    PresetRuntimeTargets.MUSIC_MORE_ROWS, PresetRuntimeTargets.MUSIC_MORE_COMPACT)
                ids("favorad", "移除收藏页推广", "隐藏收藏页顶部的推广条", PresetRuntimeTargets.MUSIC_FAVOR_AD)
                ids("download", "关闭下载后的额外加密", "关闭下载加密", "music-download", "music-download-switch")
            }
            "cn.wps.moffice_eng" -> {
                group("vip", "本地会员功能", "解锁本地会员功能") { true }
            }
            "cn.com.langeasy.LangEasyLexis" -> {
                group("vip", "本地会员功能", "解锁本地会员") { true }
            }
            "com.tencent.androidqqmail" -> {
                ids("ads", "移除邮件广告", "去除一些应用内的广告",
                    "mail-preload-v1", "mail-ad-gate", *PresetCatalog.mailAdCompanionIds.toTypedArray())
                ids("vip", "本地会员功能", "解锁本地会员", "mail-vip")
            }
            "com.baidu.input_mi" -> {
                group("history", "保存更多剪贴板记录", "提高历史记录上限") { PresetCatalog.feature(it).category == "剪贴板" }
                group("length", "允许保存长文本", "提高单条记录的字数上限") { PresetCatalog.feature(it).category == "长文本" }
            }
            "com.intsig.camscanner" -> {
                group("vip", "本地至尊会员功能", "解锁本地至尊会员") { PresetCatalog.feature(it).category == "会员" }
                group("ads", "移除应用内广告", "开启应用内的免广告状态") { PresetCatalog.feature(it).category == "广告" }
            }
            "com.clover.daysmatter" -> {
                ids("pro", "本地会员功能", "解锁本地会员",
                    "days-pro", "days-state", "days-truth")
            }
            SocialPresets.YOUTUBE -> {
                ids(SocialPresets.YT_VIDEO, "视频广告", "阻止播放前和播放中的广告，并隐藏播放器广告画面",
                    SocialPresets.YT_VIDEO, SocialPresets.YT_LAYOUT)
                ids(SocialPresets.YT_PREMIUM, "Premium 推广", "隐藏订阅推广卡片与首页推广栏目，旧版横幅存在时一并收起",
                    SocialPresets.YT_PREMIUM)
            }
        }
        val grouped = result.flatMap { it.rules }.map { it.id }.toSet()
        rules.filter { it.id !in grouped }.forEach {
            val feature = PresetCatalog.feature(it)
            result += PresetOption(it.id, it.name, feature.description, listOf(it), feature.category)
        }
        return result
    }

    private fun category(packageName: String, id: String): String = when (packageName) {
        "com.tencent.qqmusic" -> when (id) {
            "splash", "home", "player", "favorad" -> "去广告"
            "download" -> "下载设置"
            else -> "页面精简"
        }
        "com.tencent.androidqqmail", "com.intsig.camscanner" -> if (id == "ads") "去广告" else "本地功能"
        "com.baidu.input_mi" -> "剪贴板"
        SocialPresets.YOUTUBE -> when (id) {
            SocialPresets.YT_VIDEO -> "广告过滤"
            SocialPresets.YT_PREMIUM -> "推广精简"
            else -> "功能设置"
        }
        else -> "功能设置"
    }
    fun toggle(profile: AppProfile, id: String, enabled: Boolean): AppProfile {
        val members = requireNotNull(groups(profile).find { it.id == id }).rules.map { it.id }.toSet()
        return profile.copy(rules = profile.rules.map { if (it.id in members && it.presetId != null) it.copy(enabled = enabled) else it })
    }
}
