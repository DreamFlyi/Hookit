package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.PresetCompatibility
import org.luckypray.dexkit.result.MethodData

/** Additional role evidence for signatures which also describe unrelated host methods. */
internal object PresetCandidateEvidence {
    fun accepts(rule: AppRule, method: MethodData): Boolean {
        if (!PresetCompatibility.owns(rule)) return true
        return when (rule.id) {
            "wps-cache-merchandises" -> memoryMerchandises(method.invokes.map { it.descriptor })
            "clipboard-save" -> method.declaredClass?.fields?.any {
                it.typeName == "com.baidu.input.clipboard.panel.view.EditClipboardItemActivity"
            } == true
            else -> true
        }
    }

    // CacheMgr.g reads the in-memory Map and CacheData; CacheMgr.n has exactly the same
    // parameters/result, but deserializes disk storage. Matching the shape alone returns both.
    internal fun memoryMerchandises(invokes: List<String>): Boolean =
        "Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;" in invokes &&
            invokes.any { it.startsWith("Lcn/wps/kprivilege/impl/CacheData;->") && it.endsWith("(Z)Ljava/lang/Object;") }
}
