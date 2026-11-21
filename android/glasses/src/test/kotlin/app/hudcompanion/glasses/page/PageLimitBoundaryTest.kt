// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Canvas, count, size, id, border and image-over-text limits, each at the value and one step beyond it. */
class PageLimitBoundaryTest {
    private fun rect(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ) = PageRect(x, y, w, h)

    private fun one(box: TextBox) = PageLayout(listOf(box))

    /** Declares [layout] on a fresh page; returns the outcome and the number of driver frames. */
    private fun declare(layout: PageLayout): Pair<PageOutcome, Int> {
        val driver = FakePageDriver()
        val outcome = G2Page(driver).declare(layout)
        return outcome to driver.frames.size
    }

    private fun accepted(layout: PageLayout) = assertEquals(PageOutcome.Sent to 1, declare(layout), "$layout")

    private fun refused(
        layout: PageLayout,
        why: Refusal? = null,
    ) {
        val (outcome, frames) = declare(layout)
        assertEquals(0, frames, "a frame was sent for $layout")
        assertTrue(outcome is PageOutcome.Refused, "$outcome for $layout")
        if (why != null) assertEquals(PageOutcome.Refused(why), outcome, "$layout")
    }

    @Test
    fun `a text box may fill the 576 x 288 canvas and not exceed it by one pixel`() {
        accepted(one(TextBox("t", rect(0, 0, 576, 288))))
        accepted(one(TextBox("t", rect(575, 247, 1, 41))))
        refused(one(TextBox("t", rect(0, 0, 577, 288))), Refusal.OUTSIDE_CANVAS)
        refused(one(TextBox("t", rect(0, 0, 576, 289))), Refusal.OUTSIDE_CANVAS)
        refused(one(TextBox("t", rect(1, 0, 576, 288))), Refusal.OUTSIDE_CANVAS)
        refused(one(TextBox("t", rect(0, 1, 576, 288))), Refusal.OUTSIDE_CANVAS)
        refused(one(TextBox("t", rect(-1, 0, 100, 100))), Refusal.OUTSIDE_CANVAS)
        refused(one(TextBox("t", rect(0, -1, 100, 100))), Refusal.OUTSIDE_CANVAS)
        refused(one(TextBox("t", rect(0, 0, 0, 100))))
        refused(one(TextBox("t", rect(0, 0, -5, 100))))
        refused(one(TextBox("t", rect(Int.MAX_VALUE, 0, Int.MAX_VALUE, 100))))
        refused(one(TextBox("t", rect(0, Int.MAX_VALUE - 10, 100, 100))))
        refused(one(TextBox("t", rect(Int.MIN_VALUE, 0, Int.MIN_VALUE, 100))))
    }

    @Test
    fun `an image box at the canvas edge is accepted and one pixel over is refused`() {
        val text = TextBox("t", rect(0, 0, 376, 288))
        accepted(PageLayout(listOf(text), listOf(ImageBox("i", rect(376, 188, 200, 100)))))
        refused(PageLayout(listOf(text), listOf(ImageBox("i", rect(377, 188, 200, 100)))), Refusal.OUTSIDE_CANVAS)
        refused(PageLayout(listOf(text), listOf(ImageBox("i", rect(376, 189, 200, 100)))), Refusal.OUTSIDE_CANVAS)
    }

    @Test
    fun `height 40 passes and 39 is refused for text boxes, an image box only needs a positive height`() {
        accepted(one(TextBox("t", rect(0, 0, 100, 40))))
        refused(one(TextBox("t", rect(0, 0, 100, 39))), Refusal.TOO_LOW)
        val text = TextBox("t", rect(0, 0, 300, 288))
        accepted(PageLayout(listOf(text), listOf(ImageBox("i", rect(300, 0, 100, 40)))))
        accepted(PageLayout(listOf(text), listOf(ImageBox("i", rect(300, 0, 100, 39)))))
        accepted(PageLayout(listOf(text), listOf(ImageBox("i", rect(300, 0, 200, 24)))))
        refused(PageLayout(listOf(text), listOf(ImageBox("i", rect(300, 0, 100, 0)))), Refusal.OUTSIDE_CANVAS)
    }

