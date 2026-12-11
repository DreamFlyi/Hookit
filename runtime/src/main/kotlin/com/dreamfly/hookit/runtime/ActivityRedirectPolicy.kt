package com.dreamfly.hookit.runtime

/**
 * Decides whether one Activity jump is the minor-protection ("保护页") redirect that the preset
 * is allowed to swallow.
 *
 * Neither host performs the jump itself: both hand it to a shared router and call
 * `Context.startActivity` on whatever context they hold — often the application context, not the
 * Activity. A hook therefore cannot rely on `thisObject` being the detail page; [TopActivity]
 * supplies the page that is actually on screen.
 *
 * Only the target page and a URL marker narrow the match. For Taobao the marker alone decides:
 * its detail page opens ordinary web pages through the very same `BrowserActivity`, so matching
 * the class pair would turn normal browsing off.
 */
internal object ActivityRedirectPolicy {
    const val TAOBAO_DETAIL = "taobao-detail-guard"
    const val JD_DETAIL = "jd-detail-guard"

    private val sources = mapOf(
        "com.taobao.taobao" to "com.taobao.android.detail.alittdetail.TTDetailActivity",
        "com.jingdong.app.mall" to "com.jd.lib.babel.view.activity.BabelActivity",
    )
    /**
     * JD builds the guard page with `Intent.setClassName(context, "com.jingdong.app.mall.WebActivity")`.
     * The same `BaseDesJump$1.run()` path can divert to `WebHalfSheetActivity` when the bundle
     * carries `container_type` + `container_offset`, so both web shells are the same jump.
     */
    private val targets = mapOf(
        "com.taobao.taobao" to setOf("com.taobao.browser.BrowserActivity"),
        "com.jingdong.app.mall" to setOf(
            "com.jingdong.app.mall.WebActivity",
            "com.jingdong.hybrid.halfsheet.WebHalfSheetActivity",
        ),
    )
    /**
     * 淘宝的保护页是服务端下发的 H5，APK 里没有写死；能认出来的是它的落地路径：
     * `web.m.taobao.com/app/message-social-front/teenager-password-check/check?...&mode=restricted`。
     */
    private val taobaoGuardMarkers = listOf("teenager-password-check", "mode=restricted")

    /** Cheap first pass: only a guard target is worth resolving the current page for. */
    fun targetsGuard(packageName: String, target: String?): Boolean =
        target != null && target in targets[packageName].orEmpty()

    fun shouldBlock(packageName: String, source: String?, target: String?, intent: android.content.Intent? = null): Boolean {
        if (!targetsGuard(packageName, target)) return false
        if (packageName == "com.taobao.taobao") return isTaobaoGuard(intent)
        return source != null && source == sources[packageName]
    }

    fun isTaobaoGuard(intent: android.content.Intent?): Boolean =
        isTaobaoGuardUrl(runCatching { intent?.data?.toString() }.getOrNull())

    /** 纯字符串判定，便于单元测试；`null` 与空串都不是保护页。 */
    fun isTaobaoGuardUrl(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        return taobaoGuardMarkers.any(url::contains)
    }
}
