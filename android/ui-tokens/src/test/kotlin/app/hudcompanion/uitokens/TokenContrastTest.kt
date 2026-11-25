// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.uitokens

import app.hudcompanion.uitokens.generated.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.pow

/** S0-1 (T1.378): the final colour tokens meet the contrast floors of `10-phone-screens` section 1, light and dark. */
class TokenContrastTest {
    private fun channel(value: Long): Double {
        val c = value / MAX_CHANNEL
        return if (c <= LINEAR_KNEE) c / LINEAR_DIV else ((c + GAMMA_OFFSET) / GAMMA_DIV).pow(GAMMA)
    }

    private fun luminance(argb: Long): Double =
        LUMA_R * channel((argb shr RED_SHIFT) and BYTE) +
            LUMA_G * channel((argb shr GREEN_SHIFT) and BYTE) +
            LUMA_B * channel(argb and BYTE)

    /** WCAG 2.x contrast ratio of two opaque colours. */
    private fun ratio(
        a: Long,
        b: Long,
    ): Double {
        val hi = maxOf(luminance(a), luminance(b))
        val lo = minOf(luminance(a), luminance(b))
        return (hi + FLARE) / (lo + FLARE)
    }

    /** One mode of the palette by role name; `on_attention` is the text colour on the attention fill. */
    private val light =
        mapOf(
            "background" to Color.Phone.BACKGROUND,
            "surface" to Color.Phone.SURFACE,
            "surface_variant" to Color.Phone.SURFACE_VARIANT,
            "on_surface" to Color.Phone.ON_SURFACE,
            "muted" to Color.Phone.MUTED,
            "outline" to Color.Phone.OUTLINE,
            "accent" to Color.Phone.ACCENT,
            "on_accent" to Color.Phone.ON_ACCENT,
            "critical" to Color.Phone.CRITICAL,
            "attention" to Color.Phone.ATTENTION,
            "on_attention" to Color.Phone.ON_SURFACE,
            "surface_well" to Color.Phone.SURFACE_WELL,
            "slider_fill" to Color.Phone.SLIDER_FILL,
        )
    private val dark =
        mapOf(
            "background" to Color.PhoneDark.BACKGROUND,
            "surface" to Color.PhoneDark.SURFACE,
            "surface_variant" to Color.PhoneDark.SURFACE_VARIANT,
            "on_surface" to Color.PhoneDark.ON_SURFACE,
            "muted" to Color.PhoneDark.MUTED,
            "outline" to Color.PhoneDark.OUTLINE,
            "accent" to Color.PhoneDark.ACCENT,
            "on_accent" to Color.PhoneDark.ON_ACCENT,
            "critical" to Color.PhoneDark.CRITICAL,
            "attention" to Color.PhoneDark.ATTENTION,
            "on_attention" to Color.PhoneDark.ON_ACCENT,
            "surface_well" to Color.PhoneDark.SURFACE_WELL,
            "slider_fill" to Color.PhoneDark.SLIDER_FILL,
        )

    private val textPairs =
        listOf(
            "on_surface" to "background",
            "on_surface" to "surface",
            "on_surface" to "surface_variant",
            "on_attention" to "attention",
            "muted" to "background",
            "muted" to "surface",
            "muted" to "surface_variant",
            "on_accent" to "accent",
            "critical" to "background",
            "critical" to "surface",
            "on_surface" to "surface_well",
            "muted" to "surface_well",
            "on_surface" to "slider_fill",
        )

    private val outlinePairs =
        listOf(
            "outline" to "background",
            "outline" to "surface",
            "outline" to "surface_well",
            "accent" to "background",
            "accent" to "surface",
        )

    private fun check(
        pairs: List<Pair<String, String>>,
        floor: Double,
    ) {
        for ((mode, palette) in listOf("light" to light, "dark" to dark)) {
            for ((fg, bg) in pairs) {
                val found = ratio(palette.getValue(fg), palette.getValue(bg))
                assertTrue(found >= floor, "$mode $fg on $bg is $found, under $floor")
            }
        }
    }

    @Test
    fun `text pairs reach 4_5 to 1 in both modes`() = check(textPairs, TEXT_MIN)

    @Test
    fun `outline and focus pairs reach 3 to 1 in both modes`() = check(outlinePairs, OUTLINE_MIN)

    @Test
    fun `the slider fill stays visible against its track in both modes`() {
        for ((mode, palette) in listOf("light" to light, "dark" to dark)) {
            val found = ratio(palette.getValue("slider_fill"), palette.getValue("surface_well"))
            assertTrue(found >= FILL_MIN, "$mode slider_fill on surface_well is $found, under $FILL_MIN")
        }
    }

    @Test
    fun `the dark layers are lighter step by step from the well to the raised surface`() {
        val order = listOf("surface_well", "background", "surface", "surface_variant")
        val lums = order.map { luminance(dark.getValue(it)) }
        assertEquals(lums.sorted(), lums, "dark layers $order must rise in luminance")
        assertTrue(luminance(dark.getValue("background")) > 0.0, "the dark window is graphite, not black")
    }

