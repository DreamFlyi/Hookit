package com.dreamfly.hookit.runtime

/** UI decisions are explicit protocol actions; hiding a window is not an acknowledgement. */
internal object HostAdaptationActions {
    fun dismiss(allowIgnore: Boolean) = if (allowIgnore) "ignore" else "cancel"
    fun closesPrompt(action: String) = action in setOf("ignore", "never", "cancel")
    fun acceptedDismissal(action: String, responsePresent: Boolean, responseToken: String?,
        dismissed: Boolean = false, waiting: Boolean = false) =
        closesPrompt(action) && responsePresent && responseToken == null && dismissed && !waiting
}
