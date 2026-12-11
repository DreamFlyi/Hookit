package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.PresetCompatibility

internal object ScanStrategy {
    fun plan(rule: AppRule, crossVersion: Boolean): PresetCompatibility.Plan {
        val reviewed = PresetCompatibility.plan(rule)
        if (crossVersion && PresetCompatibility.owns(rule)) return reviewed
        return PresetCompatibility.Plan(PresetCompatibility.Kind.EXACT, rule.query.className,
            method = rule.query.methodName, anchors = rule.query.strings)
    }
}