    @Test
    fun `an image may be 200 x 100 and not one pixel wider or taller`() {
        val text = TextBox("t", rect(300, 0, 276, 288))
        accepted(PageLayout(listOf(text), listOf(ImageBox("i", rect(0, 0, 200, 100)))))
        refused(PageLayout(listOf(text), listOf(ImageBox("i", rect(0, 0, 201, 100)))), Refusal.IMAGE_TOO_LARGE)
        refused(PageLayout(listOf(text), listOf(ImageBox("i", rect(0, 0, 200, 101)))), Refusal.IMAGE_TOO_LARGE)
    }

    @Test
    fun `six text and four image boxes are accepted, one more of either kind is refused`() {
        val images = listOf(ImageBox("i0", rect(176, 0, 200, 100)), ImageBox("i1", rect(376, 0, 200, 100)))
        val moreImages = images + ImageBox("i2", rect(176, 100, 200, 100)) + ImageBox("i3", rect(376, 100, 200, 100))

        fun column(count: Int) = (0 until count).map { TextBox("t$it", rect(0, it * 40, 176, 40)) }
        accepted(PageLayout(column(6), moreImages))
        refused(PageLayout(column(7), moreImages), Refusal.TOO_MANY_TEXT_BOXES)
        val five = moreImages + ImageBox("i4", rect(176, 200, 200, 88))
        refused(PageLayout(column(6), five), Refusal.TOO_MANY_IMAGE_BOXES)
        val sevenDistinct = (0 until 7).map { TextBox("t$it", rect(0, it * 40, 576, 40)) }
        refused(PageLayout(sevenDistinct), Refusal.TOO_MANY_TEXT_BOXES)
    }

    @Test
    fun `ids outside the pattern are refused, on text and on image boxes`() {
        val ok = listOf("a", "a".repeat(16), "a-b_9", "z0")
        for (id in ok) accepted(one(TextBox(id, rect(0, 0, 100, 100))))
        val bad =
            listOf(
                "",
                "A",
                "aB",
                "1a",
                "_a",
                "-a",
                "a b",
                "a.b",
                "a/b",
                "a\n",
                "\na",
                "a\u0000",
                "é",
                "\uFF41",
                "a".repeat(17),
                "a\u200B",
            )
        for (id in bad) {
            refused(one(TextBox(id, rect(0, 0, 100, 100))), Refusal.BAD_ID)
            refused(
                PageLayout(listOf(TextBox("t", rect(0, 0, 100, 100))), listOf(ImageBox(id, rect(300, 0, 100, 100)))),
            )
        }
    }

    @Test
    fun `duplicate ids are refused across text and image boxes`() {
        val text = TextBox("same", rect(0, 0, 100, 100))
        refused(PageLayout(listOf(text), listOf(ImageBox("same", rect(300, 0, 100, 100)))), Refusal.DUPLICATE_ID)
        refused(PageLayout(listOf(text, text.copy(rect = rect(0, 100, 100, 100)))), Refusal.DUPLICATE_ID)
    }

    @Test
    fun `border width 0 to 5 and radius 0 to 16 pass, one step outside is refused`() {
        accepted(one(TextBox("t", rect(10, 10, 100, 100), 5, 16)))
        accepted(one(TextBox("t", rect(10, 10, 100, 100), 0, 0)))
        for ((w, r) in listOf(
            -1 to 0,
            6 to 0,
            0 to -1,
            0 to 17,
            Int.MAX_VALUE to 0,
            Int.MIN_VALUE to 0,
            0 to Int.MAX_VALUE,
        )) {
            refused(one(TextBox("t", rect(10, 10, 100, 100), w, r)), Refusal.BAD_BORDER)
        }
    }

