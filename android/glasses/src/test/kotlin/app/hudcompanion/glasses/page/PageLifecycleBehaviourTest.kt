// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneElement
import app.hudcompanion.g2driver.sgcs.SceneFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Declare/relayout order rules and what each call hands the driver, seen from the outside. */
class PageLifecycleBehaviourTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver)

    private val base =
        PageLayout(
            texts = listOf(TextBox("a", PageRect(0, 0, 300, 100)), TextBox("b", PageRect(0, 100, 300, 100))),
            images = listOf(ImageBox("pic", PageRect(300, 0, 200, 100))),
        )

    private fun SceneFrame.byId(id: String): SceneElement = elements.single { it.id == id }

    @Test
    fun `a second declare is refused and sends nothing, whatever the layout`() {
        assertEquals(PageOutcome.Sent, page.declare(base))
        val other = base.copy(texts = listOf(TextBox("z", PageRect(0, 0, 100, 100))))
        assertEquals(PageOutcome.Refused(Refusal.ALREADY_DECLARED), page.declare(other))
        assertEquals(PageOutcome.Refused(Refusal.ALREADY_DECLARED), page.declare(base))
        assertEquals(1, driver.frames.size)
        assertEquals(base, page.layout)
    }

    @Test
    fun `a refused declare does not use up the declaration`() {
        val bad = PageLayout(listOf(TextBox("A", PageRect(0, 0, 100, 100))))
        assertEquals(PageOutcome.Refused(Refusal.BAD_ID), page.declare(bad))
        assertNull(page.layout)
        assertEquals(0, driver.frames.size)
        assertEquals(PageOutcome.Sent, page.declare(base))
        assertEquals(1, driver.frames.size)
    }

    @Test
    fun `relayout before declare sends nothing, even with a valid or an invalid layout`() {
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), page.relayout(base))
        assertTrue(page.relayout(PageLayout(emptyList())) is PageOutcome.Refused)
        assertEquals(0, driver.frames.size)
        assertNull(page.layout)
        assertEquals(PageOutcome.Sent, page.declare(base))
    }

    @Test
    fun `relayout with an equal layout sends nothing`() {
        page.declare(base)
        val copy = PageLayout(base.texts.map { it.copy() }, base.images.map { it.copy() })
        assertEquals(PageOutcome.Unchanged, page.relayout(copy))
        assertEquals(PageOutcome.Unchanged, page.relayout(base))
        assertEquals(1, driver.frames.size)
    }

    @Test
    fun `relayout marks added, changed and unchanged boxes and removes dropped or retyped ids`() {
        page.declare(base)
        val next =
            PageLayout(
                texts =
                    listOf(
                        TextBox("a", PageRect(0, 0, 300, 100)), // same
                        TextBox("b", PageRect(0, 100, 300, 120)), // taller
                        TextBox("c", PageRect(0, 220, 300, 68)), // new
                        TextBox("pic", PageRect(300, 100, 200, 100)), // was an image
                    ),
            )
        assertEquals(PageOutcome.Sent, page.relayout(next))
        assertEquals(2, driver.frames.size)
        val frame = driver.frames.last()
        assertEquals("unchanged", frame.byId("a").change)
        assertEquals("changed", frame.byId("b").change)
        assertEquals("added", frame.byId("c").change)
        assertEquals(listOf("pic"), frame.removed)
        assertEquals("text", frame.byId("pic").type)
        assertEquals(next, page.layout)
        val dropped = PageLayout(listOf(TextBox("a", PageRect(0, 0, 300, 100))))
        assertEquals(PageOutcome.Sent, page.relayout(dropped))
        assertEquals(
            setOf("b", "c", "pic"),
            driver.frames
                .last()
                .removed
                .toSet(),
        )
    }

    @Test
    fun `an invalid relayout leaves the page and its layout as they were`() {
        page.declare(base)
        val onto = base.copy(images = listOf(ImageBox("pic", PageRect(299, 0, 200, 100))))
        assertEquals(PageOutcome.Refused(Refusal.IMAGE_OVER_TEXT), page.relayout(onto))
        assertEquals(1, driver.frames.size)
        assertEquals(base, page.layout)
        // the old layout is still the baseline: going back to it is no change
        assertEquals(PageOutcome.Unchanged, page.relayout(base))
        val moved = base.copy(images = listOf(ImageBox("pic", PageRect(300, 100, 200, 100))))
        assertEquals(PageOutcome.Sent, page.relayout(moved))
        assertEquals(2, driver.frames.size)
    }

    @Test
    fun `every sent frame has a rising epoch and blank content for what it paints`() {
        page.declare(base)
        page.relayout(
            base.copy(texts = listOf(TextBox("a", PageRect(0, 0, 300, 100)), TextBox("b", PageRect(0, 100, 300, 140)))),
        )
        page.relayout(base)
        assertEquals(3, driver.frames.size)
        val epochs = driver.frames.map { it.epoch }
        assertEquals(epochs.sorted().distinct(), epochs)
        val first = driver.frames.first()
        assertTrue(first.elements.filter { it.type == "text" }.all { it.text == "\u200B" })
        assertTrue(first.elements.filter { it.type == "image" }.all { !it.data.isNullOrEmpty() })
        assertTrue(first.elements.all { it.change == "added" })
        assertEquals(emptyList<String>(), first.removed)
        assertTrue(first.replay.not())
    }
}
