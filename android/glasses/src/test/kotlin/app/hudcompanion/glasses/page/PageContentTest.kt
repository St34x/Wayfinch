// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneElement
import app.hudcompanion.g2driver.sgcs.SceneFrame
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.Layouts.rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.random.Random

/** `setText` and `setImage` on a recording driver: one in-place element per call, refusals before any driver call. */
class PageContentTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver).also { it.declare(home) }
    private val declared = driver.frames.size

    private val sent get() = driver.frames.drop(declared)

    private fun picture(
        width: Int,
        height: Int,
        lit: (Int, Int) -> Boolean = { x, y -> (x + y) % 3 == 0 },
    ): PageImage = PageImage(width, height, BooleanArray(width * height) { lit(it % width, it / width) })

    private fun element(frame: SceneFrame): SceneElement = frame.elements.single()

    private fun refused(reason: Refusal) = PageOutcome.Refused(reason)

    @Test
    fun `setText sends one in-place element on the declared rect and nothing else`() {
        assertEquals(PageOutcome.Sent, page.setText("card", "Hello"))
        val frame = sent.single()
        assertFalse(frame.replay)
        assertEquals(emptyList<String>(), frame.removed)
        val el = element(frame)
        val card = home.texts.single { it.id == "card" }
        assertEquals(listOf("card", "text", "Hello", null), listOf(el.id, el.type, el.text, el.data))
        assertEquals("changed", el.change)
        assertEquals(card.rect, PageRect(el.x, el.y, el.w, el.h))
        assertEquals(listOf(card.borderWidth, card.borderRadius), listOf(el.border, el.radius))
        assertEquals(home, page.layout)
    }

    @Test
    fun `the same text again, and an empty text on a blank box, send nothing`() {
        assertEquals(PageOutcome.Unchanged, page.setText("card", ""))
        assertEquals(PageOutcome.Sent, page.setText("card", "A"))
        assertEquals(PageOutcome.Unchanged, page.setText("card", "A"))
        assertEquals(PageOutcome.Sent, page.setText("card", ""))
        assertEquals("\u200B", element(sent.last()).text)
        assertEquals(2, sent.size)
    }

    @Test
    fun `SAT-DT-90-01 an id that is not a box of the declaration is refused with zero driver calls`() {
        for (id in listOf("5", "nope", "CARD", "", "card ", "hh")) {
            assertEquals(refused(Refusal.UNKNOWN_ID), page.setText(id, "x"), id)
        }
        for (id in listOf("5", "nope", "card", "dots", "")) {
            assertEquals(refused(Refusal.UNKNOWN_ID), page.setImage(id, picture(200, 100)), id)
        }
        assertEquals(0, sent.size)
    }

    @Test
    fun `SAT-DT-90-01 an id of the declaration before a relayout is refused after it`() {
        val smaller =
            home.copy(
                texts = home.texts.filter { it.id != "pop" },
                images = home.images.filter { it.id != "mm" },
            )
        assertEquals(PageOutcome.Sent, page.relayout(smaller))
        val frames = driver.frames.size
        assertEquals(refused(Refusal.UNKNOWN_ID), page.setText("pop", "x"))
        assertEquals(refused(Refusal.UNKNOWN_ID), page.setImage("mm", picture(200, 100)))
        assertEquals(frames, driver.frames.size)
    }

    @Test
    fun `before a declare every content call is refused`() {
        val fresh = G2Page(driver)
        val before = driver.frames.size
        assertEquals(refused(Refusal.NOT_DECLARED), fresh.setText("card", "x"))
        assertEquals(refused(Refusal.NOT_DECLARED), fresh.setImage("hh", picture(200, 100)))
        assertEquals(before, driver.frames.size)
    }

    @Test
    fun `SAT-DT-90-02 a picture of another size than the declared rect is refused with zero driver calls`() {
        val planted = listOf(200 to 61, 200 to 99, 199 to 100, 201 to 100, 100 to 200, 1 to 1)
        for ((w, h) in planted) {
            assertEquals(refused(Refusal.WRONG_SIZE), page.setImage("hh", picture(w, h)), "${w}x$h")
        }
        assertEquals(0, sent.size)
    }

    @Test
    fun `a picture whose pixel array does not match its size is refused, so is a text over the limit`() {
        assertEquals(refused(Refusal.BAD_IMAGE), page.setImage("hh", PageImage(200, 100, BooleanArray(100))))
        assertEquals(refused(Refusal.BAD_IMAGE), page.setImage("hh", PageImage(200, 100, BooleanArray(20_001))))
        val max = "x".repeat(LayoutCheck.MAX_TEXT_CHARS)
        assertEquals(PageOutcome.Sent, page.setText("card", max))
        assertEquals(refused(Refusal.TEXT_TOO_LONG), page.setText("card", max + "x"))
        assertEquals(1, sent.size)
    }

    @Test
    fun `setImage sends one in-place image element with a 24-bit BMP of the picture, lit pixels white`() {
        val image = picture(200, 100) { x, y -> x == 3 && y == 1 }
        assertEquals(PageOutcome.Sent, page.setImage("hh", image))
        val el = element(sent.single())
        assertEquals(listOf("hh", "image", null, "changed"), listOf(el.id, el.type, el.text, el.change))
        assertEquals(listOf(376, 0, 200, 100), listOf(el.x, el.y, el.w, el.h))
        val bmp = ByteBuffer.wrap(Base64.getDecoder().decode(el.data)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf('B'.code, 'M'.code), listOf(bmp.get(0).toInt(), bmp.get(1).toInt()))
        assertEquals(listOf(200, 100), listOf(bmp.getInt(18), bmp.getInt(22)))
        assertEquals(listOf(1, 24, 0), listOf(bmp.getShort(26).toInt(), bmp.getShort(28).toInt(), bmp.getInt(30)))
        assertEquals(bmp.limit(), bmp.getInt(2))
        val rowBytes = 200 * 3 // already a multiple of 4
        val at = { x: Int, y: Int -> bmp.getInt(bmp.getInt(10) + (99 - y) * rowBytes + x * 3) and 0xFFFFFF }
        assertEquals(0xFFFFFF, at(3, 1))
        assertEquals(0, at(2, 1))
        assertEquals(0, at(3, 2))
        assertEquals(PageOutcome.Unchanged, page.setImage("hh", image))
        assertEquals(1, sent.size)
    }

    @Test
    fun `1000 random updates give one in-place element each, never a removal, a second element or a replay`() {
        val random = Random(90)
        val texts = home.texts.map { it.id }
        repeat(1000) { n ->
            if (random.nextBoolean()) {
                page.setText(texts.random(random), "t${random.nextInt(50)}-$n")
            } else {
                val tile = home.images.random(random)
                page.setImage(tile.id, picture(tile.rect.width, tile.rect.height) { x, y -> (x * y + n) % 7 == 0 })
            }
        }
        assertTrue(sent.size > 800, "the updates were swallowed: ${sent.size}")
        for (frame in sent) {
            assertEquals(emptyList<String>(), frame.removed)
            assertFalse(frame.replay)
            val el = element(frame)
            assertEquals("changed", el.change)
            val box = home.texts.firstOrNull { it.id == el.id }?.rect ?: home.images.single { it.id == el.id }.rect
            assertEquals(box, PageRect(el.x, el.y, el.w, el.h))
        }
        assertEquals(home, page.layout)
    }

    @Test
    fun `content updates are sent with the mic intent on, a relayout then is still refused`() {
        driver.mic = true
        assertEquals(PageOutcome.Sent, page.setText("pop", "Listening"))
        assertEquals(PageOutcome.Sent, page.setImage("mm", picture(200, 100)))
        assertEquals(refused(Refusal.MIC_ON), page.relayout(home.copy(texts = home.texts.dropLast(1))))
        assertEquals(2, sent.size)
    }

    @Test
    fun `a moved text box keeps its text, a kept tile its image, through a relayout`() {
        page.setText("card", "Kept")
        page.setImage("hh", picture(200, 100))
        val moved = home.texts.map { if (it.id == "card") it.copy(rect = rect(0, 44, 376, 196)) else it }
        val before = driver.frames.size
        assertEquals(PageOutcome.Sent, page.relayout(home.copy(texts = moved)))
        val els = driver.frames[before].elements.associateBy { it.id }
        assertEquals(listOf("changed", "Kept"), listOf(els.getValue("card").change, els.getValue("card").text))
        assertEquals("unchanged", els.getValue("hh").change)
    }

    @Test
    fun `a drop-only relayout re-sends the content of the kept boxes so the page comes back`() {
        page.setText("card", "Kept")
        page.setText("dots", "..")
        val before = driver.frames.size
        assertEquals(PageOutcome.Sent, page.relayout(home.copy(texts = home.texts.filter { it.id != "pop" })))
        val els = driver.frames[before].elements.associateBy { it.id }
        assertEquals(listOf("changed", "Kept"), listOf(els.getValue("card").change, els.getValue("card").text))
        assertEquals(listOf("changed", ".."), listOf(els.getValue("dots").change, els.getValue("dots").text))
        assertEquals(listOf("pop"), driver.frames[before].removed)
        assertTrue(els.values.none { it.type == "image" && it.change != "unchanged" }, "tiles uploaded for nothing")
    }

    @Test
    fun `a drop-only relayout of a page of tiles re-sends the kept tiles`() {
        val tilePage = G2Page(driver).also { it.declare(PageLayout(emptyList(), home.images)) }
        tilePage.setImage("date", picture(100, 44))
        val before = driver.frames.size
        val kept = PageLayout(emptyList(), home.images.filter { it.id != "batt" })
        assertEquals(PageOutcome.Sent, tilePage.relayout(kept))
        val els = driver.frames[before].elements.associateBy { it.id }
        assertEquals(setOf("hh", "mm", "date"), els.keys)
        assertTrue(els.values.all { it.change == "changed" })
        assertTrue(els.getValue("date").data != BLANK_TILE_BASE64, "the stored tile was not re-sent")
        assertEquals(BLANK_TILE_BASE64, els.getValue("hh").data)
    }

    @Test
    fun `content of a dropped box is gone when the id comes back`() {
        page.setText("pop", "Gone")
        page.setImage("date", picture(100, 44))
        val dropped =
            home.copy(
                texts = home.texts.filter { it.id != "pop" },
                images = home.images.filter { it.id != "date" },
            )
        assertEquals(PageOutcome.Sent, page.relayout(dropped))
        val before = driver.frames.size
        assertEquals(PageOutcome.Sent, page.relayout(home))
        val els = driver.frames[before].elements.associateBy { it.id }
        assertEquals(listOf("added", "\u200B"), listOf(els.getValue("pop").change, els.getValue("pop").text))
        assertEquals(BLANK_TILE_BASE64, els.getValue("date").data)
    }

    @Test
    fun `a tile that changes size does not keep its picture`() {
        val two = PageLayout(emptyList(), home.images.filter { it.id in setOf("date", "batt") })
        val tilePage = G2Page(driver).also { it.declare(two) }
        tilePage.setImage("batt", picture(100, 44))
        val low = ImageBox("batt", rect(476, 200, 100, 40))
        val before = driver.frames.size
        assertEquals(PageOutcome.Sent, tilePage.relayout(PageLayout(emptyList(), listOf(two.images[0], low))))
        assertEquals(
            BLANK_TILE_BASE64,
            driver.frames[before]
                .elements
                .single { it.id == "batt" }
                .data,
        )
    }

    @Test
    fun `rebuildPending is set by a sent declare or relayout, cleared by pageSettled and reset, not by content`() {
        assertTrue(page.rebuildPending)
        page.pageSettled()
        assertFalse(page.rebuildPending)
        page.setText("card", "x")
        page.setImage("hh", picture(200, 100))
        assertFalse(page.rebuildPending)
        assertEquals(PageOutcome.Unchanged, page.relayout(home))
        val bad = home.copy(texts = listOf(TextBox("Bad", rect(0, 0, 100, 40))))
        assertEquals(refused(Refusal.BAD_ID), page.relayout(bad))
        assertFalse(page.rebuildPending)
        assertEquals(PageOutcome.Sent, page.relayout(home.copy(texts = home.texts.dropLast(1))))
        assertTrue(page.rebuildPending)
        page.reset()
        assertFalse(page.rebuildPending)
    }

    @Test
    fun `reset forgets the layout and the content, a new declare then builds the page again`() {
        page.setText("card", "Old")
        page.reset()
        assertEquals(null, page.layout)
        assertEquals(refused(Refusal.NOT_DECLARED), page.setText("card", "x"))
        assertEquals(refused(Refusal.NOT_DECLARED), page.relayout(home))
        val before = driver.frames.size
        assertEquals(PageOutcome.Sent, page.declare(home))
        val el = driver.frames[before].elements.single { it.id == "card" }
        assertEquals(listOf("added", "\u200B"), listOf(el.change, el.text))
        assertEquals(PageOutcome.Sent, page.setText("card", "Old"))
    }
}