    @Test
    fun `an image over a text box by one pixel is refused, edge contact is not`() {
        val text = TextBox("t", rect(0, 0, 376, 100))

        fun withImage(
            x: Int,
            y: Int,
        ) = PageLayout(listOf(text), listOf(ImageBox("i", rect(x, y, 200, 100))))
        refused(withImage(375, 0), Refusal.IMAGE_OVER_TEXT)
        refused(
            withImage(376, 99).let { it.copy(texts = listOf(TextBox("t", rect(0, 0, 576, 100)))) },
            Refusal.IMAGE_OVER_TEXT,
        )
        accepted(withImage(376, 0))
        accepted(withImage(376, 100))
        val corner =
            PageLayout(listOf(TextBox("t", rect(0, 0, 100, 100))), listOf(ImageBox("i", rect(100, 100, 200, 100))))
        accepted(corner)
        val inside =
            PageLayout(listOf(TextBox("t", rect(0, 0, 576, 288))), listOf(ImageBox("i", rect(200, 100, 100, 100))))
        refused(inside, Refusal.IMAGE_OVER_TEXT)
        val around =
            PageLayout(listOf(TextBox("t", rect(250, 120, 60, 60))), listOf(ImageBox("i", rect(200, 100, 200, 100))))
        refused(around, Refusal.IMAGE_OVER_TEXT)
    }

    @Test
    fun `the border counts into the text rect on every side and any of six text boxes counts`() {
        val image = ImageBox("i", rect(100, 100, 200, 100))
        val left = PageLayout(listOf(TextBox("t", rect(0, 100, 100, 100), 1)), listOf(image))
        refused(left, Refusal.IMAGE_OVER_TEXT) // right edge 100 + border 1 reaches x = 101, the image starts at 100
        val touching = PageLayout(listOf(TextBox("t", rect(0, 100, 99, 100), 1)), listOf(image))
        accepted(touching)
        val above = PageLayout(listOf(TextBox("t", rect(100, 0, 200, 100), 1)), listOf(image))
        refused(above, Refusal.IMAGE_OVER_TEXT)
        accepted(PageLayout(listOf(TextBox("t", rect(100, 0, 200, 99), 1)), listOf(image)))
        val below = PageLayout(listOf(TextBox("t", rect(100, 200, 200, 40), 1)), listOf(image))
        refused(below, Refusal.IMAGE_OVER_TEXT)
        val clear = PageLayout(listOf(TextBox("t", rect(100, 201, 200, 40), 1)), listOf(image))
        accepted(clear)
        val sixth =
            (0 until 5).map { TextBox("t$it", rect(0, it * 40, 100, 40)) } + TextBox("t5", rect(100, 100, 50, 50))
        refused(PageLayout(sixth, listOf(image)), Refusal.IMAGE_OVER_TEXT)
        val overBorderMax = PageLayout(listOf(TextBox("t", rect(0, 100, 96, 100), 5)), listOf(image))
        refused(overBorderMax, Refusal.IMAGE_OVER_TEXT)
        accepted(PageLayout(listOf(TextBox("t", rect(5, 100, 90, 100), 5)), listOf(image)))
    }

    @Test
    fun `two images that overlap, two text boxes with one rect and an empty layout are refused`() {
        val text = TextBox("t", rect(0, 0, 100, 100))
        val twoImages = listOf(ImageBox("i", rect(200, 0, 200, 100)), ImageBox("j", rect(399, 0, 177, 100)))
        refused(PageLayout(listOf(text), twoImages), Refusal.IMAGE_OVER_IMAGE)
        refused(PageLayout(listOf(text, text.copy(id = "u"))), Refusal.SAME_TEXT_RECT)
        refused(PageLayout(emptyList(), emptyList()), Refusal.EMPTY)
    }
}
