// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.412j, the join of the mirror card (T1.412) and the quick row (T1.413b) in the Home page, read from the source
 * (no Robolectric): the placeholder is gone, the card is fed by the derived state, the Silent flag and the brightness
 * level of the quick-row inputs, and the column order is card, quick row, tile grid.
 */
class HomeJoinTest {
    private val page =
        File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/HomePage.kt").readText()

    @Test
    fun `Home hosts the mirror card and no longer the placeholder`() {
        assertTrue("MirrorCard(context, style)" in page, "the mirror card")
        assertFalse("GlassesPreview(" in page, "no placeholder construction")
        assertFalse("import app.hudcompanion.shell.kit.GlassesPreview" in page, "no placeholder import")
    }

    @Test
    fun `the card is fed by the derived state, Silent and the brightness level`() {
        assertTrue("mirrorCard(facts, inputs.paused, screen.green)" in page, "Silent and the colour reach the model")
        assertTrue(
            "preview.show(card, screen, inputs.level, description)" in page,
            "the copy of the glasses screen (GS-4) and the level reach the card",
        )
        assertTrue("quickRow.render(inputs, facts.glasses)" in page, "the row reads the same inputs snapshot")
    }

    @Test
    fun `the column is card then quick row then tile grid`() {
        val order = listOf("addView(preview,", "addView(quickRow,", "HomeTileGrid.rows(").map { page.indexOf(it) }
        assertTrue(order.all { it > 0 }, "all three are added: $order")
        assertEquals(order.sorted(), order, "preview, quick row, tile grid (glasses tile, then the plugin tiles)")
    }

    @Test
    fun `the bell of the copy shows the mirror's unread count and Home asks the glasses for it when it opens`() {
        assertTrue("unread = mirror().unread" in page, "the bell reads the glasses' count from the mirror")
        assertFalse("unread = null" in page, "no fixed unknown count")
        val attached = page.substringAfter("override fun onViewAttachedToWindow(v: View) {").substringBefore("}")
        assertTrue("GlassesControls.port?.refreshSettings()" in attached, "one settings read when Home opens")
    }

    @Test
    fun `the card sets no top inset of its own and Home adds none to it`() {
        val card = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/home/MirrorCard.kt").readText()
        assertFalse("topMargin" in card || "setPadding" in card, "the 16 dp under the status bar are not the card's")
        val margin = Regex("""preview\.layoutParams[^\n]*topMargin""")
        assertFalse(margin.containsMatchIn(page), "nor a margin on the preview")
    }
}
