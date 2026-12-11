package com.dreamfly.hookit.runtime

internal object MusicPromotionEntries {
    private val keywords = listOf("移动用户", "免流量", "腾讯视频", "铃声", "智能设备")
    fun matches(title: String?) = title != null && keywords.any(title::contains)
    fun <T> filter(entries: List<T>, title: (T) -> String?): List<T> = filter(entries, title) { null }
    fun <T> filter(entries: List<T>, title: (T) -> String?, type: (T) -> Int?): List<T> {
        val promotions = entries.map { matches(title(it)) }
        fun touchesPromotion(index: Int): Boolean {
            for (left in index - 1 downTo 0) {
                if (promotions[left]) return true
                if (type(entries[left]) !in BLANK_TYPES) break
            }
            for (right in index + 1..entries.lastIndex) {
                if (promotions[right]) return true
                if (type(entries[right]) !in BLANK_TYPES) break
            }
            return false
        }
        return entries.filterIndexed { index, entry ->
            !promotions[index] && (type(entry) !in BLANK_TYPES || !touchesPromotion(index))
        }
    }
    private val BLANK_TYPES = setOf(6, 8, 9)
}
