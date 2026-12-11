package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.*
import org.junit.Assert.*
import org.junit.Test

class SocialSearchPolicyTest {
    @Test fun unsupportedCandidatesDoNotAbortTheRestOfAStructuralSearch() {
        // These shapes occur in the installed X 12.42 / YouTube 21.43 APKs. Their
        // signatures exceed the rule format or contain Kotlin's DEX-only mangling.
        val oversized = "Lcom/x/urt/ui/b;->g(" + "I".repeat(29) + ")V"
        val mangled = "Lapp/rive/core/CommandQueue;->advanceStateMachine-DDXDRQI(JJ)V"
        val fullscreen = "Latws;->d([BLvhz;)V"
        val video = "Lcom/x/urt/d2;->a(Lcom/x/urt/d2;Lkotlinx/collections/immutable/b;Lcom/x/urt/c2;ZI)Lcom/x/urt/d2;"
        val promoted = SocialPresets.entries.first { it.packageName == SocialPresets.X }.rules.first { it.id == SocialPresets.X_PROMOTED }
        val renderers = SocialPresets.bindings(promoted.copy(descriptor = SocialPresetCatalog.descriptor(promoted))).values.toList()
        assertNull(SocialSearchPolicy.signature(oversized))
        assertNull(SocialSearchPolicy.signature(mangled))
        assertEquals(listOf(fullscreen), listOf(oversized, mangled, fullscreen).filter {
            SocialSearchPolicy.accepts(SocialPresets.YT_FULLSCREEN, it)
        })
        assertEquals(listOf(video), listOf(oversized, mangled, video).filter {
            SocialSearchPolicy.accepts(SocialPresets.X_VIDEO, it)
        })
        assertEquals(6, renderers.size)
        assertEquals(renderers, (listOf(oversized, mangled) + renderers).filter {
            SocialSearchPolicy.accepts(SocialPresets.X_PROMOTED, it)
        })
        assertFalse(SocialSearchPolicy.accepts(SocialPresets.YT_FULLSCREEN, "Lhost/Type;->show(II)V"))
    }

    @Test fun renderEligibilityDoesNotChangeWhenObfuscatorRenamesTheMethod() {
        val shape = MethodQuery("com.x.urt.items.post.Render", "a", "void",
            listOf("com.x.urt.items.post.Model", SocialPresets.COMPOSER, "int"))
        assertEquals(310, SocialSearchPolicy.renderScore(shape, true))
        assertEquals(SocialSearchPolicy.renderScore(shape, true), SocialSearchPolicy.renderScore(shape.copy(methodName = "longerName"), true))
        assertEquals(0, SocialSearchPolicy.renderScore(shape.copy(returnType = "int"), true))
    }
    @Test fun rendererPrefilterKeepsRelocatedOwnersAndRequiresTheFirstModelParameter() {
        val promoted = SocialPresets.entries.first { it.packageName == SocialPresets.X }.rules.first { it.id == SocialPresets.X_PROMOTED }
        val descriptors = SocialPresets.bindings(promoted.copy(descriptor = SocialPresetCatalog.descriptor(promoted))).values
        descriptors.forEach { descriptor ->
            assertEquals(SocialSearchPolicy.signature(descriptor), SocialSearchPolicy.renderSignature(descriptor))
        }
        val relocated = "Lobfuscated/a;->renamed(Lcom/x/urt/items/post/Model;Landroidx/compose/runtime/Composer;I)V"
        assertNotNull(SocialSearchPolicy.renderSignature(relocated))
        assertNull(SocialSearchPolicy.renderSignature("Lhost/Other;->a(Ljava/lang/Object;Lcom/x/urt/items/post/Model;Landroidx/compose/runtime/Composer;I)V"))
        val arrayModel = "Lhost/Other;->a([Lcom/x/urt/items/post/Model;Landroidx/compose/runtime/Composer;I)V"
        assertEquals(SocialSearchPolicy.signature(arrayModel)?.takeIf(SocialPresets::renderShape), SocialSearchPolicy.renderSignature(arrayModel))
        assertNull(SocialSearchPolicy.renderSignature("Lhost/Other;->a(Lcom/x/urt/items/post/Model;)V"))
    }
    @Test fun multipleDatasetCopiesRemainAmbiguousWithoutACallerWitness() {
        assertNull(AdaptationPolicy.selectUnique(SocialSearchPolicy.videoCandidates(listOf("short" to false, "longName" to false))))
        assertEquals(listOf("longName"), SocialSearchPolicy.videoCandidates(listOf("short" to false, "longName" to true)))
        assertNull(AdaptationPolicy.selectUnique(SocialSearchPolicy.videoCandidates(listOf("a" to true, "b" to true))))
    }
}
