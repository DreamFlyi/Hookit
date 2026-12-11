package com.dreamfly.hookit.core

import com.google.re2j.Pattern

/** Precompiled, linear-time regex. Unsupported expressions are rejected while saving, not in a hook. */
class ExtensionClipboardMatcher(settings: ExtensionSettings) {
    private val keywords = settings.clipboardKeywords
    private val patterns = if (settings.clipboardRegex) keywords.map(Pattern::compile) else null
    fun matches(text: String): Boolean = keywords.isEmpty() || patterns?.any { it.matcher(text).find() }
        ?: keywords.any(text::contains)
    companion object {
        fun validate(settings: ExtensionSettings) {
            if (settings.clipboardRegex) settings.clipboardKeywords.forEach { pattern ->
                try { Pattern.compile(pattern) }
                catch (error: com.google.re2j.PatternSyntaxException) { throw IllegalArgumentException("剪贴板正则无效（RE2 不支持回溯引用和环视）：${error.message}", error) }
            }
        }
    }
}
