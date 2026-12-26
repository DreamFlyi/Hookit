package com.dreamfly.hookit.core

data class AppPreset(val packageName: String, val title: String, val version: String, val versionCode: Long,
    val signer: String?, val description: String, val rules: List<AppRule>)

data class PresetFeature(val category: String, val description: String)

/** APK-specific recipes verified against reports and MT MCP Smali, plus signature-independent runtime recipes. */
object PresetCatalog {
    const val REVISION = 29
    /** Packages whose built-in recipes were retired. User-authored rules are retained during migration. */
    val retiredPackages: Set<String> = setOf("tv.danmaku.bili", "com.taobao.taobao", "com.jingdong.app.mall")
    /** Recipes that answer from more than the default process. */
    private val subprocessPackages = setOf("com.baidu.input_mi", "cn.wps.moffice_eng")
    /** Packed builds need live DEX unless this exact version's named contracts were
     * independently reviewed in a user-provided unpacked APK. Null/unknown builds
     * retain scanning; this does not bypass the signer or installed APK fingerprint. */
    fun requiresRuntimeDex(pkg: String, versionCode: Long? = null) = when (pkg) {
        "cn.com.langeasy.LangEasyLexis" -> versionCode != 381L
        "com.intsig.camscanner" -> true
        else -> false
    }
    private val retiredFeatures = mapOf(
        // The home top bar and the "more" list are host-owned navigation: collapsing them by view id
        // breaks the next release and leaves invisible click targets behind, so both page recipes are
        // gone. Stored profiles lose the switches instead of failing validation.
        "com.tencent.qqmusic" to setOf("music-topbar", "music-topbar-search", "music-topbar-input",
            "music-topbar-left", "music-topbar-tools", "music-topbar-category", "music-topbar-record",
            "music-topbar-entry", "music-more-promo", "music-more-groups", "music-stag",
            // 7608 removed the old header path and repurposed MyFavorFragment$g for auto-download.
            "music-header-old", "music-favor-ai",
            "music-mask-s", "music-slot-async", "music-slot-sync"),
        // 不背单词：弹窗兜底屏蔽和爱加密 DRisk 逐条探针已下线，
        // 旧配置里的这些开关在迁移时丢弃，避免整份配置校验失败。
        "cn.com.langeasy.LangEasyLexis" to setOf("lexis-dialog-guard",
            "lexis-drisk-hook", "lexis-drisk-root", "lexis-drisk-simulator", "lexis-drisk-virtual",
            "lexis-drisk-virtual-run", "lexis-drisk-cloud", "lexis-drisk-debug", "lexis-drisk-devoptions",
            "lexis-drisk-bootloader", "lexis-drisk-proxy", "lexis-drisk-vpn", "lexis-drisk-adb",
            "lexis-drisk-monitor", "lexis-drisk-magisk", "lexis-drisk-rom", "lexis-shell-attack",
            // 商品用户类型不再强制改写：宿主返回 0 时抬到 1 会把内容读取带到"已购"分支，
            // 而那条分支的真题/近义数据来自服务端，账号没有真实权益时就会空着。
            "lexis-product-user-type", "lexis-valid-days", "lexis-product-valid-days", "lexis-product-trial"),
        // WPS 预设整体重写：旧规则里有 9 条在新方案里不再存在（登录闸门、几个布尔叶子、
        // 等级排序与账号页列表）。保留的 ID 沿用，形状变化的由 merge() 重新填。
        // `wps-data-root` 指向的 `pb4` 是混淆短名：26.10.2 把 `pb4` 复用给了 TTS 的回调，
        // 商品表根换了 owner。DexKit 在参考版本之外既不能按类名也不能按方法名定位它，
        // 于是整轮适配会以「未找到唯一方法」结束。同一条数据链已由 KPrivilege.g / CacheMgr.g
        // 作答，丢掉这条不会少解锁任何门禁。
        "cn.wps.moffice_eng" to setOf("wps-gate", "wps-pro", "wps-member-enable", "wps-privilege-member",
            "wps-basic-vip", "wps-identity-none", "wps-sorted-level", "wps-account-list", "wps-docer",
            "wps-ui-account-label", "wps-ui-tangram-label", "wps-ui-home-icon", "wps-data-root",
            "wps-cache-data", "wps-identity",
            // 26.12.1 起国际版权益列表从共享商品表根派生，旧的 EnVasPrivilegeUtil.b()
            // 规则已退休；功能门改为按类形状跟随 g(String) 的方法改名。
            "wps-en-list"),
        "com.intsig.camscanner" to setOf("cam-vip", "cam-identity", "cam-sync"),
        "com.clover.daysmatter" to setOf("days-pro", "days-state"),
        // YouTube 21.49+ removed the named offer View. Its optional legacy
        // helper now follows the component promotion switch instead.
        SocialPresets.YOUTUBE to setOf(SocialPresets.YT_PREMIUM_MEASURE))
    private val legacyClipboardQuery = MethodQuery("b41.b", "f", "void", listOf("int"))
    internal val mailAdCompanionIds = setOf("mail-ad-aggregate", "mail-ad-contract", "mail-ad-book-home", "mail-ad-book-recommend")
    private val refreshedMethodRules = setOf("mail-ad-gate", "clipboard-save", "cam-new-card", "cam-no-ad", "cam-remove-ad",
        "days-truth", "music-vip", "music-union", "clipboard-cross", "clipboard-length", SocialPresets.YT_SHORTS_ADS)
    private val consolidatedFeatures = mapOf(
        "music-slot" to setOf("music-slot-async", "music-slot-sync"),
        "days-truth" to setOf("days-pro", "days-state"),
        "cam-type" to setOf("cam-vip", "cam-sync"),
        "cam-expire" to setOf("cam-vip"),
        "wps-identity-list" to setOf("wps-identity"),
        "lexis-trial" to setOf("lexis-product-trial"),
        SocialPresets.YT_PREMIUM to setOf(SocialPresets.YT_PREMIUM_MEASURE),
    )
    private fun consolidate(profile: AppProfile, preset: AppPreset): AppProfile {
        val replacements = preset.rules.mapNotNull { recipe ->
            val ids = consolidatedFeatures[recipe.id] ?: return@mapNotNull null
            val previous = profile.rules.filter { it.presetId in ids }
            if (previous.isEmpty()) return@mapNotNull null
            val root = profile.rules.find { it.presetId == recipe.id }
            recipe.id to recipe.copy(enabled = root?.enabled == true || previous.any { it.enabled },
                descriptor = root?.descriptor?.takeIf { matchesRecipe(root, recipe) })
        }.toMap()
        if (replacements.isEmpty()) return profile
        val existing = profile.rules.mapNotNull { it.presetId }.toSet()
        return profile.copy(rules = profile.rules.map { replacements[it.presetId] ?: it } +
            replacements.filterKeys { it !in existing }.values)
    }
    private val details = mutableMapOf<String, PresetFeature>()
    private fun rule(id: String, title: String, category: String, description: String, owner: String,
                     method: String, type: String, parameters: List<String>, strings: List<String>,
                     action: HookAction, value: String, enabled: Boolean = true,
                     argumentEquals: String? = null): AppRule {
        details[id] = PresetFeature(category, description)
        return AppRule(id, title, enabled, query = MethodQuery(owner, method, type, parameters, strings),
            action = action, value = value, argumentEquals = argumentEquals,
            failurePolicy = FailurePolicy.QUARANTINE_SESSION, presetId = id)
    }
    /** Runtime-only toggle: no host method is located, the matching runtime feature reads this switch. */
    private fun aux(id: String, title: String, category: String, description: String, enabled: Boolean = true) =
        rule(id, title, category, description, "", "", "void", emptyList(), emptyList(), HookAction.PRESET_AUX, "", enabled)
    val entries = listOf(
        AppPreset("com.tencent.qqmusic", "QQ 音乐", "20.9.5.8", 7508,
            "bf3db8c6cbbf11104eb62fc20e9dfb27b37445d84bdb529241ed498b0044fa1e", "广告控制、界面精简与下载调整", listOf(
            rule("music-cold-v1", "冷启动开屏广告", "开屏广告", "关闭应用冷启动时的开屏广告。", "com.tencent.qqmusic.business.ad.splash.config.a", "f", "boolean",
                listOf(), listOf("SPLASH_CONFIG_FOR_BIG_FONT", "coldSplashOpen = "), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-hot-v1", "热启动开屏广告", "开屏广告", "关闭返回应用时的开屏广告。", "com.tencent.qqmusic.business.ad.splash.config.a", "g", "boolean",
                listOf(), listOf("SPLASH_CONFIG_FOR_BIG_FONT", "hotSplashOpen = "), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-vip", "会员开屏广告", "开屏广告", "关闭对应的开屏广告开关。", "com.tencent.qqmusic.business.ad.splash.config.a", "a", "boolean",
                listOf(), listOf("SPLASH_ALLOW_VIP_AD_SIGNED"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-union", "联合开屏广告", "开屏广告", "关闭对应的开屏广告开关。", "com.tencent.qqmusic.business.ad.splash.config.a", "e", "boolean",
                listOf("boolean"), listOf("KEY_TME_UNION_SPLASH_ONLY_AMS", "TME_UNION_SPLASH_ENABLE"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-bid", "首页广告请求", "首页广告", "停止首页横幅广告请求，减少广告数据加载。", "com.tencent.qqmusic.business.ad.recommend.banner.t", "e", "void",
                listOf("java.util.ArrayList", "com.tencent.qqmusic.modular.module.musichall.views.CellRecyclerViewAdapter", "boolean", "java.lang.Boolean", "com.tencent.qqmusic.business.ad.recommend.banner.YiFlowTriggerSource"), listOf("RecBannerQueueMgr", QqMusicTargets.bannerMarkers.getValue("music-bid")), HookAction.SKIP_VOID, ""),
            rule("music-slot", "首页横幅广告", "首页广告", "阻止已经加载的首页横幅广告显示。", "com.tencent.qqmusic.business.ad.recommend.banner.t", "F", "boolean",
                listOf("java.util.ArrayList", "com.tencent.qqmusic.modular.module.musichall.views.CellRecyclerViewAdapter", "boolean", "java.lang.Boolean", "com.tencent.qqmusic.business.ad.recommend.banner.YiFlowTriggerSource"), listOf("RecBannerQueueMgr", QqMusicTargets.bannerMarkers.getValue("music-slot")), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-mask-q", "蒙层弹窗广告", "首页广告", "阻止蒙层广告的展示与预加载入口。", "com.tencent.qqmusic.business.ad.recommend.TMEMaskAdManager", "h0", "void",
                listOf("int", "android.content.Context"), listOf("TMEMaskAdManager", " 触发的蒙层广告展示"), HookAction.SKIP_VOID, ""),
            rule("music-oneshot", "推荐顶部广告", "首页广告", "阻止 oneshot 广告插入顶部推荐列表。", "com.tencent.qqmusic.business.ad.recommend.oneshot.h1", "i1", "boolean",
                listOf("java.util.ArrayList", "boolean", "boolean"), listOf("insertAdIntoTopRecommend, isManualRefresh:"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-oneshot-focus", "首页焦点图广告", "首页广告", "阻止 oneshot 广告插入焦点图位置。", "com.tencent.qqmusic.business.ad.recommend.oneshot.h1", "g1", "boolean",
                listOf("java.util.ArrayList", "boolean", "boolean", "com.tencent.qqmusic.business.ad.recommend.w0"), listOf("insertAdIntoFocusPos"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-player", "播放器商业广告", "播放广告", "关闭播放器新广告逻辑。", "com.tencent.qqmusic.business.ad.player.PlayerAdControl", "e", "boolean",
                listOf("com.tencent.qqmusicplayerprocess.songinfo.SongInfo", "com.tencent.qqmusic.business.ad.player.PlayerAdControl\$AdType"), listOf("show ad new logic"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-player-switch", "播放器广告开关", "播放广告", "关闭播放器广告总开关。", "com.tencent.qqmusic.business.ad.player.PlayerAdControl", "f", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-player-union", "播放器联合广告", "播放广告", "关闭播放器联合广告的展示判断。", "com.tencent.qqmusic.business.ad.player.z", "u", "boolean",
                listOf("com.tencent.qqmusicplayerprocess.songinfo.SongInfo", "com.tencent.qqmusic.business.playernew.view.playersong.PlayerSongViewModel"), listOf("canShowAd blocked", "PlayerAdUnionManager"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-long-free", "长音频免广告", "播放广告", "使客户端长音频播放走免广告分支。", "com.tencent.qqmusic.business.ad.media.longaudio.e", "w", "boolean",
                listOf(), listOf("[isInAdFree] duration: ", "LongAudioAdFreeManager"), HookAction.RETURN_BOOLEAN, "true"),
            rule("music-long-dialog", "长音频激励弹窗", "播放广告", "关闭长音频看广告领取免广告时段的弹窗。", "com.tencent.qqmusic.business.ad.media.longaudio.e", "I", "boolean",
                listOf(), listOf("[scheduleToShowDialog] show dialog is not enable"), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-free", "看广告免费模式", "免费模式", "关闭通过观看广告换取权益的免费模式，同时隐藏相关入口。", "com.tencent.qqmusic.business.ad.vipearningmode.q0", "M", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-free-icon", "免费模式图标", "免费模式", "隐藏免费模式图标，保留已经开启的免费模式。", "com.tencent.qqmusic.business.ad.vipearningmode.q0", "c0", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "true"),
            rule("music-reward", "会员星动福利站", "界面精简", "停止更新首页福利站卡片数据。", "com.tme.qqmusic.qmkuikly.pages.atoms.next.placeholder.processor.RecoverRenewalRewardProcessor", "a", "void",
                listOf("com.tme.qqmusic.qmkuikly.pages.atoms.next.placeholder.a", "kotlin.jvm.functions.Function1"), listOf(), HookAction.SKIP_VOID, ""),
            rule("music-header", "首页元宝图标", "界面精简", "隐藏首页搜索栏旁的元宝图标。", "com.tencent.qqmusic.ui.desktopheader.BaseDesktopHeaderNew", "S", "void",
                listOf("boolean"), listOf("pag/ai_agent_logo_search_input.pag"), HookAction.SKIP_VOID, ""),
            rule("music-search-ai", "搜索页元宝图标", "界面精简", "阻止搜索页的元宝图标显示。", "com.tencent.qqmusic.fragment.search.OnlineSearchFragment", "z5", "void",
                listOf("boolean"), listOf("pag/ai_agent_logo_search_input.pag"), HookAction.SKIP_VOID, ""),
            rule(PresetRuntimeTargets.MUSIC_MY_PAGE, "会员中心入口", "我的页面", "隐藏会员中心卡片并收起占位。", "android.view.View", "onAttachedToWindow", "void",
                listOf(), listOf(), HookAction.PRESET, ""),
            aux(PresetRuntimeTargets.MUSIC_MY_CHECK_IN, "右上角签到", "我的页面", "隐藏右上角的签到入口与签到提示。"),
            aux(PresetRuntimeTargets.MUSIC_MY_DRESS, "右上角装扮中心", "我的页面", "隐藏右上角的装扮中心入口。"),
            aux(PresetRuntimeTargets.MUSIC_PROFILE_GOLD, "个人中心领金币", "我的页面", "隐藏个人中心的领金币入口。"),
            rule(PresetRuntimeTargets.MUSIC_PULL_COIN, "下滑进入金币中心", "我的页面", "禁止下滑手势打开金币中心，保留其它下滑入口。",
                "com.tencent.qqmusic.fragment.mymusic.my.mytabpull.a0", "f", "void",
                listOf("android.content.Context", "java.lang.String"), listOf("MyTabPullLauncher", "jumpScheme"),
                HookAction.PRESET, "", enabled = false),
            aux("music-search-suggest", "搜索框推荐词", "界面精简", "清除搜索框动态推荐词与副标题，保留搜索入口和正常输入。"),
            aux("music-more-rows", "更多页推广项", "更多页", "从列表数据删除移动用户免流送会员、免流量听歌送会员、腾讯视频 VIP 福利、铃声专区、智能设备会员专区及关联空白分组。"),
            aux(PresetRuntimeTargets.MUSIC_MORE_COMPACT, "更多页布局收紧", "更多页", "收起顶部推广卡片及空白占位，减少列表与消息行的上下留白。"),
            aux(PresetRuntimeTargets.MUSIC_FAVOR_AD, "收藏页推广位", "界面精简", "移除收藏页顶部的 MyFavorTopAdCommonItem 推广条。"),
            // 该容器是宿主通用的原生广告位，首页推荐流里同样在用；运行期只在「我的」页子树内生效。
            aux(PresetRuntimeTargets.MUSIC_PROFILE_AD, "个人中心广告", "我的页面", "隐藏个人中心广告及空白占位。"),
            rule("music-download", "本地下载加密", "下载", "关闭客户端二次加密；服务端加密资源仍需要有效密钥。", "com.tencent.qqmusic.business.musicdownload.DownloadSongTask", "m", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false"),
            rule("music-download-switch", "VIP 下载加密开关", "下载", "关闭 VIP 下载的客户端加密开关。", "com.tencent.qqmusic.business.musicdownload.vipdownload.d", "a", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false")
        )),
        AppPreset("com.tencent.androidqqmail", "QQ 邮箱", "7.1.9", 10165491,
            "57164b73119df8a2ec4d3b254f71a40fbea632bf22d92b317b7e54f032912282", "列表广告、广告预加载与本地会员", listOf(
            rule("mail-preload-v1", "广告预加载", "广告", "停止 AMS 广告预加载。", "com.tencent.qqmail.advertise.AMSAdvertiseLoader", "preload", "void",
                listOf("int"), listOf("AMSAdvertiseLoader", "has vip account, do not preload advertise"), HookAction.SKIP_VOID, ""),
            // The old p3.f() was an account-state aggregate with an unstable R8 name. Bind
            // advertised surfaces directly instead of substituting an account/entitlement result.
            rule("mail-ad-gate", "应用内广告", "广告", "隐藏邮件列表广告，包括缓存广告。", "com.tencent.qqmail.maillist.fragment.MailListAdHelper", "renderMailListAd", "void",
                listOf("com.qq.e.tg.nativ.NativeUnifiedADData"), listOf(), HookAction.SKIP_VOID, ""),
            rule("mail-ad-aggregate", "聚合列表广告", "广告", "停止聚合列表广告初始化。", "com.tencent.qqmail.maillist.fragment.AggregateMailListAdHelper", "initAdvertise", "void",
                listOf(), listOf(), HookAction.SKIP_VOID, ""),
            rule("mail-ad-contract", "合约广告", "广告", "不在列表中显示合约广告。", "com.tencent.qqmail.advertise.ContractAdvertiseManager", "hasContractAdvertise", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false"),
            rule("mail-ad-book-home", "QQ 阅读首页广告", "广告", "停止加载 QQ 阅读首页广告。", "com.tencent.qqmail.xmbook.business.home.XmbookHomeAdHelper", "loadAdvertise", "void",
                listOf("int"), listOf(), HookAction.SKIP_VOID, ""),
            rule("mail-ad-book-recommend", "QQ 阅读推荐广告", "广告", "停止加载 QQ 阅读推荐广告。", "com.tencent.qqmail.xmbook.business.recommand.XmbookRecommendAdHelper", "loadAdvertise", "void",
                listOf("int"), listOf(), HookAction.SKIP_VOID, ""),
            rule("mail-vip", "本地会员功能", "会员", "启用邮箱客户端会员判断；云空间与在线服务由服务器决定。", "com.tencent.qqmail.xmail.datasource.model.XMailAccount", "isQQMailVip", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "true")
        )),
        AppPreset("com.baidu.input_mi", "百度输入法小米版", "10.6.125.158", 7108,
            "a6ef817bfd6c083442a149856e51036f6912c2db6b6009db8127cdd641e295a9", "剪贴板历史、长文本与截断保护", listOf(
            rule("clipboard-count", "本地历史条数", "剪贴板", "调整主列表查询与本地保留上限。", "com.baidu.input.clipboard.config.a", "b", "int",
                listOf(), listOf("clipboard.config.max_query_count"), HookAction.RETURN_INT, "5000"),
            rule("clipboard-query", "最近查询上限", "剪贴板", "调整最近列表 SQL 查询条数，与本地历史上限保持一致。", "com.baidu.input.clipboard.datamanager.clipboard.a", "V1", "java.util.List",
                listOf(), listOf(), HookAction.PRESET, ""),
            rule("clipboard-sync-query", "同步 / 导入合并查询上限", "剪贴板", "同步调整置顶与普通记录的合并查询，保留剩余条数计算。", "com.baidu.input.clipboard.datamanager.clipboard.a", "Q1", "java.util.ArrayList",
                listOf("java.util.List"), listOf(), HookAction.PRESET, ""),
            rule("clipboard-cross", "跨进程列表上限", "剪贴板", "使跨进程剪贴板读取使用相同条数。", "com.baidu.input.clipboard.datamanager.clipboard.a", "O1", "java.util.List",
                listOf("java.lang.Integer", "com.baidu.input.clipboard.tab.ClipboardSubTabType"), listOf("ClipboardDataManagerImpl", "finish query sticky, cost: "), HookAction.PRESET, ""),
            rule("clipboard-counter", "面板条数显示", "剪贴板", "同步右下角计数分母和超限提示。", "com.baidu.input.clipboard.panel.view.ClipboardSubTabView", "setCount", "void",
                listOf("int"), listOf(), HookAction.PRESET, ""),
            rule("clipboard-truncate", "阻止全库内容截断", "剪贴板", "阻止条数超过 300 时将历史文本截成 300 字。", "com.baidu.input.ime.front.clipboard.c", "d", "void",
                listOf("int"), listOf(), HookAction.SKIP_VOID, ""),
            rule("clipboard-length", "单条内容字数", "长文本", "调整系统剪贴板入库字数，默认 50000 字。", "com.baidu.input.clipboard.manager.BDClipboardManager\$startProcess\$1", "l", "java.lang.Object",
                listOf("java.lang.Object"), listOf("BDClipboardManager", "is add to history false: "), HookAction.PRESET, "50000"),
            rule("clipboard-editor", "编辑输入长度", "长文本", "将编辑框输入过滤器同步到单条内容字数。", "com.baidu.input.clipboard.panel.view.EditClipboardItemActivity", "onCreate", "void",
                listOf("android.os.Bundle"), listOf(), HookAction.PRESET, ""),
            rule("clipboard-editor-counter", "编辑字数显示", "长文本", "同步编辑器字数计数与超限提示。", "com.baidu.input.clipboard.panel.view.EditClipboardItemActivity", "a", "void",
                listOf("android.widget.TextView", "int", "int"), listOf(), HookAction.PRESET, ""),
            rule("clipboard-save", "长文本保存", "长文本", "同步编辑保存校验，保留原有数据更新流程。", "dk.e", "onClick", "void",
                listOf("android.content.DialogInterface", "int"), listOf("您输入的内容太长哦~"), HookAction.PRESET, "")
        )),
        AppPreset("com.intsig.camscanner", "扫描全能王", "7.29.0.2611090000", 72902,
            "7fb4c4f789b7258fc63d300a8e94f393a6a8ec2f29d86dd0cafd1f36347ea23f", "本地至尊会员判断与去广告", listOf(
            rule("cam-new-card", "新版我的会员卡片", "会员", "调整客户端本地判断；云端能力仍取决于账户权限。", "com.intsig.comm.account_data.AccountPreference", "〇〇〇0〇〇0", "boolean",
                listOf(), listOf("aedwdojnqaljajouennzyyooouprwdghnvzwdws"), HookAction.RETURN_BOOLEAN, "true"),
            rule("cam-no-ad", "免广告身份", "广告", "调整客户端本地判断；云端能力仍取决于账户权限。", "com.intsig.comm.account_data.AccountPreference", "O8〇o", "boolean",
                listOf(), listOf("fagagiolnglangnae"), HookAction.RETURN_BOOLEAN, "true"),
            rule("cam-remove-ad", "去广告有效状态", "广告", "调整客户端本地判断；云端能力仍取决于账户权限。", "com.intsig.comm.account_data.AccountPreference", "o0ooO", "boolean",
                listOf(), listOf("KEY_REMOVE_AD"), HookAction.RETURN_BOOLEAN, "true"),
            rule("cam-type", "会员类型", "会员", "客户端会员类型使用至尊类型。", "com.intsig.comm.account_data.AccountPreference", "〇O888o0o", "long",
                listOf(), listOf("qp3sdjd79xhdas02sd"), HookAction.RETURN_LONG, "1"),
            rule("cam-expire", "会员有效期", "会员", "调整客户端会员到期判断。", "com.intsig.comm.account_data.AccountPreference", "o800o8O", "long",
                listOf(), listOf("tkreds3sdvv22ccsx3xd3"), HookAction.RETURN_LONG, "4133980800"),
        )),
        AppPreset("com.clover.daysmatter", "倒数日", "3.7.18", 438,
            "6a8f3e2acddc6a2e26852a19a62a2f9c839aa65427f58b85b4a59842778e9d0d", "本地购买状态与会员判定", listOf(
            rule("days-truth", "本地会员功能", "会员", "统一底层购买状态，覆盖会员入口、状态显示与直接读取；保留宿主登录状态。", "com.clover.daysmatter.ds", "OooO0o0", "boolean",
                listOf("android.app.Application"), listOf("PREFERENCE_NAME_LOCAL_PURCHASE"), HookAction.RETURN_BOOLEAN, "true")
        )),
        AppPreset("cn.wps.moffice_eng", "WPS Office", "26.12.1", 1661,
            "643990878d3ca83952a5be5f3e58d9f8bb6cdc57bf0f228700212071c68db3d7",
            "本地会员功能与国际版权益解锁", listOf(
            // 统一数据根：KPrivilege.g 同时返回 Pro+ 等级商品与国际版权益 SKU。
            //   26.12.1 的 EnVasPrivilegeUtil.d()/f() 从这份商品表自然派生，因此删除旧的列表
            //   叶子 Hook；仅保留 g(String) 类形状门覆盖未枚举的新权益 ID，短名再变也能自动适配。

            // ---- 共享商品表与特权 ----
            // 商品表以 KPrivilege.g / CacheMgr.g 为入口；KPrivilege 的 listener 在替换后必须回调，
            // 否则 DocerPrivilegeImpl、JS Bridge 等等待回调的调用方会一直挂起。
            rule("wps-merchandises", "商品表读取", "A 链数据", "同步商品查询返回 Pro+ 等级与国际版权益商品表并回调 listener。", "cn.wps.kprivilege.impl.KPrivilege", "g", "cn.wps.api.MerchandisesInfo",
                listOf("java.lang.String", "cn.wps.api.PrivilegeListener"), listOf("getMerchandises call : "), HookAction.PRESET, ""),
            rule("wps-identity-async", "异步商品回调", "A 链数据", "异步商品查询直接回调伪造商品表，覆盖不走同步接口的链路。", "cn.wps.kprivilege.impl.KPrivilege", "d", "void",
                listOf("java.lang.String", "cn.wps.api.PrivilegeListener"), listOf("getMerchandise"), HookAction.PRESET, ""),
            rule("wps-cache-merchandises", "缓存商品表", "A 链数据", "缓存层商品表读取同样返回未过期的 Pro+ 商品。", "cn.wps.kprivilege.impl.CacheMgr", "g", "cn.wps.api.MerchandisesInfo",
                listOf("java.lang.String", "boolean"), listOf(), HookAction.PRESET, ""),
            // 功能门禁的最终判定是 PrivilegeListener.b(Map)，只改同步返回值会被忽略。
            rule("wps-privileges", "特权查询放行", "A 链数据", "每个请求的特权名都返回可用条目并回调 Map，绕开登录与缓存早退。", "cn.wps.kprivilege.impl.KPrivilege", "i", "java.util.HashMap",
                listOf("java.lang.String", "java.lang.String[]", "cn.wps.api.PrivilegeListener", "boolean"), listOf("getPrivilegeInfo call : "), HookAction.PRESET, ""),
            rule("wps-cache", "特权缓存条目", "A 链数据", "缓存叶子直接返回可用特权条目。", "cn.wps.kprivilege.impl.CacheMgr", "d", "cn.wps.api.Privilege",
                listOf("java.lang.String", "java.lang.String", "boolean", "boolean"), listOf(), HookAction.PRESET, ""),

            // ---- A 链：等级与身份 ----
            // getAllMemberList 与 getAllMemberLevel 都有各自的登录闸门，分别作答；
            // 其余布尔派生（isSeniorVip/isWPSMemberEnable/isPrivilegeMember…）都由它推出。
            rule("wps-member-list", "会员等级列表", "A 链身份", "本地返回 Pro+ 等级，跳过登录闸门与商品表读取。", "cn.wpsx.module.communication.vas.service.impl.PrivilegeAssembly", "getAllMemberList", "java.util.ArrayList",
                listOf(), listOf("0"), HookAction.PRESET, ""),
            rule("wps-member-levels", "会员等级列表（公开）", "A 链身份", "统一公开接口读取的本地会员等级。", "cn.wpsx.module.communication.vas.service.impl.PrivilegeAssembly", "getAllMemberLevel", "java.util.List",
                listOf(), listOf("0"), HookAction.PRESET, ""),
            rule("wps-level", "会员等级字符串", "A 链身份", "等级查询直接返回 Pro+。", "cn.wpsx.module.communication.vas.service.impl.PrivilegeAssembly", "getMemberLevel", "java.lang.String",
                listOf(), listOf(), HookAction.RETURN_STRING, "vip_pro_plus"),
            rule("wps-level-docer", "稻壳等级字符串", "A 链身份", "稻壳等级查询直接返回 Pro+。", "cn.wpsx.module.communication.vas.service.impl.PrivilegeAssembly", "getMemberLevelDocer", "java.lang.String",
                listOf(), listOf(), HookAction.RETURN_STRING, "vip_pro_plus"),
            rule("wps-identity-list", "身份（列表入参）", "A 链身份", "按等级列表取身份同样返回 Pro+。", "cn.wpsx.module.communication.vas.service.impl.PrivilegeAssembly", "getIdentity", "java.lang.String",
                listOf("java.util.List"), listOf("vip_365", "vip_pro_plus"), HookAction.RETURN_STRING, "vip_pro_plus"),
            // IdentityCallback 同时有 onSucceed(String) 与 onFailed(String)：按接口名精确调用，不猜。
            rule("wps-identity-callback", "身份（异步回调）", "A 链身份", "异步身份查询只回调 onSucceed(Pro+)，不执行宿主查询。", "cn.wpsx.module.communication.vas.service.impl.PrivilegeAssembly", "getIdentity", "void",
                listOf("cn.wpsx.module.communication.vas.service.IPrivilegeAssembly\$IdentityCallback"), listOf("0"), HookAction.PRESET, ""),

            // 国际版权益列表由 WpsUnlock.merchandises() 一并写入共享商品表。
            // 26.12.1 把逐项门禁从 e(String) 改名为 g(String)；列为 CLASS_SHAPE 后，
            // 只要同类里仍是 (String)Z，下一次 R8 再改名也能被 DexKit 唯一适配。
            rule("wps-en-feature", "国际版功能门", "B 链权益", "逐项权益查询直接放行，覆盖未枚举的新 ID；只影响本地门禁。", "cn.wps.moffice.privilege.EnVasPrivilegeUtil", "g", "boolean",
                listOf("java.lang.String"), listOf(), HookAction.RETURN_BOOLEAN, "true")
        )),
        AppPreset("cn.com.langeasy.LangEasyLexis", "不背单词", "5.11.14", 381,
            "37e66b795d3adb2dabcb482474aa43ca8b41fb8fd010b13b16cc748fd5f5d4d0",
            "终身大会员本地判断（脱壳后的真实读点）", listOf(
            // 不安装特定加固 SDK 探针，避免触发宿主的入口完整性自检。
            // 本身就是可检测行为，实测开启后会弹「检测到Hook」。
            //
            // 柯林斯门禁是 Hook 自己打开的：CollinsDetailView.isProductGranted() 一旦为真就走
            // loadData → loadCollinsData → GET bb/word/c-interpret，而服务端对这条链回 30104，
            // 于是"没 Hook 时不会发出的请求"变成了会话被判无效的触发点。这里把门禁钉回未开通，
            // 只停掉柯林斯在线内容（回到介绍页），不碰真题——真题走 ExamContentService，
            // 其门禁在原版里本来就返回 true。
            rule("lexis-collins-online-guard", "柯林斯在线门禁", "反检测", "柯林斯详情页固定走未开通介绍分支，不再发出 Hook 后才出现的 bb/word/c-interpret 请求。",
                "cn.com.langeasy.LangEasyLexis.widget.collins.CollinsDetailView", "isProductGranted", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false"),
            //
            // #30175 = 0x75df = RESULT_NOT_LEGAL：只是"检测到破解版使用记录"的声明，拦下它没有副作用。
            // #30104 = 0x7598 = RESULT_ACCOUNT_EXPIRE2 不再拦：它代表服务端已判该会话无效，拦下来只会
            // 让界面假装还登录着、所有在线接口继续失败。交给宿主清会话并重新登录。
            rule("lexis-tamper-dialog", "破解版提示（30175）", "反检测", "收到服务端 30175 时跳过账号清理与提示弹窗；30104 交回宿主，走真实的重新登录。",
                "cn.com.langeasy.LangEasyLexis.asynchttp.CoolHttpClientV3", "dealAccountExpire", "void",
                listOf("int", "java.lang.String"), listOf(), HookAction.PRESET, ""),

            // The host ships packed; these targets were rechecked in the user-provided unpacked 5.11.14 build and are
            // the whole local membership chain: privilege bean → user bean → preferences.
            rule("lexis-quota-granted", "配额特权有效", "会员", "额度类特权（PDF、词单等）恒为已开通。", "cn.com.langeasy.LangEasyLexis.bean.Privileges\$QuotaPrivilege", "isGranted", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "true"),
            rule("lexis-granted", "特权有效判断", "会员", "所有商品特权的到期判断恒为有效。", "cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege", "isGranted", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "true"),
            rule("lexis-trial", "试用标记", "会员", "特权对象不再被标记为试用。", "cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege", "isTrial", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "false"),
            rule("lexis-expire", "特权到期时间", "会员", "特权到期时间固定到 2100 年。", "cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege", "getExpireDate", "long",
                listOf(), listOf(), HookAction.RETURN_LONG, "4102416000000"),
            rule("lexis-isvip", "会员判定", "会员", "用户信息的会员判定恒为真，覆盖装扮与特权入口。", "cn.com.langeasy.LangEasyLexis.sharepreference.UserInfoBean", "isVip", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "true"),
            rule("lexis-product-granted", "商品已开通", "会员", "按商品类型查询的开通状态恒为已开通。", "cn.com.langeasy.LangEasyLexis.sharepreference.UserInfoBean", "isProductGranted", "boolean",
                listOf("int"), listOf(), HookAction.RETURN_BOOLEAN, "true"),
            rule("lexis-product-expire", "商品到期时间", "会员", "按商品类型查询的到期时间固定到 2100 年。", "cn.com.langeasy.LangEasyLexis.sharepreference.UserInfoBean", "getProductExpireDate", "long",
                listOf("int"), listOf("privielegs:", "test2524", ", pr:"), HookAction.RETURN_LONG, "4102416000000"),
            rule("lexis-bbvip", "会员状态快捷入口", "会员", "客户端最常用的会员快捷判断恒为真。", "cn.com.langeasy.LangEasyLexis.sharepreference.UserPreferences", "isBBVip", "boolean",
                listOf(), listOf(), HookAction.RETURN_BOOLEAN, "true"),
            rule("lexis-privileges-bbvip", "会员特权对象", "会员", "未登录或特权为空时补一个长期有效的特权对象，避免空指针回落。", "cn.com.langeasy.LangEasyLexis.bean.Privileges", "getBBVip", "cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege",
                listOf(), listOf(), HookAction.PRESET, "")
        ))
    ) + SocialPresets.entries
    fun find(pkg: String) = entries.find { it.packageName == pkg }
    fun migrateRetired(profile: AppProfile): AppProfile {
        if (profile.packageName in retiredPackages) {
            if (!profile.forcePresets && profile.rules.none { it.presetId != null }) return profile
            val custom = profile.rules.filter { it.presetId == null }
            return profile.withRemainingRules(custom).copy(forcePresets = false)
        }
        val catalog = find(profile.packageName)
        val removed = retiredFeatures[profile.packageName].orEmpty()
        val legacyHeader = profile.rules.find { it.presetId == "music-header-old" }
        val inputs = catalog?.let { consolidate(profile, it).rules } ?: profile.rules
        val rules = inputs.mapNotNull { old ->
            when {
                old.presetId == null -> old
                // A recipe that disappeared or changed shape cannot pass validation; drop it and let
                // merge() restore the current one with the user's switch state.
                old.presetId in removed -> null
                catalog == null -> old
                profile.packageName == QqMusicTargets.PACKAGE &&
                    catalog.rules.find { it.id == old.presetId }?.let(QqMusicTargets::dynamic) == true -> {
                    val recipe = catalog.rules.first { it.id == old.presetId }
                    recipe.copy(enabled = old.enabled || old.presetId == "music-header" && legacyHeader?.enabled == true,
                        descriptor = old.descriptor.takeIf { matchesRecipe(old, recipe) })
                }
                profile.packageName == "com.baidu.input_mi" && old.presetId == "clipboard-query" &&
                    old.query == legacyClipboardQuery ->
                    catalog.rules.first { it.id == "clipboard-query" }.copy(enabled = old.enabled, descriptor = null)
                old.presetId in refreshedMethodRules -> catalog.rules.find { it.id == old.presetId }?.let { recipe ->
                    recipe.copy(enabled = old.enabled, descriptor = old.descriptor.takeIf { matchesRecipe(old, recipe) })
                }
                else -> old.takeIf { rule ->
                    catalog.rules.find { it.id == rule.presetId }?.let { matchesRecipe(rule, it) } == true
                }
            }
        }
        val migrated = if (profile.packageName == QqMusicTargets.PACKAGE && legacyHeader != null &&
            rules.none { it.presetId == "music-header" }) {
            rules + requireNotNull(catalog).rules.first { it.id == "music-header" }.copy(enabled = legacyHeader.enabled)
        } else rules
        if (migrated == profile.rules) return PresetCompatibility.sanitize(profile)
        return PresetCompatibility.sanitize(profile.withRemainingRules(migrated))
    }

    private fun matchesRecipe(rule: AppRule, recipe: AppRule): Boolean =
        rule.query == recipe.query && rule.action == recipe.action &&
            (rule.value == recipe.value || customizable(rule.presetId) && rule.value.toIntOrNull() != null)
    fun feature(rule: AppRule) = details[rule.presetId] ?: SocialPresets.feature(rule.presetId) ?: PresetFeature("其他", rule.name)
    fun defaults(pkg: String) = find(pkg)?.let {
        AppProfile(pkg, enabled = true, rules = it.rules,
            // The input method answers clipboard reads from its own auxiliary processes, and WPS
            // runs document, PDF and plugin work in `cn.wps.moffice_eng:*` processes.
            subprocesses = pkg in subprocessPackages)
    }
    fun merge(profile: AppProfile): AppProfile {
        val preset = find(profile.packageName) ?: return profile
        val existing = consolidate(profile, preset).rules.associateBy { it.presetId }
        val rules = preset.rules.map { recipe ->
            // The old combined clipboard switch governs both replacements until the user changes them separately.
            val prior = when (recipe.id) {
                in mailAdCompanionIds -> existing["mail-ad-gate"]
                "clipboard-sync-query" -> existing["clipboard-query"]
                in PresetRuntimeTargets.musicMyPageSplit -> existing[PresetRuntimeTargets.MUSIC_MY_PAGE]
                else -> null
            }
            (existing[recipe.id] ?: prior)?.let { old ->
                recipe.copy(enabled = old.enabled, value = if (customizable(recipe.id)) old.value else recipe.value,
                    descriptor = if (old.id == recipe.id && old.query == recipe.query) old.descriptor else null)
            } ?: recipe
        }
        val custom = profile.rules.filter { it.presetId == null }
        val presetIds = rules.mapTo(mutableSetOf()) { it.id }
        // New recipe IDs may already belong to a user rule from an older catalog. Reserve
        // all existing IDs before choosing replacements, and preserve every other field.
        val usedIds = (presetIds + custom.map { it.id }).toMutableSet()
        val retained = custom.map { old ->
            if (old.id !in presetIds) old else {
                var attempt = 1
                var id: String
                do {
                    val suffix = if (attempt == 1) "-custom" else "-custom-$attempt"
                    id = old.id.take(64 - suffix.length) + suffix
                    attempt++
                } while (!usedIds.add(id))
                old.copy(id = id)
            }
        }
        // Defaults choose the initial process policy; catalog refreshes preserve later user edits.
        return PresetCompatibility.sanitize(profile.copy(rules = rules + retained))
    }

    fun customizable(id: String?) = id in listOf("clipboard-count", "clipboard-length")
    fun validate(profile: AppProfile) {
        profile.rules.filter { it.presetId != null }.forEach { rule ->
            val preset = requireNotNull(find(profile.packageName)) { "预设与应用不匹配" }
            val recipe = requireNotNull(preset.rules.find { it.presetId == rule.presetId }) { "未知预设规则" }
            val valueValid = when (rule.presetId) {
                "clipboard-count" -> (rule.value.toIntOrNull() ?: 0) in 300..10000
                "clipboard-length" -> (rule.value.toIntOrNull() ?: 0) in 7000..100000
                else -> rule.value == recipe.value
            }
            // A preset rule may carry an argument condition, but only the one its recipe declares:
            // the shipped condition cannot be replaced from a stored profile.
            require(recipe.query == rule.query && recipe.action == rule.action && valueValid &&
                rule.argumentEquals == recipe.argumentEquals) { "预设定位或参数无效" }
            profile.fingerprint?.takeUnless { profile.forcePresets }?.let { fp ->
                preset.signer?.let { signer -> require(fp.signers == listOf(signer)) { "应用签名与预设不匹配" } }
            }
        }
    }
}
