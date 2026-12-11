package com.dreamfly.hookit.core

/** Built-in view recipes use stable Android methods rather than searching framework code in an APK. */
object PresetRuntimeTargets {
    const val MUSIC_MY_PAGE = "music-my-page"
    const val MUSIC_MY_PAGE_DESCRIPTOR = "Landroid/view/View;->onAttachedToWindow()V"
    const val MUSIC_MY_CHECK_IN = "music-my-check-in"
    const val MUSIC_MY_DRESS = "music-my-dress"
    const val MUSIC_PROFILE_GOLD = "music-profile-gold"
    const val MUSIC_PULL_COIN = "music-pull-coin"
    val musicMyPageSplit = setOf(MUSIC_MY_CHECK_IN, MUSIC_MY_DRESS, MUSIC_PROFILE_GOLD)

    /** 搜索框推荐词：SearchInputAnimationView 里的提示文字。 */
    const val MUSIC_SEARCH_SUGGEST = "music-search-suggest"
    /** 更多页推广项：移动用户免流送会员、免流量听歌送会员、腾讯视频 VIP、铃声专区、智能设备会员专区。 */
    const val MUSIC_MORE_ROWS = "music-more-rows"
    /** 更多页布局：收紧列表、消息行和顶部卡片。 */
    const val MUSIC_MORE_COMPACT = "music-more-compact"
    /** 收藏页顶部推广位：MyFavorTopAdCommonItem 整块移除。 */
    const val MUSIC_FAVOR_AD = "music-favor-ad"
    const val MUSIC_PROFILE_AD = "music-profile-ad"

    fun descriptor(rule: AppRule, preset: AppPreset?): String? {
        if (preset?.packageName != "com.tencent.qqmusic" || rule.presetId != MUSIC_MY_PAGE ||
            rule.id != MUSIC_MY_PAGE || rule.action != HookAction.PRESET) return null
        if (preset.rules.none { it.id == rule.id && it.presetId == rule.presetId && it.query == rule.query }) return null
        return MUSIC_MY_PAGE_DESCRIPTOR.takeIf {
            rule.query == MethodQuery("android.view.View", "onAttachedToWindow", "void")
        }
    }
}
