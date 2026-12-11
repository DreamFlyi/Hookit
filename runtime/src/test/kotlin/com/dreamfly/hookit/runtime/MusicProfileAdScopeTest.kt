package com.dreamfly.hookit.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicProfileAdScopeTest {
    // 20.9.5.8 记录下来的 id：容器 n76、会员卡 n8u、金币卡 n7i、装扮 hfy、签到 hia、广告位 bay。
    private val profileIds = setOf(0x7f09559a, 0x7f0955d8, 0x7f0955a7, 0x7f0936e8, 0x7f093740)
    private val profileAdId = 0x7f090adb

    @Test fun acceptsTheContainerWhoseOwnIdIsTheProfileAdSlot() {
        assertTrue(MusicProfileAdScope.accepts(profileAdId, profileAdId, emptyList(), profileIds))
    }

    @Test fun acceptsAContainerInsideTheProfilePageSubtree() {
        assertTrue(MusicProfileAdScope.accepts(0, profileAdId, listOf(0x7f09559a, 0x7f09559c), profileIds))
    }

    @Test fun rejectsFeedAdsThatShareTheSameClass() {
        // 首页推荐流里的 recmiddlead 容器：祖先链只有 RecyclerView 与推荐流容器，不含我的页面 id。
        assertFalse(MusicProfileAdScope.accepts(0x7f0933f9, profileAdId,
            listOf(0x7f090f1d, 0x7f093f6b, 0x7f09559d), profileIds))
    }

    @Test fun rejectsUnknownIdsWhenTheProfileSlotWasNotResolved() {
        // getIdentifier 拿不到 id 时（换版本），既没有自身 id 也没有祖先证据，保持原样。
        assertFalse(MusicProfileAdScope.accepts(0, 0, listOf(0, 0), profileIds))
        assertFalse(MusicProfileAdScope.accepts(-1, -1, listOf(-1, 0), profileIds))
    }
}
