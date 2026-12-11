package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class ActivityRedirectPolicyTest {
    /**
     * 详情页用同一个 BrowserActivity 打开普通 H5，所以淘宝只能靠落地 URL 认保护页。
     * 判定函数是纯字符串的，这里直接测它。
     */
    @Test fun recognizesOnlyTheTaobaoGuardUrls() {
        assertTrue(ActivityRedirectPolicy.isTaobaoGuardUrl(
            "https://web.m.taobao.com/app/message-social-front/teenager-password-check/check?bizCode=detail&mode=restricted"))
        assertTrue(ActivityRedirectPolicy.isTaobaoGuardUrl(
            "https://web.wapa.taobao.com/app/message-social-front/teenager-password-check/check?bizCode=homeTab"))
        assertFalse(ActivityRedirectPolicy.isTaobaoGuardUrl("https://detail.tmall.com/item.htm?id=1"))
        assertFalse(ActivityRedirectPolicy.isTaobaoGuardUrl(""))
        assertFalse(ActivityRedirectPolicy.isTaobaoGuardUrl(null))
    }

    @Test fun onlyTheBrowserTargetIsConsideredForTaobao() {
        assertTrue(ActivityRedirectPolicy.targetsGuard("com.taobao.taobao", "com.taobao.browser.BrowserActivity"))
        assertFalse(ActivityRedirectPolicy.shouldBlock("com.taobao.taobao",
            "com.taobao.android.detail.alittdetail.TTDetailActivity", "com.example.OtherActivity"))
    }

    @Test fun blocksOnlyTheDocumentedJdBabelRedirect() {
        assertTrue(ActivityRedirectPolicy.shouldBlock("com.jingdong.app.mall",
            "com.jd.lib.babel.view.activity.BabelActivity", "com.jingdong.app.mall.WebActivity"))
        // BaseDesJump$1.run() diverts the same URL to the half-sheet shell when the bundle asks for it.
        assertTrue(ActivityRedirectPolicy.shouldBlock("com.jingdong.app.mall",
            "com.jd.lib.babel.view.activity.BabelActivity",
            "com.jingdong.hybrid.halfsheet.WebHalfSheetActivity"))
        assertFalse(ActivityRedirectPolicy.shouldBlock("com.jingdong.app.mall",
            "com.jingdong.app.mall.WebActivity", "com.jd.lib.babel.view.activity.BabelActivity"))
        assertFalse(ActivityRedirectPolicy.shouldBlock("com.jingdong.app.mall",
            "com.jd.lib.babel.view.activity.BabelActivity", "com.jd.lib.babel.view.activity.BabelActivity"))
    }

    /** Only a guard target pays for resolving the current page inside the startActivity hook. */
    @Test fun prefilterMatchesExactlyTheGuardTargets() {
        assertTrue(ActivityRedirectPolicy.targetsGuard("com.jingdong.app.mall", "com.jingdong.app.mall.WebActivity"))
        assertFalse(ActivityRedirectPolicy.targetsGuard("com.jingdong.app.mall", "com.jd.lib.babel.view.activity.BabelActivity"))
        assertFalse(ActivityRedirectPolicy.targetsGuard("com.tencent.qqmusic", "com.jingdong.app.mall.WebActivity"))
        assertFalse(ActivityRedirectPolicy.targetsGuard("com.jingdong.app.mall", null))
    }
}
