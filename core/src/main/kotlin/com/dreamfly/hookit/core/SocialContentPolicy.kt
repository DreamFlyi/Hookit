/* SPDX-License-Identifier: GPL-3.0-only; see docs/social-presets/NOTICE.md. */
package com.dreamfly.hookit.core

import java.util.Locale

/** Pure, bounded decisions. Arbitrary post text and unknown component paths never count as ads. */
object SocialContentPolicy {
    enum class Post { UNKNOWN, ORGANIC, PROMOTED }
    private val module = "(?:[a-z]+(?:-[a-z]+)*-[0-9]+-)*"
    private val promoted = Regex("${module}promoted-[a-z]+(?:-[a-z]+)*-[0-9]+(?:-[a-z0-9_]+)*")
    private val organic = Regex("${module}tweet-[0-9]+(?:-[a-z0-9_]+)*")
    fun entry(value: CharSequence): Post {
        if (value.length !in 1..256) return Post.UNKNOWN
        val text = value.toString().lowercase(Locale.ROOT)
        return when {
            promoted.matches(text) -> Post.PROMOTED
            organic.matches(text) -> Post.ORGANIC
            else -> Post.UNKNOWN
        }
    }
    fun promotedAction(value: String, actionClass: Boolean = false): Boolean {
        if (value.length > 256) return false
        val names = listOf("PromotedDismissAd", "PromotedAdsInfo", "PromotedReportAd")
        return value.substringAfterLast('#') in names || actionClass && names.any(value::endsWith)
    }
    private val ads = listOf("carousel_ad", "_ad_with", "_buttoned_layout", "ads_video_with_context",
        "banner_text_icon", "brand_video_shelf", "brand_video_singleton", "carousel_footered_layout",
        "carousel_headered_layout", "compact_landscape_image_layout", "composite_concurrent_carousel_layout",
        "full_width_portrait_image_layout", "full_width_square_image_carousel_layout", "full_width_square_image_layout",
        "hero_promo_image", "image_button_group_layout", "landscape_image_carousel_layout", "landscape_image_wide_button_layout",
        "primetime_promo", "product_details", "shopping_timely_shelf.", "square_image_layout", "text_image_button_layout",
        "text_image_no_button_layout", "video_display_button_group_layout", "video_display_carousel_button_group_layout",
        "video_display_carousel_buttoned_short_dr_layout", "video_display_full_buttoned_short_dr_layout",
        "video_display_full_layout", "watch_metadata_app_promo", "product_sticker.e", "shopping_overlay.e",
        "shopping_description_item.e", "shopping_description_shelf.e", "cta_shelf_card", "product_carousel",
        "shopping_carousel.e", "product_item", "products_in_video")
    private val premium = listOf("premium_upsell", "premium_promo", "subscription_promo", "paid_product_shelf", "statement_banner", "EgliaWd5b29kbGU")
    // Only this shelf's own payload is consulted. Playlist/History menu actions
    // also contain SPunlimited and must not make their containing shelf disappear.
    private val premiumShelfRoot = Regex("^horizontal_shelf(?:_slots)?\\.e(?:ml)?(?:-[a-z]+)*\\|[^|]+\\|(?:[A-Za-z]+Type\\|)+$")
    private val organicPaths = listOf("|comment.", "comment_thread", "home_video_with_context", "library_recent_shelf", "related_video_with_context")
    fun hideYoutube(path: String, enabled: Set<String>, feedContext: Boolean, ownPayload: String? = null): Boolean {
        if (path.isEmpty() || path.length > 8192 || !path.contains('|') || !path.contains(".e")) return false
        if (organicPaths.any(path::contains)) return false
        if (SocialPresets.YT_ADS in enabled && ads.any(path::contains)) return true
        if (SocialPresets.YT_PREMIUM in enabled && premium.any(path::contains)) return true
        if (SocialPresets.YT_PREMIUM in enabled && premiumShelfRoot.matches(path) &&
            ownPayload != null && ownPayload.length <= 1_048_576 && ownPayload.contains("SPunlimited") &&
            !ownPayload.contains("FEhistory") && !ownPayload.contains("FEplaylist_aggregation")) return true
        if (SocialPresets.YT_SHORTS_ACTIONS in enabled &&
            listOf("product_sticker.e", "shopping_overlay.e", "products_in_video", "shopping_carousel.e").any(path::contains)) return true
        // Root-only feed cleanup never matches a nested player's own controls or navigation.
        val root = path.substringBefore('|').substringBefore(".eml")
        if (path.substringAfter('|').split('|').any { it.contains(".eml") }) return false
        if (SocialPresets.YT_GAMES in enabled && root in setOf("horizontal_gaming_shelf", "mini_game_card")) return true
        if (SocialPresets.YT_GAMES in enabled && root == "more_drawer" && ownPayload?.contains("FEmini_app_destination") == true) return true
        if (!feedContext) return false
        val payload = ownPayload?.takeIf { it.length <= 1_048_576 }?.lowercase(Locale.ROOT)
        val rootShelf = root in setOf("horizontal_shelf", "horizontal_shelf_content", "shelf_header")
        if (SocialPresets.YT_PREVIEWS in enabled && rootShelf && payload?.contains("discover videos with preview") == true) return true
        if (SocialPresets.YT_TOPICS in enabled && root in setOf("chips_shelf", "shelf_header") && payload?.contains("explore more topics") == true) return true
        if (root == "shelf_header") {
            if (SocialPresets.YT_SHORTS in enabled && payload?.contains("\u0006shorts") == true) return true
            if (SocialPresets.YT_POSTS in enabled && payload?.contains("\u0005posts") == true) return true
        }
        if (SocialPresets.YT_POSTS in enabled && root in setOf("post_shelf", "post_base_wrapper_slim", "post_base_wrapper")) return true
        return SocialPresets.YT_SHORTS in enabled && root in setOf("shorts_shelf", "inline_shorts", "shorts_grid", "shorts_video_cell")
    }
}
