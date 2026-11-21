// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a bottom sheet may be asked to show and how its parts are coloured, padded and styled (no view needed). */
class KitSheetTest {
    private val none: (Int) -> Unit = {}
    private val confirm = KitAction(KitButtonSpec("Forget", KitButtonStyle.DESTRUCTIVE)) {}
    private val cancel = KitAction(KitButtonSpec("Cancel", KitButtonStyle.TEXT)) {}

    @Test
    fun `a spec keeps its title, text, confirm and dismiss`() {
        val spec = KitSheetSpec("Forget these glasses?", "This deletes the key.", confirm, cancel)
        assertEquals("Forget these glasses?", spec.title)
        assertEquals("This deletes the key.", spec.body)
        assertEquals(confirm, spec.confirm)
        assertEquals(cancel, spec.dismiss)
        assertNull(spec.choices)
        assertNull(spec.content)
    }

    @Test
    fun `a one-button sheet needs no dismiss and no text`() {
        val spec = KitSheetSpec(title = "Reminder", confirm = confirm)
        assertNull(spec.dismiss)
        assertNull(spec.body)
    }

    @Test
    fun `a sheet with nothing to confirm, choose or show is refused`() {
        assertThrows(IllegalArgumentException::class.java) { KitSheetSpec(title = "t", body = "b") }
    }

    @Test
    fun `a dismiss without a confirm beside it is refused`() {
        val choices = KitSheetChoices(listOf("a"), null, none)
        assertThrows(IllegalArgumentException::class.java) {
            KitSheetSpec(title = "t", dismiss = cancel, choices = choices)
        }
    }

    @Test
    fun `a spec of choices keeps its labels and the chosen row`() {
        val choices = KitSheetChoices(listOf("3 s", "5 s", "10 s"), 1, none)
        assertEquals(listOf<CharSequence>("3 s", "5 s", "10 s"), choices.labels)
        assertEquals(1, choices.selected)
        assertEquals(choices, KitSheetSpec(title = "Display time", choices = choices).choices)
    }

    @Test
    fun `no chosen row is allowed`() {
        assertNull(KitSheetChoices(listOf("a"), null, none).selected)
    }

    @Test
    fun `a chosen row outside the list is refused`() {
        assertThrows(IllegalArgumentException::class.java) { KitSheetChoices(listOf("a", "b"), 2, none) }
        assertThrows(IllegalArgumentException::class.java) { KitSheetChoices(listOf("a", "b"), -1, none) }
    }

    @Test
    fun `a list with no choice is refused`() {
        assertThrows(IllegalArgumentException::class.java) { KitSheetChoices(emptyList(), null, none) }
    }

    @Test
    fun `a sheet on a safe surface sets the flag on both of its actions`() {
        assertTrue(sheetAction(confirm, confirm = true, safe = true).spec.onSafeSurface)
        assertTrue(sheetAction(cancel, confirm = false, safe = true).spec.onSafeSurface)
        assertFalse(sheetAction(confirm, confirm = true, safe = false).spec.onSafeSurface)
    }

    @Test
    fun `a sheet action keeps its label and what it does`() {
        var taps = 0
        val counting = KitAction(KitButtonSpec("Continue")) { taps += 1 }
        val made = sheetAction(counting, confirm = true, safe = false)
        assertEquals("Continue", made.spec.label)
        made.onClick()
        assertEquals(1, taps)
    }

    @Test
    fun `a sheet on a safe surface is drawn from the reserved palette whatever the theme says`() {
        listOf(false, true).forEach { night ->
            val themeA = sheetLook(safe = true, night = night, surface = 0x11223344, text = 0x55667788)
            val themeB = sheetLook(safe = true, night = night, surface = 0x01010101, text = 0x02020202)
            assertEquals(themeA, themeB)
            assertEquals(SafeColours.surface(night), themeA.surface)
            assertEquals(SafeColours.onSurface(night), themeA.text)
        }
    }

    @Test
    fun `a sheet that is not safe keeps the surface and the text of its theme`() {
        val look = sheetLook(safe = false, night = false, surface = 0x11223344, text = 0x55667788)
        assertEquals(0x11223344, look.surface)
        assertEquals(0x55667788, look.text)
    }

    @Test
    fun `the safe palette differs between light and dark but is one set per mode`() {
        assertNotEquals(SafeColours.surface(false), SafeColours.surface(true))
        assertEquals(0xFFFFFFFF.toInt(), SafeColours.surface(night = false))
        assertEquals(0xFF1A1A1A.toInt(), SafeColours.onSurface(night = false))
        assertEquals(0xFF757575.toInt(), SafeColours.outline(night = false))
        assertEquals(0xFF141416.toInt(), SafeColours.surface(night = true))
        assertEquals(0xFFF2F2F2.toInt(), SafeColours.onSurface(night = true))
        assertEquals(0xFF9A9AA0.toInt(), SafeColours.outline(night = true))
    }

    @Test
    fun `a button on a safe surface takes the safe label and edge in every style and no fill`() {
        listOf(false, true).forEach { night ->
            KitButtonStyle.entries.forEach { style ->
                val look = buttonLook(style, night, onSafeSurface = true)
                assertNull(look.fill, "$style fill")
                assertEquals(SafeColours.onSurface(night), look.content, "$style label")
                assertEquals(SafeColours.outline(night), look.outline, "$style edge")
                assertEquals(SafeColours.surface(night), look.pressedFill, "$style pressed")
            }
        }
    }

    @Test
    fun `a button off the safe surface keeps every look it had`() {
        KitButtonStyle.entries.forEach { style ->
            assertEquals(buttonLook(style, night = false), buttonLook(style, night = false, onSafeSurface = false))
        }
    }

    @Test
    fun `the bottom padding is the content padding under buttons, none under rows, plus the navigation bar`() {
        assertEquals(24, sheetBottomPaddingPx(24, hasActions = true, navigationBarPx = 0))
        assertEquals(24 + 48, sheetBottomPaddingPx(24, hasActions = true, navigationBarPx = 48))
        assertEquals(0, sheetBottomPaddingPx(24, hasActions = false, navigationBarPx = 0))
        assertEquals(48, sheetBottomPaddingPx(24, hasActions = false, navigationBarPx = 48))
    }
}
