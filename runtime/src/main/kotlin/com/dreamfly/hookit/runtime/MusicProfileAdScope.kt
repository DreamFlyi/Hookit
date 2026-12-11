package com.dreamfly.hookit.runtime

/**
 * 「个人页原生广告」规则的判定条件。
 *
 * `TMENativeAdContainer` 是宿主通用的原生广告容器：我的页面、首页推荐流（`recmiddlead`
 * 系列 ViewHolder）与雷达页都在用。只按类名收容器会把首页推荐流整块收掉，所以必须证明
 * 这个容器挂在我的页面子树里——要么它自己的 id 就是记录下来的个人页广告位，要么祖先链上
 * 出现我的页面的容器 / 会员卡 / 装扮 / 签到 / 金币卡 id。
 *
 * 抽成纯函数便于静态回归：这里不接触任何 Android 类型。
 */
internal object MusicProfileAdScope {
    fun accepts(viewId: Int, profileAdId: Int, ancestors: List<Int>, profileIds: Set<Int>): Boolean {
        if (profileAdId > 0 && viewId == profileAdId) return true
        return ancestors.any { it > 0 && it in profileIds }
    }
}
