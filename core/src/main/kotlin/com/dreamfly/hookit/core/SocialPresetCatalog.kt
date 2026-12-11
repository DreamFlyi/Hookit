/* SPDX-License-Identifier: GPL-3.0-only; see docs/social-presets/NOTICE.md. */
package com.dreamfly.hookit.core

/** Fixed methods observed with MT on X 12.42.0-prod.01 and YouTube 21.43.523. */
object SocialPresetCatalog {
    private val renderers = listOf(
        "Lcom/x/urt/items/post/h;->a(Lcom/x/urt/items/post/g6;Landroidx/compose/foundation/layout/e3;Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;I)V",
        "Lcom/x/urt/items/post/h;->c(Lcom/x/urt/items/post/l6;Landroidx/compose/ui/Modifier;Landroidx/compose/foundation/layout/e3;Landroidx/compose/runtime/Composer;I)V",
        "Lcom/x/urt/items/post/h;->d(Lcom/x/urt/items/post/l6;Landroidx/compose/ui/Modifier;Landroidx/compose/foundation/layout/e3;Landroidx/compose/runtime/Composer;I)V",
        "Lcom/x/urt/items/post/h;->e(Lcom/x/urt/items/post/i6;Landroidx/compose/ui/Modifier;Landroidx/compose/foundation/layout/e3;Landroidx/compose/runtime/Composer;II)V",
        "Lcom/x/urt/items/post/a2;->c(Lcom/x/urt/items/post/g6;Lkotlin/jvm/functions/Function1;ZLcom/x/urt/items/post/translate/grok/p;Lcom/x/urt/items/post/translate/l;Lkotlin/jvm/functions/Function0;Lkotlin/jvm/functions/Function1;Lkotlin/jvm/functions/Function1;Landroidx/compose/runtime/Composer;I)V",
        "Lcom/x/urt/items/post/a2;->h(Lcom/x/urt/items/post/z;Landroidx/compose/ui/Modifier;Landroidx/compose/foundation/layout/e3;Lkotlin/jvm/functions/Function0;Landroidx/compose/runtime/Composer;I)V"
    )
    private val components = SocialPresets.encode(
        "Lvnf;->a(Lhfs;Lwuw;Lwdi;Ljava/util/List;Lwvr;Z)Lhfn;", linkedMapOf(
            "factory" to "Lhpm;->aE(Lhfs;)Lhpl;",
            "height" to "Lwuw;->d:Ljava/lang/Integer;",
            "touch" to "Lwuw;->k:Loi;",
            "serializer" to "Lvgs;->f()[B"
        ))

    /** Used by forced presets only; ordinary adaptation continues to resolve the current APK. */
    fun descriptor(rule: AppRule): String? {
        if (!SocialPresets.owns(rule)) return null
        return when (rule.id) {
            SocialPresets.X_PROMOTED -> SocialPresets.encode(renderers.first(),
                renderers.drop(1).mapIndexed { index, value -> "render$index" to value }.toMap())
            SocialPresets.X_VIDEO -> "Lcom/x/urt/d2;->a(Lcom/x/urt/d2;Lkotlinx/collections/immutable/b;Lcom/x/urt/c2;ZI)Lcom/x/urt/d2;"
            SocialPresets.YT_VIDEO -> "Lacwh;->t(Ljava/util/List;)V"
            SocialPresets.YT_LAYOUT -> "Ladew;->b(Lalfi;)V"
            SocialPresets.YT_SHORTS_ADS -> "Laddk;->x()V"
            in SocialPresets.componentIds -> components
            SocialPresets.YT_PREMIUM_MEASURE -> "Lcom/google/android/apps/youtube/app/red/presenter/CompactYpcOfferModuleView;->onMeasure(II)V"
            SocialPresets.YT_FULLSCREEN -> "Latws;->d([BLvhz;)V"
            SocialPresets.YT_PANEL -> SocialPresets.encode("Lakiy;->U(Lbdso;Lakih;ZZ)Lakij;",
                mapOf("identifier" to "Lakno;->w(Lbdso;)Ljava/lang/String;"))
            else -> null
        }
    }
}