    @Test
    fun `the values of section 1 are the generated constants`() {
        assertEquals(0xFFEEEEEE, Color.Phone.BACKGROUND)
        assertEquals(0xFF616161, Color.Phone.MUTED)
        assertEquals(0xFF808080, Color.Phone.OUTLINE)
        assertEquals(0xFFC62828, Color.Phone.CRITICAL)
        assertEquals(0xFFFFFFFF, Color.Phone.SURFACE_WELL)
        assertEquals(0xFF8F8F8F, Color.Phone.SLIDER_FILL)
        assertEquals(0xFF232427, Color.PhoneDark.BACKGROUND)
        assertEquals(0xFF2D2E31, Color.PhoneDark.SURFACE)
        assertEquals(0xFF38393D, Color.PhoneDark.SURFACE_VARIANT)
        assertEquals(0xFFECEBE7, Color.PhoneDark.ON_SURFACE)
        assertEquals(0xFFABAAA5, Color.PhoneDark.MUTED)
        assertEquals(0xFF8E8D8A, Color.PhoneDark.OUTLINE)
        assertEquals(0xFF45464A, Color.PhoneDark.OUTLINE_VARIANT)
        assertEquals(0xFFECEBE7, Color.PhoneDark.ACCENT)
        assertEquals(0xFF1C1D1F, Color.PhoneDark.ON_ACCENT)
        assertEquals(0xFFFF8A80, Color.PhoneDark.CRITICAL)
        assertEquals(0xFFECEBE7, Color.PhoneDark.ICON_TINT)
        assertEquals(0xFF1C1D1F, Color.PhoneDark.SURFACE_WELL)
        assertEquals(0xFF4E4F54, Color.PhoneDark.SLIDER_FILL)
    }

    @Test
    fun `the composer outline and icon tokens hold 3 to 1 on background and surface in both themes`() {
        val themes =
            mapOf(
                "light" to listOf(Color.Phone.BACKGROUND, Color.Phone.SURFACE),
                "dark" to listOf(Color.PhoneDark.BACKGROUND, Color.PhoneDark.SURFACE),
            )
        val roles =
            mapOf(
                "light composer_outline" to Color.Phone.COMPOSER_OUTLINE,
                "light composer_icon" to Color.Phone.COMPOSER_ICON,
                "dark composer_outline" to Color.PhoneDark.COMPOSER_OUTLINE,
                "dark composer_icon" to Color.PhoneDark.COMPOSER_ICON,
                "light muted (the focused outline)" to Color.Phone.MUTED,
                "dark muted (the focused outline)" to Color.PhoneDark.MUTED,
            )
        for ((name, colour) in roles) {
            for (ground in themes.getValue(name.substringBefore(' '))) {
                val got = ratio(colour, ground)
                assertTrue(got >= OUTLINE_MIN, "$name on $ground: $got")
            }
        }
    }

    @Test
    fun `the composer outline and icon are muted against the tokens they replace in the composer`() {
        assertEquals(0xFF888888, Color.Phone.COMPOSER_OUTLINE)
        assertEquals(0xFF444444, Color.Phone.COMPOSER_ICON)
        assertEquals(0xFF797876, Color.PhoneDark.COMPOSER_OUTLINE)
        assertEquals(0xFFBEBDBB, Color.PhoneDark.COMPOSER_ICON)
        val pairs =
            listOf(
                Triple(Color.PhoneDark.COMPOSER_OUTLINE, Color.PhoneDark.OUTLINE, Color.PhoneDark.BACKGROUND),
                Triple(Color.PhoneDark.COMPOSER_ICON, Color.PhoneDark.ICON_TINT, Color.PhoneDark.BACKGROUND),
                Triple(Color.Phone.COMPOSER_OUTLINE, Color.Phone.OUTLINE, Color.Phone.BACKGROUND),
                Triple(Color.Phone.COMPOSER_ICON, Color.Phone.ICON_TINT, Color.Phone.BACKGROUND),
            )
        for ((calm, bright, ground) in pairs) {
            assertTrue(ratio(calm, ground) < ratio(bright, ground), "$calm is not calmer than $bright")
        }
    }

    @Test
    fun `the ratio function matches known WCAG values`() {
        assertEquals(WHITE_ON_BLACK, ratio(0xFFFFFFFF, 0xFF000000), 0.001)
        assertEquals(1.0, ratio(0xFF123456, 0xFF123456), 0.0001)
    }

    @Test
    fun `negative - the old placeholder greys fail where the final tokens pass`() {
        assertTrue(ratio(PLACEHOLDER_MUTED, Color.Phone.BACKGROUND) < TEXT_MIN)
        val critical = ratio(PLACEHOLDER_CRITICAL, Color.Phone.ON_SURFACE)
        assertTrue(critical < OUTLINE_MIN, "placeholder critical looked like text: $critical")
    }

    private companion object {
        const val TEXT_MIN = 4.5
        const val OUTLINE_MIN = 3.0
        const val FILL_MIN = 2.0
        const val WHITE_ON_BLACK = 21.0
        const val PLACEHOLDER_MUTED = 0xFF757575
        const val PLACEHOLDER_CRITICAL = 0xFF222222
        const val MAX_CHANNEL = 255.0
        const val LINEAR_KNEE = 0.04045
        const val LINEAR_DIV = 12.92
        const val GAMMA_OFFSET = 0.055
        const val GAMMA_DIV = 1.055
        const val GAMMA = 2.4
        const val LUMA_R = 0.2126
        const val LUMA_G = 0.7152
        const val LUMA_B = 0.0722
        const val FLARE = 0.05
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val BYTE = 0xFFL
    }
}
