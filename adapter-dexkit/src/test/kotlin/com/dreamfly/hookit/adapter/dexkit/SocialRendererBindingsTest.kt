/* SPDX-License-Identifier: GPL-3.0-only; see docs/social-presets/NOTICE.md. */
package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.SocialPresets
import org.junit.Assert.*
import org.junit.Test

class SocialRendererBindingsTest {
    private fun renderer(owner: String) =
        "L$owner;->a(Lcom/x/urt/items/post/Model;Landroidx/compose/runtime/Composer;I)V"

    @Test fun aSignatureThatExceedsTheBudgetDoesNotDiscardLaterSurfaces() {
        val first = renderer("host/First")
        val long = renderer("host/" + "Large".repeat(390))
        val last = renderer("host/Last")
        assertNotNull(SocialPresets.encode(long))
        assertNull(SocialPresets.encode(first, mapOf("render0" to long)))
        val encoded = requireNotNull(SocialSearchPolicy.renderBindings(listOf(first, long, last)))
        assertEquals("$first\nrender0=$last", encoded)
    }

    @Test fun repeatedTargetsDoNotConsumeTheSixteenSurfaceLimit() {
        val targets = (0..20).map { renderer("host/Render$it") }
        val encoded = requireNotNull(SocialSearchPolicy.renderBindings(targets.flatMap { listOf(it, it) }))
        val descriptors = encoded.split('\n').map { it.substringAfter('=') }
        assertEquals(targets.take(16), descriptors)
        assertTrue(encoded.length <= 2048)
    }

    @Test fun missingOrUnencodablePrimaryDoesNotPublishAnInvalidBinding() {
        assertNull(SocialSearchPolicy.renderBindings(emptyList()))
        assertNull(SocialSearchPolicy.renderBindings(listOf(renderer("Long".repeat(600)))))
    }
}
