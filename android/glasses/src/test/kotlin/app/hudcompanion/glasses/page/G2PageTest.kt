// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneElement
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.Layouts.rect
import app.hudcompanion.glasses.page.Layouts.sixTexts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

/** `declare` and `relayout` on a recording driver: one frame per call, nothing before every check passed. */
class G2PageTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver)
    private val refusedLayouts =
        listOf(
            PageLayout(emptyList()),
            sixTexts.copy(texts = sixTexts.texts + TextBox("t6", rect(0, 0, 100, 40))),
            home.copy(images = home.images + ImageBox("w5", rect(476, 244, 100, 44))),
            home.copy(images = listOf(ImageBox("hh", rect(376, 0, 201, 100)))),
            home.copy(images = listOf(ImageBox("hh", rect(376, 0, 200, 101)))),
            home.copy(texts = listOf(TextBox("card", rect(0, 0, 577, 100)))),
            home.copy(texts = listOf(TextBox("card", rect(0, 0, 376, 39)))),
            home.copy(images = listOf(ImageBox("hh", rect(375, 0, 200, 100)))),
            home.copy(texts = home.texts + TextBox("card", rect(0, 0, 100, 40))),
        )

    private fun byId(elements: List<SceneElement>) = elements.associateBy { it.id }

    @Test
    fun `declare sends exactly one frame with every box, text as U+200B and images as the blank tile`() {
        assertEquals(PageOutcome.Sent, page.declare(home))
        val frame = driver.frames.single()
        assertFalse(frame.replay)
        assertEquals(emptyList<String>(), frame.removed)
        val elements = byId(frame.elements)
        assertEquals(listOf("dots", "card", "pop", "hh", "mm", "date", "batt"), frame.elements.map { it.id })
        for (box in home.texts) {
            val el = elements.getValue(box.id)
            assertEquals(listOf("text", "\u200B", null, "added"), listOf(el.type, el.text, el.data, el.change))
            assertEquals(box.rect, PageRect(el.x, el.y, el.w, el.h))
        }
        for (box in home.images) {
            val el = elements.getValue(box.id)
            assertEquals(listOf("image", null, BLANK_TILE_BASE64), listOf(el.type, el.text, el.data))
            assertEquals(box.rect, PageRect(el.x, el.y, el.w, el.h))
            assertEquals("added", el.change)
        }
        assertEquals(home, page.layout)
    }

    @Test
    fun `SAT-DT-89-02 an invalid layout is refused with zero driver calls, by declare and by relayout`() {
        for (layout in refusedLayouts) {
            assertTrue(page.declare(layout) is PageOutcome.Refused, "$layout")
        }
        assertEquals(0, driver.frames.size)
        assertNull(page.layout)
        assertEquals(PageOutcome.Sent, page.declare(home))
        for (layout in refusedLayouts) {
            assertTrue(page.relayout(layout) is PageOutcome.Refused, "$layout")
        }
        assertEquals(1, driver.frames.size)
        assertEquals(home, page.layout)
    }

    @Test
    fun `SAT-DT-89-01 a tile 1 px into a text box is refused at declare with zero driver calls`() {
        val acard = TextBox("acard", rect(0, 100, 376, 120))
        val planted = PageLayout(listOf(acard), listOf(ImageBox("hh", rect(375, 100, 200, 100))))
        assertEquals(PageOutcome.Refused(Refusal.IMAGE_OVER_TEXT), page.declare(planted))
        assertEquals(0, driver.frames.size)
    }

    @Test
    fun `declare builds the page once, a second declare is refused, relayout before declare is refused`() {
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), page.relayout(home))
        assertEquals(PageOutcome.Sent, page.declare(sixTexts))
        assertEquals(PageOutcome.Refused(Refusal.ALREADY_DECLARED), page.declare(home))
        assertEquals(1, driver.frames.size)
        assertEquals(sixTexts, page.layout)
    }

    @Test
    fun `relayout sends one frame - unchanged boxes skipped, moved boxes changed, dropped boxes removed`() {
        page.declare(home)
        val moved = home.texts.map { if (it.id == "pop") it.copy(rect = rect(0, 248, 376, 40)) else it }
        val next =
            PageLayout(
                texts = moved.filter { it.id != "dots" } + TextBox("menu", rect(0, 0, 376, 40)),
                images = home.images.filter { it.id != "batt" },
            )
        assertEquals(PageOutcome.Sent, page.relayout(next))
        val frame = driver.frames.last()
        assertEquals(2, driver.frames.size)
        val changes = frame.elements.associate { it.id to it.change }
        val wanted = mapOf("card" to "unchanged", "pop" to "changed", "menu" to "added", "hh" to "unchanged")
        assertEquals(wanted, changes.filterKeys { it in wanted })
        assertEquals(setOf("dots", "batt"), frame.removed.toSet())
        assertTrue(frame.epoch > driver.frames.first().epoch)
        assertEquals(next, page.layout)
    }

    @Test
    fun `relayout to the layout on the page sends nothing, a border change is a change`() {
        page.declare(home)
        assertEquals(PageOutcome.Unchanged, page.relayout(home.copy()))
        assertEquals(1, driver.frames.size)
        val framed = home.copy(texts = home.texts.map { if (it.id == "card") it.copy(borderWidth = 2) else it })
        assertEquals(PageOutcome.Refused(Refusal.IMAGE_OVER_TEXT), page.relayout(framed), "the frame reaches the tiles")
        val noTiles = PageLayout(home.texts)
        assertEquals(PageOutcome.Sent, page.relayout(noTiles))
        assertEquals(PageOutcome.Sent, page.relayout(noTiles.copy(texts = framed.texts)))
        assertEquals("changed", byId(driver.frames.last().elements).getValue("card").change)
        assertEquals("unchanged", byId(driver.frames.last().elements).getValue("pop").change)
    }

    @Test
    fun `an id that changes type is removed and painted in the same frame`() {
        page.declare(home)
        val swapped =
            PageLayout(
                texts = home.texts.filter { it.id != "pop" },
                images = home.images.filter { it.id != "batt" } + ImageBox("pop", rect(476, 200, 100, 44)),
            )
        assertEquals(PageOutcome.Sent, page.relayout(swapped))
        val frame = driver.frames.last()
        assertEquals(listOf("pop", "batt"), frame.removed)
        assertEquals("image", byId(frame.elements).getValue("pop").type)
    }

    @Test
    fun `nothing is sent while the driver's mic intent is on, so a rebuild never re-arms the mic`() {
        driver.mic = true
        assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.declare(home))
        driver.mic = false
        assertEquals(PageOutcome.Sent, page.declare(home))
        driver.mic = true
        assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.relayout(PageLayout(home.texts)))
        assertEquals(1, driver.frames.size)
        assertEquals(home, page.layout)
    }

    @Test
    fun `the page driver interface has no mic method`() {
        val names =
            PageDriver::class.java.declaredMethods
                .filterNot { it.isSynthetic } // the jvm-default bridge of closePage
                .map { it.name }
                .toSet()
        assertEquals(setOf("applySceneFrame", "micIntended", "closePage"), names)
    }

    @Test
    fun `the blank tile is a 1 x 1 black 24-bit BMP`() {
        val bmp = Base64.getDecoder().decode(BLANK_TILE_BASE64)

        fun int(at: Int) = (0 until 4).sumOf { (bmp[at + it].toInt() and 0xFF) shl (8 * it) }

        fun short(at: Int) = (bmp[at].toInt() and 0xFF) or ((bmp[at + 1].toInt() and 0xFF) shl 8)
        assertEquals("BM", String(bmp, 0, 2, Charsets.US_ASCII))
        assertEquals(listOf(bmp.size, 54, 40, 1, 1), listOf(int(2), int(10), int(14), int(18), int(22)))
        assertEquals(listOf(1, 24, 0), listOf(short(26), short(28), int(30)))
        assertTrue(bmp.drop(54).all { it == 0.toByte() })
        assertEquals(58, bmp.size)
    }
}
