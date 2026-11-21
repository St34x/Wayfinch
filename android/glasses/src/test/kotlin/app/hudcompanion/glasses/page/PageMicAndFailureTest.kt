// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The mic rule (nothing is sent while the driver's mic flag is on) and a driver that fails inside a call. */
class PageMicAndFailureTest {
    private val base =
        PageLayout(
            texts = listOf(TextBox("a", PageRect(0, 0, 300, 100)), TextBox("b", PageRect(0, 100, 300, 100))),
            images = listOf(ImageBox("pic", PageRect(300, 0, 200, 100))),
        )
    private val moved = base.copy(images = listOf(ImageBox("pic", PageRect(300, 100, 200, 100))))

    /** Fails the call numbered [failAt] (1-based) with a driver error, records the rest. */
    private class FailingDriver(
        var failAt: Int,
        var micFails: Boolean = false,
    ) : PageDriver {
        val frames = mutableListOf<SceneFrame>()
        var attempts = 0

        override fun applySceneFrame(frame: SceneFrame) {
            attempts += 1
            if (attempts == failAt) error("driver failed")
            frames += frame
        }

        override fun micIntended(): Boolean = if (micFails) error("store failed") else false
    }

    @Test
    fun `declare and relayout send nothing while the mic flag is on, and read the flag on every call`() {
        val driver = FakePageDriver()
        val page = G2Page(driver)
        driver.mic = true
        assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.declare(base))
        assertEquals(0, driver.frames.size)
        assertNull(page.layout)
        driver.mic = false
        assertEquals(PageOutcome.Sent, page.declare(base))
        driver.mic = true
        assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.relayout(moved))
        assertEquals(1, driver.frames.size)
        assertEquals(base, page.layout)
        driver.mic = false
        assertEquals(PageOutcome.Sent, page.relayout(moved))
        driver.mic = true
        assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.relayout(base))
        assertEquals(2, driver.frames.size)
        assertEquals(moved, page.layout)
    }

    @Test
    fun `a relayout with the mic on leaves the layout so a later relayout is a real change`() {
        val driver = FakePageDriver()
        val page = G2Page(driver)
        page.declare(base)
        driver.mic = true
        page.relayout(moved)
        driver.mic = false
        assertEquals(PageOutcome.Sent, page.relayout(moved))
        assertEquals(
            "changed",
            driver.frames
                .last()
                .elements
                .single { it.id == "pic" }
                .change,
        )
        assertEquals(
            "unchanged",
            driver.frames
                .last()
                .elements
                .single { it.id == "a" }
                .change,
        )
    }

    @Test
    fun `the page driver has no mic method`() {
        val names =
            PageDriver::class.java.methods
                .filterNot { it.isSynthetic } // the jvm-default bridge of closePage
                .map { it.name }
                .toSet()
        assertEquals(setOf("applySceneFrame", "micIntended", "closePage"), names)
        assertTrue(
            G2PageDriver::class.java.declaredMethods.none {
                "mic" in it.name.lowercase() &&
                    it.name != "micIntended"
            },
        )
    }

    @Test
    fun `a driver error inside declare leaves no declaration, so the retry is a first declare`() {
        val driver = FailingDriver(failAt = 1)
        val page = G2Page(driver)
        assertThrows(IllegalStateException::class.java) { page.declare(base) }
        assertNull(page.layout)
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), page.relayout(moved))
        assertEquals(PageOutcome.Sent, page.declare(base))
        assertEquals(base, page.layout)
        assertEquals(1, driver.frames.size)
        assertTrue(
            driver.frames
                .single()
                .elements
                .all { it.change == "added" },
        )
    }

    @Test
    fun `a driver error inside relayout keeps the old layout and the retry diffs against it`() {
        val driver = FailingDriver(failAt = 2)
        val page = G2Page(driver)
        page.declare(base)
        assertThrows(IllegalStateException::class.java) { page.relayout(moved) }
        assertEquals(base, page.layout)
        assertEquals(PageOutcome.Unchanged, page.relayout(base))
        assertEquals(PageOutcome.Sent, page.relayout(moved))
        val frame = driver.frames.last()
        assertEquals("changed", frame.elements.single { it.id == "pic" }.change)
        assertEquals("unchanged", frame.elements.single { it.id == "a" }.change)
        assertEquals(moved, page.layout)
        assertEquals(PageOutcome.Refused(Refusal.ALREADY_DECLARED), page.declare(base))
    }

    @Test
    fun `an error while reading the mic flag sends nothing and changes nothing`() {
        val driver = FailingDriver(failAt = 0, micFails = true)
        val page = G2Page(driver)
        assertThrows(IllegalStateException::class.java) { page.declare(base) }
        assertEquals(0, driver.attempts)
        assertNull(page.layout)
        driver.micFails = false
        assertEquals(PageOutcome.Sent, page.declare(base))
    }

    @Test
    fun `a layout refusal wins over nothing sent for a failing driver too`() {
        val driver = FailingDriver(failAt = 1)
        val page = G2Page(driver)
        val bad = PageLayout(listOf(TextBox("t", PageRect(0, 0, 577, 100))))
        assertEquals(PageOutcome.Refused(Refusal.OUTSIDE_CANVAS), page.declare(bad))
        assertEquals(0, driver.attempts)
    }
}
