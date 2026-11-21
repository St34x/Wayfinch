// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.Layouts.rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.417 AC-1 to AC-3 on `G2Page` over a recording driver: the picture follows the frames the driver was handed. */
class G2PagePictureTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver)

    private fun tile(
        id: String,
        on: Int = 3,
    ): PageImage {
        val box = home.images.first { it.id == id }.rect
        return PageImage(box.width, box.height, BooleanArray(box.width * box.height) { it % on == 0 })
    }

    @Test
    fun `T1_417-AC-1 the picture is null before a declare, then holds the layout, text and tile written`() {
        assertNull(page.picture.value)
        page.declare(home)
        val declared = checkNotNull(page.picture.value)
        assertEquals(home, declared.layout)
        assertEquals(emptyMap<String, String>(), declared.texts)
        assertEquals(emptyMap<String, PageImage>(), declared.images)
        val image = tile("hh")
        page.setText("card", "milk")
        page.setImage("hh", image)
        val picture = checkNotNull(page.picture.value)
        assertEquals(home, picture.layout)
        assertEquals(mapOf("card" to "milk"), picture.texts)
        assertEquals(setOf("hh"), picture.images.keys)
        val kept = picture.images.getValue("hh")
        assertEquals(listOf(200, 100), listOf(kept.width, kept.height))
        assertTrue((0 until 100).all { y -> (0 until 200).all { x -> kept.isLit(x, y) == image.isLit(x, y) } })
    }

    @Test
    fun `T1_417-AC-1 a refused call leaves the picture unchanged, the same object`() {
        page.declare(home)
        page.setText("card", "milk")
        val before = page.picture.value
        val frames = driver.frames.size
        val refused =
            listOf(
                page.setText("nope", "x"),
                page.setText("card", "x".repeat(LayoutCheck.MAX_TEXT_CHARS + 1)),
                page.setImage("hh", PageImage(2, 2, BooleanArray(4))),
                page.setImage("nope", tile("hh")),
                page.setImage("hh", PageImage(200, 100, BooleanArray(3))),
                page.declare(home),
                page.relayout(PageLayout(emptyList())),
            )
        assertTrue(refused.all { it is PageOutcome.Refused }, "$refused")
        driver.mic = true
        assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.relayout(PageLayout(home.texts)))
        assertSame(before, page.picture.value)
        assertEquals(frames, driver.frames.size)
    }

    @Test
    fun `T1_417-AC-1 a call before any declare leaves the picture null`() {
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), page.setText("card", "x"))
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), page.setImage("hh", tile("hh")))
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), page.relayout(home))
        assertNull(page.picture.value)
    }

    @Test
    fun `T1_417-AC-2 the picture changes only after a call that handed the driver a frame`() {
        page.declare(home)
        page.setText("card", "milk")
        page.setImage("hh", tile("hh"))
        val before = page.picture.value
        assertEquals(PageOutcome.Unchanged, page.setText("card", "milk"))
        assertEquals(PageOutcome.Unchanged, page.setImage("hh", tile("hh")))
        assertEquals(PageOutcome.Unchanged, page.relayout(home.copy()))
        assertSame(before, page.picture.value)
        assertEquals(3, driver.frames.size)
    }

    @Test
    fun `T1_417-AC-2 an empty text is the U+200B the page wrote, and a rewrite shows the new text`() {
        page.declare(home)
        page.setText("card", "milk")
        page.setText("card", "")
        assertEquals(mapOf("card" to "\u200B"), page.picture.value?.texts)
        page.setText("card", "eggs")
        assertEquals(mapOf("card" to "eggs"), page.picture.value?.texts)
    }

    @Test
    fun `T1_417-AC-2 a relayout keeps the content of kept boxes and drops the content of dropped ones`() {
        page.declare(home)
        page.setText("card", "milk")
        page.setText("pop", "popup")
        page.setImage("hh", tile("hh"))
        page.setImage("mm", tile("mm"))
        val next =
            PageLayout(
                texts = home.texts.filter { it.id != "pop" } + TextBox("menu", rect(0, 248, 376, 40)),
                images = home.images.filter { it.id != "mm" },
            )
        assertEquals(PageOutcome.Sent, page.relayout(next))
        val picture = checkNotNull(page.picture.value)
        assertEquals(next, picture.layout)
        assertEquals(mapOf("card" to "milk"), picture.texts)
        assertEquals(setOf("hh"), picture.images.keys)
    }

    @Test
    fun `a relayout that resizes a tile drops that tile's picture, as the page does`() {
        val three = home.copy(images = home.images.take(3))
        page.declare(three)
        page.setImage("date", tile("date"))
        val narrow = three.images.map { if (it.id == "date") it.copy(rect = rect(376, 200, 90, 44)) else it }
        val smaller = three.copy(images = narrow)
        assertEquals(PageOutcome.Sent, page.relayout(smaller))
        assertEquals(emptyMap<String, PageImage>(), page.picture.value?.images)
    }

    @Test
    fun `the picture does not follow a later change of the caller's layout lists or pixel array`() {
        val texts = home.texts.toMutableList()
        page.declare(PageLayout(texts, home.images))
        texts.clear()
        val lit = BooleanArray(100 * 44)
        page.setImage("batt", PageImage(100, 44, lit))
        lit[0] = true
        val picture = checkNotNull(page.picture.value)
        assertEquals(home, picture.layout)
        assertTrue(!picture.images.getValue("batt").isLit(0, 0), "the caller's later write reached the picture")
    }

    @Test
    fun `T1_417-AC-3 reset sets the picture to null, and the next declare starts from a blank picture`() {
        page.declare(home)
        page.setText("card", "milk")
        page.reset()
        assertNull(page.picture.value)
        page.declare(home)
        assertEquals(emptyMap<String, String>(), page.picture.value?.texts)
    }
}
