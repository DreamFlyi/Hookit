package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class MusicPromotionEntriesTest {
    @Test fun deletesAllFivePromotionsAndPreservesNavigationOrder() {
        val entries = listOf("设置", "移动用户免流送会员", "免流量听歌送会员", "腾讯视频 VIP 福利", "消息中心", "铃声专区", "智能设备会员专区", "退出登录")
        val original = entries.toList()
        assertEquals(listOf("设置", "消息中心", "退出登录"), MusicPromotionEntries.filter(entries) { it })
        assertEquals(original, entries)
    }

    @Test fun removesBlankGroupRowsAdjacentToDeletedPromotions() {
        data class Entry(val title: String, val type: Int)
        val entries = listOf(Entry("设置", 2), Entry("分组留白", 8),
            Entry("移动用户免流送会员", 2), Entry("腾讯视频 VIP", 2), Entry("尾部留白", 9),
            Entry("第二个尾部留白", 9), Entry("退出登录", 2))
        val retained = MusicPromotionEntries.filter(entries, Entry::title, Entry::type)
        assertEquals(listOf("设置", "退出登录"), retained.map(Entry::title))
    }

    @Test fun retainsBlankGroupsBetweenOrdinarySettings() {
        data class Entry(val title: String, val type: Int)
        val entries = listOf(Entry("设置", 2), Entry("分组留白", 8), Entry("退出登录", 2))
        assertEquals(3, MusicPromotionEntries.filter(entries, Entry::title, Entry::type).size)
    }

    @Test fun retainsUnknownEntriesAndHandlesHostDecoratedTitles() {
        val entries = listOf(null, "", "隐私设置", "  腾讯视频VIP福利 · 限时领取  ", "定时关闭")
        assertEquals(listOf(null, "", "隐私设置", "定时关闭"), MusicPromotionEntries.filter(entries) { it })
    }
}
