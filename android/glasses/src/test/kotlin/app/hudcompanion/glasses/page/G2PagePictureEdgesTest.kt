// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.Layouts.rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

/** The picture of `G2Page` at its edges: shared pixel arrays, a moved box, a dark tile, an empty layout. */
class G2PagePictureEdgesTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver)

    private val pair =
        PageLayout(
            texts = listOf(TextBox("t", rect(0, 0, 100, 40))),
            images = listOf(ImageBox("a", rect(200, 0, 20, 10)), ImageBox("b", rect(300, 0, 20, 10))),
        )

    private fun picture(): GlassesPicture = checkNotNull(page.picture.value)

    @Test
    fun `one pixel array handed to two tiles and changed later reaches neither stored tile`() {
        page.declare(pair)
        val shared = BooleanArray(200)
        page.setImage("a", PageImage(20, 10, shared))
        page.setImage("b", PageImage(20, 10, shared))
        shared[0] = true
        val before = picture()
        assertFalse(before.images.getValue("a").isLit(0, 0))
        assertFalse(before.images.getValue("b").isLit(0, 0))
        assertEquals(PageOutcome.Sent, page.setImage("a", PageImage(20, 10, shared)))
        assertTrue(picture().images.getValue("a").isLit(0, 0))
        assertFalse(picture().images.getValue("b").isLit(0, 0), "the second tile shares the first one's pixels")
        assertFalse(before.images.getValue("a").isLit(0, 0), "an earlier picture changed under its reader")
    }

    @Test
    fun `an earlier picture keeps its texts and its tile map after later writes`() {
        page.declare(pair)
        page.setText("t", "one")
        val first = picture()
        page.setText("t", "two")
        page.setImage("a", PageImage(20, 10, BooleanArray(200)))
        assertEquals(mapOf("t" to "one"), first.texts)
        assertEquals(emptyMap<String, PageImage>(), first.images)
    }

    @Test
    fun `a relayout that only moves boxes keeps their text and tile`() {
        page.declare(pair)
        page.setText("t", "kept")
        page.setImage("a", PageImage(20, 10, BooleanArray(200) { it == 0 }))
        val moved =
            PageLayout(
                texts = listOf(TextBox("t", rect(0, 60, 100, 40))),
                images = listOf(ImageBox("a", rect(200, 60, 20, 10)), ImageBox("b", rect(300, 60, 20, 10))),
            )
        assertEquals(PageOutcome.Sent, page.relayout(moved))
        assertEquals(moved, picture().layout)
        assertEquals(mapOf("t" to "kept"), picture().texts)
        assertTrue(picture().images.getValue("a").isLit(0, 0))
        assertEquals(setOf("a"), picture().images.keys)
    }

    @Test
    fun `a tile that is all dark is a written tile, not an absent one`() {
        page.declare(pair)
        assertEquals(PageOutcome.Sent, page.setImage("a", PageImage(20, 10, BooleanArray(200))))
        assertEquals(setOf("a"), picture().images.keys)
        assertFalse((0 until 10).any { y -> (0 until 20).any { x -> picture().images.getValue("a").isLit(x, y) } })
    }

    @Test
    fun `an empty layout is refused, the picture stays null and stays what it was`() {
        assertEquals(PageOutcome.Refused(Refusal.EMPTY), page.declare(PageLayout(emptyList())))
        assertNull(page.picture.value)
        page.declare(pair)
        val before = picture()
        assertEquals(PageOutcome.Refused(Refusal.EMPTY), page.relayout(PageLayout(emptyList())))
        assertTrue(before === picture())
    }

    @Test
    fun `an empty text on a box never written is Unchanged and adds no text to the picture`() {
        page.declare(pair)
        assertEquals(PageOutcome.Unchanged, page.setText("t", ""))
        assertEquals(emptyMap<String, String>(), picture().texts)
    }

    @Test
    @Disabled("known gap: the page forgets the dropped boxes' content before the driver took the relayout frame")
    fun `a relayout whose frame the driver rejects leaves the content of the page that is still shown`() {
        page.declare(home)
        page.setText("card", "milk")
        page.setText("pop", "popup")
        driver.onFrame = { error("link lost mid-write") }
        val next = PageLayout(home.texts.filter { it.id != "pop" }, home.images)
        assertThrows(IllegalStateException::class.java) { page.relayout(next) }
        driver.onFrame = {}
        page.setText("card", "eggs")
        assertEquals(home, picture().layout)
        assertEquals(mapOf("card" to "eggs", "pop" to "popup"), picture().texts)
    }
}
