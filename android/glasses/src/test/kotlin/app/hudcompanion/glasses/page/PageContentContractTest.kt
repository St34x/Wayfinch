// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame
import app.hudcompanion.glasses.page.Layouts.rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * The content contract of the page, written from the task text: an update for an id that is not in the current
 * declaration is refused with zero driver calls, a picture of another size than the declared rect is refused with
 * zero driver calls, 1 000 random updates never rebuild, and the mic hook (`rebuildPending` / `pageSettled`) fails
 * closed.
 */
class PageContentContractTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver)

    private val tile = ImageBox("tile", rect(376, 0, 200, 60))
    private val note = TextBox("note", rect(0, 0, 370, 60), borderWidth = 2, borderRadius = 8)
    private val body = TextBox("body", rect(0, 100, 376, 100))
    private val layout = PageLayout(listOf(note, body), listOf(tile))
    private val withoutBody = PageLayout(listOf(note), listOf(tile))

    private fun declared(): G2Page {
        assertEquals(PageOutcome.Sent, page.declare(layout))
        return page
    }

    private fun picture(
        width: Int,
        height: Int,
    ) = PageImage(width, height, BooleanArray(width * height) { it % 3 == 0 })

    private fun refused(reason: Refusal) = PageOutcome.Refused(reason)

    private fun framesDuring(block: () -> Unit): List<SceneFrame> {
        val before = driver.frames.size
        block()
        return driver.frames.drop(before)
    }

    private fun assertNoFrames(block: () -> Unit) = assertEquals(emptyList<SceneFrame>(), framesDuring(block))

    @Test
    fun `an update for an undeclared id is refused and the driver is never called`() {
        declared()
        val unknown = listOf("5", "five", "tile2", "NOTE", " note", "note ", "", "note\u0000", "tile\n", "n".repeat(9))
        assertNoFrames {
            for (id in unknown) {
                assertEquals(refused(Refusal.UNKNOWN_ID), page.setText(id, "x"), "setText $id")
                assertEquals(refused(Refusal.UNKNOWN_ID), page.setImage(id, picture(200, 60)), "setImage $id")
            }
        }
    }

    @Test
    fun `an update for an id of the other box type is refused and the driver is never called`() {
        declared()
        assertNoFrames {
            assertEquals(refused(Refusal.UNKNOWN_ID), page.setText("tile", "x"))
            assertEquals(refused(Refusal.UNKNOWN_ID), page.setImage("note", picture(370, 60)))
        }
    }

    @Test
    fun `a text id of the previous declaration is refused after a relayout dropped it`() {
        declared()
        assertEquals(PageOutcome.Sent, page.relayout(withoutBody))
        assertNoFrames { assertEquals(refused(Refusal.UNKNOWN_ID), page.setText("body", "old")) }
        assertEquals(PageOutcome.Sent, page.setText("note", "still declared"))
    }

    @Test
    fun `an image id of the previous declaration is refused after a relayout dropped it`() {
        declared()
        assertEquals(PageOutcome.Sent, page.relayout(PageLayout(listOf(note, body))))
        assertNoFrames { assertEquals(refused(Refusal.UNKNOWN_ID), page.setImage("tile", picture(200, 60))) }
    }

    private fun assertEveryUpdateRefusedAsNotDeclared() =
        assertNoFrames {
            assertEquals(refused(Refusal.NOT_DECLARED), page.setText("note", "x"))
            assertEquals(refused(Refusal.NOT_DECLARED), page.setImage("tile", picture(200, 60)))
        }

    @Test
    fun `an update before the first declare and after reset is refused and the driver is never called`() {
        assertEveryUpdateRefusedAsNotDeclared()
        declared()
        page.reset()
        assertEveryUpdateRefusedAsNotDeclared()
    }

    @Test
    fun `a picture of another size than the declared rect is refused and the driver is never called`() {
        declared()
        val sizes = listOf(200 to 61, 200 to 59, 199 to 60, 201 to 60, 60 to 200, 1 to 1, 400 to 120, 200 to 100)
        assertNoFrames {
            for ((w, h) in sizes) {
                assertEquals(refused(Refusal.WRONG_SIZE), page.setImage("tile", picture(w, h)), "${w}x$h")
            }
        }
        val exact = framesDuring { assertEquals(PageOutcome.Sent, page.setImage("tile", picture(200, 60))) }
        assertEquals(1, exact.size)
    }

    @Test
    fun `a picture whose pixel array does not match its own size is refused and the driver is never called`() {
        declared()
        assertNoFrames {
            for (count in listOf(0, 1, 200 * 60 - 1, 200 * 60 + 1, 200 * 120)) {
                val outcome = page.setImage("tile", PageImage(200, 60, BooleanArray(count)))
                assertEquals(refused(Refusal.BAD_IMAGE), outcome, "$count pixels")
            }
        }
    }

    @Test
    fun `an empty text becomes U+200B and a text over the limit is refused before any driver call`() {
        declared()
        assertEquals(PageOutcome.Sent, page.setText("body", "x"))
        val blank = framesDuring { assertEquals(PageOutcome.Sent, page.setText("body", "")) }
        val sentFrame = blank.single().elements.single()
        assertEquals("\u200B", sentFrame.text)
        val limit = LayoutCheck.MAX_TEXT_CHARS
        assertEquals(PageOutcome.Sent, page.setText("body", "a".repeat(limit)))
        assertNoFrames {
            assertEquals(refused(Refusal.TEXT_TOO_LONG), page.setText("body", "a".repeat(limit + 1)))
        }
    }

    private fun randomUpdate(
        p: G2Page,
        random: Random,
        n: Int,
    ): PageOutcome =
        when (random.nextInt(5)) {
            0 -> p.setText(listOf("note", "body").random(random), "t${random.nextInt(50)}")
            1 -> p.setImage("tile", PageImage(200, 60, BooleanArray(12_000) { i -> (i + n) % 5 == 0 }))
            2 -> p.setText(listOf("tile", "x", "NOTE").random(random), "u")
            3 -> p.setImage(listOf("note", "x", "TILE").random(random), picture(200, 60))
            else -> p.setImage("tile", picture(random.nextInt(1, 300), random.nextInt(1, 150)))
        }

    private fun assertInPlace(frame: SceneFrame) {
        assertFalse(frame.replay)
        assertEquals(emptyList<String>(), frame.removed)
        val element = frame.elements.single()
        assertEquals("changed", element.change)
        val box = layout.texts.firstOrNull { it.id == element.id }?.rect ?: layout.images.single().rect
        assertEquals(listOf(box.x, box.y, box.width, box.height), listOf(element.x, element.y, element.w, element.h))
        assertEquals(if (element.id == "note") 2 to 8 else 0 to 0, element.border to element.radius)
    }

    @Test
    fun `1000 random updates incl undeclared ids send only single in-place frames on the declared geometry`() {
        for (seed in 1..3) {
            val rig = FakePageDriver()
            val p = G2Page(rig)
            assertEquals(PageOutcome.Sent, p.declare(layout))
            val declareFrames = rig.frames.size
            val random = Random(seed)
            val outcomes = (0 until 1_000).map { randomUpdate(p, random, it) }
            val content = rig.frames.drop(declareFrames)
            val sent = outcomes.count { it == PageOutcome.Sent }
            assertEquals(sent, content.size, "seed $seed: a refused or unchanged update reached the driver")
            content.forEach(::assertInPlace)
        }
    }

    @Test
    fun `an update with the mic intent on is still sent in place while a layout call is refused`() {
        declared()
        page.pageSettled()
        driver.mic = true
        assertEquals(PageOutcome.Sent, page.setText("note", "mic on"))
        assertEquals(PageOutcome.Sent, page.setImage("tile", picture(200, 60)))
        assertEquals(refused(Refusal.MIC_ON), page.relayout(withoutBody))
        assertFalse(page.rebuildPending, "a refused relayout must not mark a rebuild")
        page.reset()
        assertEquals(refused(Refusal.MIC_ON), page.declare(layout))
        assertFalse(page.rebuildPending)
    }

    @Test
    fun `the mic hook is pending after declare and relayout and only pageSettled or reset clear it`() {
        assertFalse(page.rebuildPending)
        declared()
        assertTrue(page.rebuildPending, "pending right after a sent declare")
        assertEquals(PageOutcome.Sent, page.setText("note", "a"))
        assertEquals(PageOutcome.Sent, page.setImage("tile", picture(200, 60)))
        assertEquals(refused(Refusal.UNKNOWN_ID), page.setText("zzz", "a"))
        assertEquals(refused(Refusal.ALREADY_DECLARED), page.declare(layout))
        assertEquals(PageOutcome.Unchanged, page.relayout(layout))
        assertTrue(page.rebuildPending, "nothing but pageSettled or reset may clear the flag")
        page.pageSettled()
        assertFalse(page.rebuildPending)
        assertEquals(PageOutcome.Sent, page.setText("note", "b"))
        assertEquals(PageOutcome.Unchanged, page.relayout(layout))
        assertEquals(refused(Refusal.BAD_ID), page.relayout(PageLayout(listOf(TextBox("Bad", note.rect)))))
        assertFalse(page.rebuildPending, "content updates, unchanged and refused relayouts never set the flag")
        assertEquals(PageOutcome.Sent, page.relayout(withoutBody))
        assertTrue(page.rebuildPending, "a sent relayout sets it again")
        page.pageSettled()
        page.pageSettled()
        assertFalse(page.rebuildPending)
        assertEquals(PageOutcome.Sent, page.relayout(layout))
        page.reset()
        assertFalse(page.rebuildPending, "reset clears it")
        assertEquals(PageOutcome.Sent, page.declare(layout))
        assertTrue(page.rebuildPending)
    }

    @Test
    fun `the last content is painted again by a relayout and forgotten by reset`() {
        declared()
        page.setText("body", "kept")
        page.setImage("tile", picture(200, 60))
        val moved = PageLayout(listOf(note, body.copy(rect = rect(0, 120, 376, 100))), listOf(tile))
        val frame = framesDuring { assertEquals(PageOutcome.Sent, page.relayout(moved)) }.single()
        assertEquals("kept", frame.elements.single { it.id == "body" }.text)
        assertTrue(frame.elements.single { it.id == "tile" }.data != BLANK_TILE_BASE64, "tile keeps its picture")
        page.reset()
        val again = framesDuring { assertEquals(PageOutcome.Sent, page.declare(moved)) }.single()
        assertEquals("\u200B", again.elements.single { it.id == "body" }.text)
        assertEquals(BLANK_TILE_BASE64, again.elements.single { it.id == "tile" }.data)
    }

    @Test
    fun `a driver that throws on a content frame leaves the text recorded as written (known gap)`() {
        val failing =
            object : PageDriver {
                var fail = false

                override fun applySceneFrame(frame: SceneFrame) {
                    if (fail) error("link down")
                }

                override fun micIntended(): Boolean = false
            }
        val p = G2Page(failing)
        p.declare(layout)
        failing.fail = true
        val thrown = runCatching { p.setText("note", "lost") }.exceptionOrNull()
        assertTrue(thrown != null, "the driver error reaches the caller")
        failing.fail = false
        // known gap: the retry of the same text is Unchanged, so nothing is sent and the box keeps its old text
        assertEquals(PageOutcome.Unchanged, p.setText("note", "lost"))
    }

    @Test
    fun `a drop-only relayout re-sends content so the page comes back`() {
        declared()
        page.pageSettled()
        val sent = framesDuring { assertEquals(PageOutcome.Sent, page.relayout(withoutBody)) }
        val frame = sent.single()
        assertFalse("body" in frame.elements.map { it.id }, "the dropped box is not listed")
        assertTrue(frame.elements.any { it.change == "changed" }, "nothing is repainted: the page stays down")
    }
}
