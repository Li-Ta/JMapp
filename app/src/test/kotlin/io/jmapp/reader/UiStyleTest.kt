package io.jmapp.reader

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStyleTest {
    private fun luminance(color: Color): Double {
        fun channel(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    @Test
    fun allStylesResolveAndMeetContrast() {
        assertEquals(6, UiStyle.entries.size)
        assertEquals(5, UiStyle.LiquidStyles.size)
        assertTrue(UiStyle.LiquidStyles.all(UiStyle::isLiquid))
        assertTrue(UiStyle.LiquidStyles.all { it.shortTitle.isNotBlank() })
        assertEquals(5, UiStyle.LiquidStyles.map(UiStyle::shortTitle).toSet().size)
        assertFalse(UiStyle.Classic.isLiquid)
        assertEquals(UiStyle.Default, UiStyle.fromName(null))
        assertEquals(UiStyle.Default, UiStyle.fromName("unknown"))
        assertEquals(UiStyle.Default, UiStyle.liquidFromName(null))
        assertEquals(UiStyle.Default, UiStyle.liquidFromName(UiStyle.Classic.name))
        assertEquals(UiStyle.Lavender, UiStyle.liquidFromName(UiStyle.Lavender.name))

        val lightBgs = mutableSetOf<Color>()
        val darkBgs = mutableSetOf<Color>()
        for (style in UiStyle.entries) {
            assertEquals(style, UiStyle.fromName(style.name))
            val light = style.colorScheme(dark = false)
            val dark = style.colorScheme(dark = true)
            if (style.isLiquid) {
                assertTrue("distinct light bg for $style", lightBgs.add(light.background))
                assertTrue("distinct dark bg for $style", darkBgs.add(dark.background))
            }
            for ((label, scheme) in listOf("light" to light, "dark" to dark)) {
                assertTrue("$style $label onSurface/background >= 4.5", contrast(scheme.onSurface, scheme.background) >= 4.5)
                assertTrue("$style $label onSurfaceVariant/background >= 4.5", contrast(scheme.onSurfaceVariant, scheme.background) >= 4.5)
                assertTrue("$style $label onPrimary/primary >= 4.5", contrast(scheme.onPrimary, scheme.primary) >= 4.5)
                assertTrue("$style $label onPrimaryContainer/primaryContainer >= 4.5", contrast(scheme.onPrimaryContainer, scheme.primaryContainer) >= 4.5)
            }
        }
    }

    @Test
    fun themeModeReaderModeAndPrivacyPinWork() {
        assertTrue(ThemeMode.System.isDark(true))
        assertFalse(ThemeMode.System.isDark(false))
        assertFalse(ThemeMode.Light.isDark(true))
        assertTrue(ThemeMode.Dark.isDark(false))
        assertEquals(ThemeMode.Dark, ThemeMode.fromName("Dark"))
        assertEquals(ThemeMode.System, ThemeMode.fromName("unknown"))

        assertFalse(ReaderMode.Vertical.isHorizontal)
        assertTrue(ReaderMode.Horizontal.isHorizontal)
        assertTrue(ReaderMode.HorizontalRtl.isHorizontal)

        val hash = hashPrivacyPin("2580")
        assertTrue(verifyPrivacyPin("2580", hash))
        assertFalse(verifyPrivacyPin("0000", hash))
        assertFalse(verifyPrivacyPin("2580", null))
    }
}
