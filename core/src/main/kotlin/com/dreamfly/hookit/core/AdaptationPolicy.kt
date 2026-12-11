package com.dreamfly.hookit.core

/** Normal adaptation verifies changed builds; forced presets always use the configured targets. */
object AdaptationPolicy {
    /**
     * Builds a descriptor from a complete user-supplied method signature.
     *
     * This deliberately does not infer missing fields or search a host APK. A custom rule is
     * either explicit and deterministic, or it remains unresolved for the user to correct.
     */
    fun configuredDescriptor(rule: AppRule): String? {
        val query = rule.query
        if (query.className.isBlank() || query.methodName.isBlank() || query.returnType.isBlank()) return null
        return descriptor(query.className, query.methodName, query.parameters, query.returnType)
    }

    fun direct(rule: AppRule, preset: AppPreset?, versionCode: Long, force: Boolean = false): String? {
        if (preset == null || rule.presetId == null) return null
        if (preset.rules.none { it.presetId == rule.presetId && it.query == rule.query }) return null
        // Framework lifecycle targets are stable and are absent from a host APK's DEX.
        PresetRuntimeTargets.descriptor(rule, preset)?.let { return it }
        if (force) return configuredDescriptor(rule) ?: SocialPresetCatalog.descriptor(rule) ?: rule.descriptor
        if (QqMusicTargets.dynamic(rule) || SocialPresets.dynamic(rule)) return null
        if (versionCode != preset.versionCode) return null
        return configuredDescriptor(rule)
    }

    /** No APK, DEX, or reflection discovery is performed by the force switch. */
    fun forced(profile: AppProfile): AppProfile {
        if (!profile.forcePresets) return profile
        val preset = PresetCatalog.find(profile.packageName) ?: return profile
        return profile.copy(rules = profile.rules.map { rule ->
            if (rule.presetId == null || rule.action == HookAction.PRESET_AUX) rule
            else rule.copy(descriptor = direct(rule, preset, preset.versionCode, force = true))
        })
    }

    private fun descriptor(owner: String, name: String, parameters: List<String>, returnType: String): String =
        "${type(owner)}->$name(${parameters.joinToString("") { type(it) }})${type(returnType)}"

    private fun type(name: String): String = when (name) {
        "void" -> "V"; "boolean" -> "Z"; "byte" -> "B"; "short" -> "S"; "int" -> "I"
        "long" -> "J"; "float" -> "F"; "double" -> "D"; "char" -> "C"
        else -> if (name.endsWith("[]")) "[${type(name.dropLast(2))}" else "L${name.replace('.', '/')};"
    }

    fun selectUnique(candidates: Collection<String>): String? = candidates.distinct().singleOrNull()

    fun canAdaptAll(profiles: Collection<AppProfile>): Boolean = profiles.filterNot { it.forcePresets }.let { eligible ->
        eligible.isNotEmpty() && eligible.all { p ->
            p.rules.any { it.presetId != null } && p.rules.none { it.presetId != null && it.descriptor != null }
        }
    }
}
