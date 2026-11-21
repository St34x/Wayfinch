// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The glyphs of the Home quick row come from the kit's one icon set (`KitGlyph`), not from rows copied by hand: the
 * Brightness sun, Silent mode and Screen position are `KitGlyph` drawables, the chevron of the one-column tile too,
 * the banners take their icon from the set, and no screen file of the app holds a pixel glyph of its own.
 */
class QuickRowGlyphsTest {
    private val ui = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui")

    private fun source(name: String) = File(ui, name).readText()

    @Test
    fun `the quick row draws the sun, Silent mode and Screen position from KitGlyph`() {
        val row = source("home/QuickRow.kt")
        assertTrue("KitGlyph.BRIGHTNESS.drawable(" in row, "the Brightness sun")
        assertTrue("KitGlyph.SILENT.drawable(" in row, "Silent mode")
        assertTrue("KitGlyph.POSITION.drawable(" in row, "Screen position")
    }

    @Test
    fun `the one-column tile draws its chevron from KitGlyph`() {
        assertTrue("KitGlyph.CHEVRON.drawable(" in source("home/QuickListTile.kt"))
    }

    @Test
    fun `the banner icon is the glyph of the kit, not a copy`() {
        val banners = source("pages/HomeBanners.kt")
        assertTrue("card.glyph.drawable(style)" in banners)
        assertFalse("enum class BannerGlyph" in banners)
    }

    @Test
    fun `PixelIcon and QuickIcons are gone and no screen file holds a pixel glyph of its own`() {
        assertFalse(File(ui, "home/PixelIcon.kt").exists())
        assertFalse(File(ui, "home/QuickIcons.kt").exists())
        val copies =
            ui
                .walkTopDown()
                .filter { it.extension == "kt" }
                .filter { file ->
                    val text = file.readText()
                    "PixelIcon" in text || "QuickIcons" in text || ROW.containsMatchIn(text)
                }.map { it.name }
                .toList()
        assertEquals(emptyList<String>(), copies)
    }

    private companion object {
        /** One 16-cell row of a pixel glyph as the design json writes it. */
        val ROW = Regex("\"[.#]{16}\"")
    }
}
