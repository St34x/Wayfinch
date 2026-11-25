// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.379b round 1: the numbers and colours of the recipes in `10-phone-screens.md` section 2, from the tokens. */
class KitRecipeTest {
    private fun light(role: Role): Int = KitColours.of(role, night = false)

    private fun look(style: KitButtonStyle) = buttonLook(style, night = false)

    @Test
    fun `AC-01 the palettes are the final phone tokens of both modes`() {
        assertEquals(0xFFC62828.toInt(), KitColours.of(Role.CRITICAL, night = false))
        assertEquals(0xFFFF8A80.toInt(), KitColours.of(Role.CRITICAL, night = true))
        assertEquals(0xFF111111.toInt(), KitColours.of(Role.ACCENT, night = false))
        assertEquals(0xFFECEBE7.toInt(), KitColours.of(Role.ACCENT, night = true))
        assertEquals(0xFFFFFFFF.toInt(), KitColours.of(Role.SURFACE, night = false))
        assertEquals(0xFF2D2E31.toInt(), KitColours.of(Role.SURFACE, night = true))
    }

    @Test
    fun `AC-02 the filled button draws accent with on_accent and no outline`() {
        val filled = look(KitButtonStyle.FILLED)
        assertEquals(light(Role.ACCENT), filled.fill)
        assertEquals(light(Role.ON_ACCENT), filled.content)
        assertNull(filled.outline)
    }

    @Test
    fun `AC-02 the outlined button has no fill and the outline colour`() {
        val outlined = look(KitButtonStyle.OUTLINED)
        assertNull(outlined.fill)
        assertEquals(light(Role.OUTLINE), outlined.outline)
        assertEquals(light(Role.ON_SURFACE), outlined.content)
    }

    @Test
    fun `AC-02 the text button draws on_surface without a shape line`() {
        val text = look(KitButtonStyle.TEXT)
        assertNull(text.fill)
        assertNull(text.outline)
        assertEquals(light(Role.ON_SURFACE), text.content)
    }

    @Test
    fun `AC-02 the destructive button draws critical without a shape line`() {
        val destructive = look(KitButtonStyle.DESTRUCTIVE)
        assertNull(destructive.fill)
        assertNull(destructive.outline)
        assertEquals(light(Role.CRITICAL), destructive.content)
    }

    @Test
    fun `AC-02 a pressed shape fills with surface_variant except the filled button`() {
        listOf(KitButtonStyle.OUTLINED, KitButtonStyle.TEXT, KitButtonStyle.DESTRUCTIVE).forEach {
            assertEquals(light(Role.SURFACE_VARIANT), look(it).pressedFill, it.name)
        }
        assertEquals(light(Role.ACCENT), look(KitButtonStyle.FILLED).pressedFill)
    }

    @Test
    fun `AC-02 a button is 48 dp, radius 12 on the screen and 8 in a container, padded 24 across and 8 above`() {
        assertEquals(48, KitGeometry.BUTTON_DP)
        assertEquals(12, KitGeometry.BUTTON_RADIUS_DP)
        assertEquals(8, KitGeometry.BUTTON_RADIUS_NESTED_DP)
        assertEquals(24, KitGeometry.BUTTON_PADDING_X_DP)
    }

    @Test
    fun `AC-02 a disabled control is drawn at 38 percent`() {
        assertEquals(0.38f, disabledAlpha(), 0.0001f)
    }

    @Test
    fun `AC-03 two buttons are 8 apart and stack from font scale 1_5`() {
        assertEquals(8, KitGeometry.BUTTON_GAP_DP)
        assertFalse(stacksAt(1.0f))
        assertFalse(stacksAt(1.49f))
        assertTrue(stacksAt(1.5f))
        assertTrue(stacksAt(2.0f))
    }

    @Test
    fun `AC-04 a field is in error before focus before rest`() {
        val rest = fieldEdge(focused = false, hasError = false, night = false)
        assertEquals(FieldEdge(1, light(Role.OUTLINE)), rest)
        val focus = fieldEdge(focused = true, hasError = false, night = false)
        assertEquals(FieldEdge(2, light(Role.ACCENT)), focus)
        val error = fieldEdge(focused = true, hasError = true, night = false)
        assertEquals(FieldEdge(2, light(Role.CRITICAL)), error)
        assertEquals(error, fieldEdge(focused = false, hasError = true, night = false))
        assertNotEquals(rest, focus)
    }

    @Test
    fun `the chat composer edge is 1 dp muted when focused and 1 dp composer outline at rest, error unchanged`() {
        for (night in listOf(false, true)) {
            val rest = fieldEdge(focused = false, hasError = false, night = night, composer = true)
            assertEquals(FieldEdge(1, KitColours.of(Role.COMPOSER_OUTLINE, night)), rest)
            val focus = fieldEdge(focused = true, hasError = false, night = night, composer = true)
            assertEquals(FieldEdge(1, KitColours.of(Role.MUTED, night)), focus)
            val error = fieldEdge(focused = true, hasError = true, night = night, composer = true)
            assertEquals(FieldEdge(2, KitColours.of(Role.CRITICAL, night)), error)
            assertEquals(error, fieldEdge(focused = false, hasError = true, night = night))
            // any other field keeps the design system's edges
            assertEquals(FieldEdge(1, KitColours.of(Role.OUTLINE, night)), fieldEdge(false, false, night))
            assertEquals(FieldEdge(2, KitColours.of(Role.ACCENT, night)), fieldEdge(true, false, night))
        }
        assertEquals(0xFF797876.toInt(), KitColours.of(Role.COMPOSER_OUTLINE, night = true))
        assertEquals(0xFF888888.toInt(), KitColours.of(Role.COMPOSER_OUTLINE, night = false))
    }

    @Test
    fun `AC-04 the label floats once the field is focused or filled`() {
        assertFalse(labelFloats(focused = false, value = ""))
        assertTrue(labelFloats(focused = true, value = ""))
        assertTrue(labelFloats(focused = false, value = "x"))
    }

    @Test
    fun `AC-04 a field is 56 dp, radius 12, side padding 16, its error text 4 dp below`() {
        assertEquals(56, KitGeometry.FIELD_MIN_DP)
        assertEquals(12, KitGeometry.FIELD_RADIUS_DP)
        assertEquals(16, KitGeometry.FIELD_SIDE_DP)
        assertEquals(4, KitGeometry.ERROR_GAP_DP)
    }

    @Test
    fun `AC-05 the action area pads 16 all round and the progress bar is 4 dp`() {
        assertEquals(16, KitGeometry.ACTION_AREA_PADDING_DP)
        assertEquals(4, KitGeometry.PROGRESS_DP)
    }

    @Test
    fun `AC-05 one button gives an action area of 80 dp and two of 136 dp`() {
        val pad = KitGeometry.ACTION_AREA_PADDING_DP
        assertEquals(80, pad + KitGeometry.BUTTON_DP + pad)
        assertEquals(136, pad + KitGeometry.BUTTON_DP + KitGeometry.BUTTON_GAP_DP + KitGeometry.BUTTON_DP + pad)
    }
}
