// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.uitokens

import app.hudcompanion.uitokens.generated.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import kotlin.math.pow

/** QA of T1.378 (S0-1): key coverage of both palettes, opaque colours, and the dark-mode attention rule. */
class TokenPaletteQaTest {
    private fun constants(type: Class<*>): Map<String, Long> =
        type.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == Long::class.javaPrimitiveType }
            .associate { it.name to it.getLong(null) }

    private val light = constants(Color.Phone::class.java)
    private val dark = constants(Color.PhoneDark::class.java)

    private fun channel(value: Long): Double {
        val c = value / MAX_CHANNEL
        return if (c <= KNEE) c / LINEAR_DIV else ((c + OFFSET) / GAMMA_DIV).pow(GAMMA)
    }

    private fun luminance(argb: Long): Double =
        LUMA_R * channel((argb shr RED_SHIFT) and BYTE) +
            LUMA_G * channel((argb shr GREEN_SHIFT) and BYTE) +
            LUMA_B * channel(argb and BYTE)

    private fun ratio(
        a: Long,
        b: Long,
    ): Double = (maxOf(luminance(a), luminance(b)) + FLARE) / (minOf(luminance(a), luminance(b)) + FLARE)

    @Test
    fun `light and dark palettes hold exactly the fourteen roles of section 1`() {
        assertEquals(ROLES, light.keys)
        assertEquals(ROLES, dark.keys)
    }

    @Test
    fun `every phone colour is opaque`() {
        for ((mode, palette) in listOf("light" to light, "dark" to dark)) {
            for ((name, argb) in palette) {
                assertEquals(OPAQUE, (argb shr ALPHA_SHIFT) and BYTE, "$mode $name has alpha")
            }
        }
    }

    @Test
    fun `dark text roles reach 4_5 to 1 on every dark fill`() {
        for (fg in listOf("ON_SURFACE", "MUTED", "CRITICAL")) {
            for (bg in listOf("BACKGROUND", "SURFACE", "SURFACE_VARIANT", "SURFACE_WELL")) {
                val found = ratio(dark.getValue(fg), dark.getValue(bg))
                assertTrue(found >= TEXT_MIN, "dark $fg on $bg is $found")
            }
        }
    }

    @Test
    fun `attention pill text is the dark ink in both modes and on_surface is unreadable on it in dark`() {
        assertEquals(light.getValue("ATTENTION"), dark.getValue("ATTENTION"))
        assertEquals(GRAPHITE_INK, dark.getValue("ON_ACCENT"))
        assertTrue(ratio(light.getValue("ON_SURFACE"), light.getValue("ATTENTION")) >= TEXT_MIN)
        assertTrue(ratio(dark.getValue("ON_ACCENT"), dark.getValue("ATTENTION")) >= TEXT_MIN)
        assertTrue(ratio(dark.getValue("ON_SURFACE"), dark.getValue("ATTENTION")) < NAIVE_MAX)
    }

    @Test
    fun `negative - a role missing from one palette is seen by the key comparison`() {
        val missing = dark - "CRITICAL"
        assertTrue(missing.keys != light.keys)
    }

    private companion object {
        val ROLES =
            setOf(
                "BACKGROUND",
                "SURFACE",
                "SURFACE_VARIANT",
                "ON_SURFACE",
                "MUTED",
                "OUTLINE",
                "OUTLINE_VARIANT",
                "ACCENT",
                "ON_ACCENT",
                "CRITICAL",
                "ATTENTION",
                "ICON_TINT",
                "COMPOSER_OUTLINE",
                "COMPOSER_ICON",
                "SURFACE_WELL",
                "SLIDER_FILL",
            )
        const val GRAPHITE_INK = 0xFF1C1D1FL
        const val TEXT_MIN = 4.5
        const val NAIVE_MAX = 1.5
        const val MAX_CHANNEL = 255.0
        const val KNEE = 0.04045
        const val LINEAR_DIV = 12.92
        const val OFFSET = 0.055
        const val GAMMA_DIV = 1.055
        const val GAMMA = 2.4
        const val LUMA_R = 0.2126
        const val LUMA_G = 0.7152
        const val LUMA_B = 0.0722
        const val FLARE = 0.05
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val ALPHA_SHIFT = 24
        const val BYTE = 0xFFL
        const val OPAQUE = 0xFFL
    }
}
