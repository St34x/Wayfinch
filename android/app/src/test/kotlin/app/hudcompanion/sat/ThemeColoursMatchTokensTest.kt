// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import app.hudcompanion.uitokens.generated.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * S0-1 (T1.378): the app theme takes its colours from the tokens. Resource XML cannot read a Kotlin constant, so the
 * colour files mirror `Color.Phone` / `Color.PhoneDark` and this test fails when one differs; the theme names only
 * `@color/token_*` references, never a literal.
 */
class ThemeColoursMatchTokensTest {
    private val res = File(androidRoot, "app/src/main/res")

    private fun parse(text: String): Map<String, Long> =
        Regex("""<color name="(\w+)">#([0-9A-Fa-f]{6})</color>""")
            .findAll(text)
            .associate { it.groupValues[1] to (0xFF000000 or it.groupValues[2].toLong(HEX)) }

    private fun colours(dir: String): Map<String, Long> = parse(File(res, "$dir/colors_tokens.xml").readText())

    private val light =
        mapOf(
            "token_background" to Color.Phone.BACKGROUND,
            "token_surface" to Color.Phone.SURFACE,
            "token_surface_variant" to Color.Phone.SURFACE_VARIANT,
            "token_on_surface" to Color.Phone.ON_SURFACE,
            "token_muted" to Color.Phone.MUTED,
            "token_outline" to Color.Phone.OUTLINE,
            "token_outline_variant" to Color.Phone.OUTLINE_VARIANT,
            "token_accent" to Color.Phone.ACCENT,
            "token_on_accent" to Color.Phone.ON_ACCENT,
            "token_critical" to Color.Phone.CRITICAL,
            "token_attention" to Color.Phone.ATTENTION,
            "token_icon_tint" to Color.Phone.ICON_TINT,
            "token_composer_outline" to Color.Phone.COMPOSER_OUTLINE,
            "token_composer_icon" to Color.Phone.COMPOSER_ICON,
            "token_surface_well" to Color.Phone.SURFACE_WELL,
            "token_slider_fill" to Color.Phone.SLIDER_FILL,
        )
    private val dark =
        mapOf(
            "token_background" to Color.PhoneDark.BACKGROUND,
            "token_surface" to Color.PhoneDark.SURFACE,
            "token_surface_variant" to Color.PhoneDark.SURFACE_VARIANT,
            "token_on_surface" to Color.PhoneDark.ON_SURFACE,
            "token_muted" to Color.PhoneDark.MUTED,
            "token_outline" to Color.PhoneDark.OUTLINE,
            "token_outline_variant" to Color.PhoneDark.OUTLINE_VARIANT,
            "token_accent" to Color.PhoneDark.ACCENT,
            "token_on_accent" to Color.PhoneDark.ON_ACCENT,
            "token_critical" to Color.PhoneDark.CRITICAL,
            "token_attention" to Color.PhoneDark.ATTENTION,
            "token_icon_tint" to Color.PhoneDark.ICON_TINT,
            "token_composer_outline" to Color.PhoneDark.COMPOSER_OUTLINE,
            "token_composer_icon" to Color.PhoneDark.COMPOSER_ICON,
            "token_surface_well" to Color.PhoneDark.SURFACE_WELL,
            "token_slider_fill" to Color.PhoneDark.SLIDER_FILL,
        )

    @Test
    fun `the light colour file equals the Phone tokens`() {
        assertEquals(light, colours("values"))
    }

    @Test
    fun `the night colour file equals the PhoneDark tokens`() {
        assertEquals(dark, colours("values-night"))
    }

    @Test
    fun `both themes set window and text colours from token references only`() {
        for (dir in listOf("values", "values-night")) {
            val theme = File(res, "$dir/themes.xml").readText()
            val code = theme.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
            for ((attr, token) in WIRING) {
                assertTrue(
                    code.contains("""<item name="android:$attr">@color/$token</item>"""),
                    "$dir/themes.xml: android:$attr must be @color/$token",
                )
            }
            assertFalse(Regex("#[0-9A-Fa-f]{6,8}").containsMatchIn(code), "$dir/themes.xml holds a colour literal")
        }
    }

    @Test
    fun `negative - a drifted colour is seen by the comparison`() {
        val text = File(res, "values/colors_tokens.xml").readText()
        assertEquals(light, parse(text))
        val drifted = parse(text.replace("#616161", "#757575"))
        assertTrue(drifted != light, "a placeholder grey in the colour file must fail the comparison")
    }

    private companion object {
        const val HEX = 16
        val WIRING =
            listOf(
                "windowBackground" to "token_background",
                "colorBackground" to "token_background",
                "textColorPrimary" to "token_on_surface",
                "textColorSecondary" to "token_muted",
                "colorAccent" to "token_accent",
            )
    }
}
