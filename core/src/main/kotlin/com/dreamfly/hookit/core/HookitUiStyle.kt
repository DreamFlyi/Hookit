package com.dreamfly.hookit.core

/**
 * Shared by the Compose manager and the resource-free Android dialogs rendered inside host
 * processes. Values follow the HyperOS (Miuix) neutral palette so both surfaces read as one app.
 */
object HookitUiStyle {
    const val CARD_RADIUS = 16
    const val CONTROL_RADIUS = 16
    const val DIALOG_RADIUS = 32
    data class Colors(val background: Long, val surface: Long, val inset: Long, val ink: Long,
        val secondary: Long, val line: Long, val accent: Long, val softAccent: Long,
        val success: Long, val warning: Long, val danger: Long, val onAccent: Long)
    val light = Colors(
        background = 0xFFF7F7F7, surface = 0xFFFFFFFF, inset = 0xFFF0F0F0, ink = 0xFF000000,
        secondary = 0xFF666666, line = 0xFFE0E0E0, accent = 0xFF3482FF, softAccent = 0xFFEAF2FF,
        success = 0xFF16843F, warning = 0xFFB25E00, danger = 0xFFD8352A, onAccent = 0xFFFFFFFF)
    val dark = Colors(
        background = 0xFF000000, surface = 0xFF242424, inset = 0xFF2F2F2F, ink = 0xFFF2F2F2,
        secondary = 0xFFA6A6A6, line = 0xFF393939, accent = 0xFF4B93FF, softAccent = 0xFF18283F,
        success = 0xFF5BD68A, warning = 0xFFFFB54C, danger = 0xFFFF7A6E, onAccent = 0xFFFFFFFF)
}
