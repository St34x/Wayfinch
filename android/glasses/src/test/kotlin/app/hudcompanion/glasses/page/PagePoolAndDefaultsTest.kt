// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.Layouts.rect
import app.hudcompanion.glasses.page.Layouts.sixTexts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The default v1 layouts declare, a relayout that would overflow the driver's pools is refused before any driver
 * call (drop first, then add works), and the caller's lists are copied on entry.
 */
class PagePoolAndDefaultsTest {
    private val driver = FakePageDriver()
    private val page = G2Page(driver)

    /** The `thirds` layout of dashboard v1 with the default `dotmatrix` face (160 x 24 and 160 x 80 tiles). */
    private fun dashboard(
        faceX: Int,
        dotsX: Int,
        cardX: Int,
    ) = PageLayout(
        texts =
            listOf(
                TextBox("dots", rect(dotsX, 99, 20, 89)),
                TextBox("card", rect(cardX, 24, 324, 240)),
                TextBox("pop", rect(cardX, 171, 324, 89)),
            ),
        images =
            listOf(
                ImageBox("top", rect(faceX, 24, 160, 24)),
                ImageBox("hh", rect(faceX, 56, 160, 80)),
                ImageBox("mm", rect(faceX, 144, 160, 80)),
                ImageBox("bottom", rect(faceX, 240, 160, 24)),
            ),
    )

    private val left = dashboard(32, 196, 220)

    @Test
    fun `the default v1 dashboard with the default face declares on either side`() {
        assertEquals(PageOutcome.Sent, page.declare(left))
        assertEquals(PageOutcome.Sent, G2Page(FakePageDriver()).declare(dashboard(384, 360, 32)))
        assertEquals(1, driver.frames.size)
        assertEquals(left, page.layout)
    }

    @Test
    fun `the first dashboard's 200 x 24 and 200 x 60 tiles declare beside a bordered card`() {
        val panel =
            PageLayout(
                texts = listOf(TextBox("card", rect(236, 24, 312, 240), 2, 8)),
                images =
                    listOf(
                        ImageBox("top", rect(24, 24, 200, 24)),
                        ImageBox("hh", rect(24, 72, 200, 60)),
                        ImageBox("mm", rect(24, 150, 200, 60)),
                        ImageBox("bottom", rect(24, 240, 200, 24)),
                    ),
            )
        assertEquals(PageOutcome.Sent, page.declare(panel))
    }

    @Test
    fun `a face switch that adds tiles before the old ones are freed is refused, drop then add is not`() {
        page.declare(left)
        val oneline =
            left.copy(
                images =
                    listOf(
                        ImageBox("top", rect(32, 24, 160, 24)),
                        ImageBox("time", rect(32, 64, 160, 48)),
                        ImageBox("bottom", rect(32, 200, 160, 56)),
                    ),
            )
        assertEquals(PageOutcome.Refused(Refusal.POOL_FULL), page.relayout(oneline))
        assertEquals(1, driver.frames.size)
        assertEquals(left, page.layout)
        assertEquals(PageOutcome.Sent, page.relayout(left.copy(images = listOf(oneline.images.first()))))
        assertEquals(PageOutcome.Sent, page.relayout(oneline))
        assertEquals(3, driver.frames.size)
        assertEquals(oneline, page.layout)
    }

    @Test
    fun `text pool - six kept boxes plus one new is refused, a moved box is not, drop then add works`() {
        page.declare(sixTexts)
        val swap = sixTexts.texts.dropLast(1) + TextBox("t6", rect(0, 244, 576, 44))
        assertEquals(PageOutcome.Refused(Refusal.POOL_FULL), page.relayout(PageLayout(swap)))
        val moved = sixTexts.texts.map { if (it.id == "t5") it.copy(rect = rect(0, 240, 300, 48)) else it }
        assertEquals(PageOutcome.Sent, page.relayout(PageLayout(moved)), "a moved text box keeps its container")
        assertEquals(PageOutcome.Sent, page.relayout(PageLayout(moved.dropLast(1))))
        assertEquals(PageOutcome.Sent, page.relayout(PageLayout(swap)))
        assertEquals(4, driver.frames.size)
    }

    @Test
    fun `image pool - moving a tile of four is refused, a new id on a dropped tile's rect reuses it`() {
        page.declare(home)
        val moved = home.images.map { if (it.id == "batt") it.copy(rect = rect(476, 244, 100, 44)) else it }
        assertEquals(PageOutcome.Refused(Refusal.POOL_FULL), page.relayout(home.copy(images = moved)))
        val renamed = home.images.map { if (it.id == "batt") ImageBox("bell", it.rect) else it }
        assertEquals(PageOutcome.Sent, page.relayout(home.copy(images = renamed)))
        assertEquals(2, driver.frames.size)
    }

    @Test
    fun `the caller's lists are copied - a change after the checks reaches neither the frame nor the layout`() {
        val texts = sixTexts.texts.take(2).toMutableList()
        val images = mutableListOf<ImageBox>()
        val tricky =
            object : PageDriver {
                val frames = mutableListOf<SceneFrame>()

                override fun applySceneFrame(frame: SceneFrame) {
                    frames += frame
                }

                // Runs after the layout checks and before the frame is built.
                override fun micIntended(): Boolean {
                    images += ImageBox("over", rect(0, 0, 200, 100))
                    texts.clear()
                    return false
                }
            }
        val racy = G2Page(tricky)
        assertEquals(PageOutcome.Sent, racy.declare(PageLayout(texts, images)))
        assertEquals(
            listOf("t0", "t1"),
            tricky.frames
                .single()
                .elements
                .map { it.id },
        )
        assertEquals(PageLayout(sixTexts.texts.take(2)), racy.layout)
    }
}
