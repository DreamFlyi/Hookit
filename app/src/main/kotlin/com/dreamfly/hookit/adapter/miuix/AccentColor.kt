package com.dreamfly.hookit.adapter.miuix

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Opaque sRGB; persisted and displayed as 24 bits, never as signed ARGB or a palette index. */
object AccentColor {
    /** HyperOS system blue, identical to the stock Miuix light primary. */
    const val DEFAULT = 0x3482FF
    private const val WHITE = 0xFFFFFF
    private val hex = Regex("[0-9a-fA-F]{6}")

    fun valid(rgb: Int) = rgb in 0..WHITE
    fun parse(text: String): Int? = text.trim().removePrefix("#").takeIf(hex::matches)?.toInt(16)
    fun format(rgb: Int) = "#" + rgb.toString(16).uppercase().padStart(6, '0')
    fun swatch(rgb: Int) = Color(rgb or 0xFF000000.toInt())

    internal fun mix(start: Int, end: Int, fraction: Double): Int {
        fun channel(shift: Int): Int {
            val a = (start shr shift) and 255
            val b = (end shr shift) and 255
            return (a + (b - a) * fraction).roundToInt() shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    private fun luminance(rgb: Int): Double {
        fun linear(shift: Int): Double {
            val c = ((rgb shr shift) and 255) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    internal fun contrast(first: Int, second: Int): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    fun onColor(rgb: Int) = if (contrast(rgb, WHITE) >= contrast(rgb, 0)) WHITE else 0

    /** Keep the chosen hue; move only far enough toward the readable end for these surfaces. */
    internal fun tone(seed: Int, dark: Boolean, minimum: Double, vararg surfaces: Int): Int {
        fun passes(rgb: Int) = surfaces.all { contrast(rgb, it) >= minimum }
        if (passes(seed)) return seed
        val end = if (dark) WHITE else 0
        var lo = 0
        var hi = 255
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (passes(mix(seed, end, mid / 255.0))) hi = mid else lo = mid + 1
        }
        return mix(seed, end, hi / 255.0)
    }
}
