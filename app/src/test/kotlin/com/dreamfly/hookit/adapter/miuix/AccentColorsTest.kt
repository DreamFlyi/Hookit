package com.dreamfly.hookit.adapter.miuix

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.*
import org.junit.Test

class AccentColorsTest {
    @Test fun parseIsStrictAndAcceptsEveryOpaqueRgbIncludingBlack() {
        for (v in listOf(0, 1, 0xA0B1C2, 0xFFFFFF, AccentColor.DEFAULT)) {
            assertEquals(v, AccentColor.parse(AccentColor.format(v)))
        }
        assertEquals(0x00AA22, AccentColor.parse(" #00aA22 "))
        for (text in listOf("", "#123", "0xff0000", "#FF123456", "-12345", "GGAAAA", "１２３４５６")) {
            assertNull(text, AccentColor.parse(text))
        }
    }

    @Test fun defaultKeepsBothNativeBluesAndCustomColorNeverTintsNeutralSurfaces() {
        for (dark in listOf(false, true)) {
            val stock = managerColors(dark, AccentColor.DEFAULT)
            assertEquals(if (dark) 0x277AF7 else 0x3482FF, stock.miuix.primary.toArgb() and 0xFFFFFF)
            for (seed in listOf(0, 0xFFFFFF, 0xFFFF00, 0x000080, 0xDEAC0D, 0x777777, AccentColor.DEFAULT)) {
                val theme = managerColors(dark, seed)
                val colors = theme.palette
                assertEquals(stock.palette.background, colors.background)
                assertEquals(stock.palette.surface, colors.surface)
                assertEquals(stock.palette.inset, colors.inset)
                val accent = colors.accent.toArgb()
                for (surface in listOf(colors.background, colors.surface, colors.inset, colors.softAccent)) {
                    assertTrue("contrast for ${AccentColor.format(seed)} in dark=$dark",
                        AccentColor.contrast(accent, surface.toArgb()) >= 4.5)
                }
                if (seed != AccentColor.DEFAULT) {
                    assertTrue(AccentColor.contrast(theme.miuix.primary.toArgb(), theme.miuix.onPrimary.toArgb()) >= 4.5)
                }
            }
            assertEquals(stock.miuix.primary, managerColors(dark, -1).miuix.primary)
        }
    }
}
