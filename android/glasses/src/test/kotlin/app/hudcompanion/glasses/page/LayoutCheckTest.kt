// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.Layouts.rect
import app.hudcompanion.glasses.page.Layouts.sixTexts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The layout rules and the image-over-text check, each at its limit and one step past it (SAT-DT-89-01, -02). */
class LayoutCheckTest {
    private fun texts(vararg boxes: TextBox) = PageLayout(boxes.toList())

    private val corner = TextBox("t", rect(0, 0, 100, 40))

    private fun image(rect: PageRect) = PageLayout(listOf(corner), listOf(ImageBox("i", rect)))

    private fun violation(layout: PageLayout) = LayoutCheck.ruleViolation(layout)

    @Test
    fun `the v1 home shape and six text boxes pass`() {
        assertNull(violation(home))
        assertFalse(LayoutCheck.imageOverText(home))
        assertNull(violation(sixTexts))
        assertNull(violation(PageLayout(emptyList(), listOf(ImageBox("i", rect(0, 0, 200, 100))))))
    }

    @Test
    fun `box counts - six text and four image boxes at most, and at least one box`() {
        val seven = sixTexts.copy(texts = sixTexts.texts + TextBox("t6", rect(0, 0, 100, 40)))
        assertEquals(Refusal.TOO_MANY_TEXT_BOXES, violation(seven))
        val five = home.images + ImageBox("w5", rect(476, 244, 100, 44))
        assertEquals(Refusal.TOO_MANY_IMAGE_BOXES, violation(home.copy(images = five)))
        assertEquals(Refusal.EMPTY, violation(PageLayout(emptyList())))
    }

    @Test
    fun `ids - lower-case words up to 16 characters, unique over text and image boxes`() {
        val box = rect(0, 0, 100, 40)
        assertNull(violation(texts(TextBox("a234567890123456", box))))
        for (id in listOf("", "A", "1a", "a b", "a2345678901234567", "a\n", "é")) {
            assertEquals(Refusal.BAD_ID, violation(texts(TextBox(id, box))), id)
        }
        val twice = PageLayout(listOf(TextBox("x", box)), listOf(ImageBox("x", rect(200, 0, 100, 40))))
        assertEquals(Refusal.DUPLICATE_ID, violation(twice))
    }

    @Test
    fun `every box lies inside 576 x 288 with a positive size`() {
        assertNull(violation(texts(TextBox("t", rect(0, 248, 576, 40)))))
        val outside =
            listOf(
                rect(-1, 0, 100, 40),
                rect(0, -1, 100, 40),
                rect(477, 0, 100, 40),
                rect(0, 249, 100, 40),
                rect(0, 0, 0, 40),
                rect(0, 0, -5, 40),
                rect(Int.MAX_VALUE, 0, 100, 40),
                rect(10, 0, Int.MAX_VALUE, 40),
            )
        for (r in outside) assertEquals(Refusal.OUTSIDE_CANVAS, violation(texts(TextBox("t", r))), "$r")
        assertEquals(Refusal.OUTSIDE_CANVAS, violation(image(rect(500, 0, 100, 40))))
    }

    @Test
    fun `height below 40 is refused for text boxes only, image tiles may be lower`() {
        assertEquals(Refusal.TOO_LOW, violation(texts(TextBox("t", rect(0, 0, 100, 39)))))
        assertNull(violation(texts(TextBox("t", rect(0, 0, 100, 40)))))
        assertNull(violation(image(rect(200, 0, 200, 24))), "the v1 dashboard's 200 x 24 tile")
        assertNull(violation(image(rect(200, 0, 160, 24))), "the default face's 160 x 24 tile")
        assertNull(violation(image(rect(200, 0, 100, 1))))
        assertEquals(Refusal.OUTSIDE_CANVAS, violation(image(rect(200, 0, 100, 0))))
    }

    @Test
    fun `an image box is at most 200 x 100`() {
        assertNull(violation(image(rect(200, 0, 200, 100))))
        assertEquals(Refusal.IMAGE_TOO_LARGE, violation(image(rect(200, 0, 201, 100))))
        assertEquals(Refusal.IMAGE_TOO_LARGE, violation(image(rect(200, 0, 200, 101))))
    }

    @Test
    fun `borders and radii stay in their ranges`() {
        val box = rect(0, 0, 100, 40)
        assertNull(violation(texts(TextBox("t", box, 5, 16))))
        assertEquals(Refusal.BAD_BORDER, violation(texts(TextBox("t", box, 6, 0))))
        assertEquals(Refusal.BAD_BORDER, violation(texts(TextBox("t", box, -1, 0))))
        assertEquals(Refusal.BAD_BORDER, violation(texts(TextBox("t", box, 0, 17))))
        assertEquals(Refusal.BAD_BORDER, violation(texts(TextBox("t", box, 0, -1))))
    }

    @Test
    fun `two text boxes may overlap but not share one rect, image boxes may not overlap`() {
        val box = rect(0, 0, 100, 40)
        assertNull(violation(texts(TextBox("a", box), TextBox("b", rect(50, 20, 100, 40)))))
        assertEquals(Refusal.SAME_TEXT_RECT, violation(texts(TextBox("a", box), TextBox("b", box, 2, 8))))
        val tiles = listOf(ImageBox("a", rect(300, 0, 100, 40)), ImageBox("b", rect(399, 39, 100, 40)))
        assertEquals(Refusal.IMAGE_OVER_IMAGE, violation(PageLayout(emptyList(), tiles)))
        val touching = listOf(ImageBox("a", rect(300, 0, 100, 40)), ImageBox("b", rect(400, 40, 100, 40)))
        assertNull(violation(PageLayout(emptyList(), touching)))
    }

    @Test
    fun `SAT-DT-89-01 an image 1 px into a text box, or into its border, is caught by the separate check only`() {
        val acard = TextBox("acard", rect(0, 100, 376, 120))
        val into = PageLayout(listOf(acard), listOf(ImageBox("hh", rect(375, 100, 200, 100))))
        assertTrue(LayoutCheck.imageOverText(into))
        assertNull(violation(into), "the layout rules alone pass it: the wire check is the only net")
        val beside = into.copy(images = listOf(ImageBox("hh", rect(376, 100, 200, 100))))
        assertFalse(LayoutCheck.imageOverText(beside))
        val bordered = beside.copy(texts = listOf(acard.copy(borderWidth = 1)))
        assertTrue(LayoutCheck.imageOverText(bordered), "the border counts into the text box")
        val above = PageLayout(listOf(acard), listOf(ImageBox("hh", rect(0, 0, 200, 100))))
        assertFalse(LayoutCheck.imageOverText(above))
        assertTrue(LayoutCheck.imageOverText(above.copy(texts = listOf(acard.copy(borderWidth = 1)))))
        val inside = PageLayout(listOf(acard), listOf(ImageBox("hh", rect(10, 110, 50, 50))))
        assertTrue(LayoutCheck.imageOverText(inside))
        val small = TextBox("t", rect(10, 10, 20, 40))
        val covering = PageLayout(listOf(small), listOf(ImageBox("hh", rect(0, 0, 200, 100))))
        assertTrue(LayoutCheck.imageOverText(covering))
    }
}
