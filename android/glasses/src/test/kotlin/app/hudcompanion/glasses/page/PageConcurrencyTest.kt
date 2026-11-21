// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Two threads driving one page: frames never overlap, and each frame is the diff against the one before it. */
class PageConcurrencyTest {
    /** Records frames and notes any call that runs while another call is still inside the driver. */
    private class SlowDriver : PageDriver {
        val frames = mutableListOf<SceneFrame>()
        val inside = AtomicInteger()
        val overlaps = AtomicInteger()

        override fun applySceneFrame(frame: SceneFrame) {
            if (inside.incrementAndGet() > 1) overlaps.incrementAndGet()
            Thread.yield()
            Thread.sleep(0, NANOS)
            frames += frame
            inside.decrementAndGet()
        }

        override fun micIntended(): Boolean = false
    }

    private fun layout(step: Int): PageLayout {
        val y = (step % 4) * 40
        return PageLayout(
            texts =
                listOf(
                    TextBox("a", PageRect(0, 0, 300, 100)),
                    TextBox("b", PageRect(0, 100 + y.coerceAtMost(80), 300, 100)),
                ) + if (step % 2 == 0) listOf(TextBox("c", PageRect(300, 200, 200, 80))) else emptyList(),
            images = listOf(ImageBox("pic", PageRect(300, y, 200, 100))),
        )
    }

    @Test
    fun `two simultaneous declares send exactly one frame`() {
        repeat(TRIALS) {
            val driver = SlowDriver()
            val page = G2Page(driver)
            val gate = CyclicBarrier(2)
            val pool = Executors.newFixedThreadPool(2)
            val results =
                (0 until 2).map {
                    pool.submit<PageOutcome> {
                        gate.await()
                        page.declare(layout(it))
                    }
                }
            val outcomes = results.map { it.get(TIMEOUT_S, TimeUnit.SECONDS) }
            pool.shutdown()
            assertEquals(1, outcomes.count { it == PageOutcome.Sent }, "$outcomes")
            assertEquals(1, outcomes.count { it == PageOutcome.Refused(Refusal.ALREADY_DECLARED) }, "$outcomes")
            assertEquals(1, driver.frames.size)
            assertEquals(0, driver.overlaps.get())
        }
    }

    @Test
    fun `relayouts from two threads never overlap in the driver and chain frame by frame`() {
        val driver = SlowDriver()
        val page = G2Page(driver)
        page.declare(layout(1))
        val gate = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        val sent = AtomicInteger()
        val jobs =
            (0 until 2).map { thread ->
                pool.submit {
                    gate.await()
                    repeat(ROUNDS) { round ->
                        val outcome = page.relayout(layout(round * 2 + thread))
                        if (outcome == PageOutcome.Sent) sent.incrementAndGet()
                        page.layout // concurrent reads
                    }
                }
            }
        jobs.forEach { it.get(TIMEOUT_S, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(0, driver.overlaps.get(), "two calls were inside the driver at once")
        assertEquals(1 + sent.get(), driver.frames.size)
        val epochs = driver.frames.map { it.epoch }
        assertEquals(epochs.sorted().distinct(), epochs, "epochs are not strictly increasing in driver order")
        assertChain(driver.frames)
        val last =
            driver.frames
                .last()
                .elements
                .associateBy { it.id }
        val now = checkNotNull(page.layout)
        assertEquals(now.texts.map { it.id }.toSet() + now.images.map { it.id }, last.keys)
        assertTrue(
            now.images.all { image ->
                last.getValue(image.id).let { it.x == image.rect.x && it.y == image.rect.y }
            },
        )
    }

    /** A box marked unchanged equals its box in the previous frame, a changed one differs, an added one is new. */
    private fun assertChain(frames: List<SceneFrame>) {
        var previous = emptyMap<String, List<Int>>()
        for ((index, frame) in frames.withIndex()) {
            for (el in frame.elements) {
                val geometry = listOf(el.x, el.y, el.w, el.h, el.border, el.radius)
                when (el.change) {
                    "added" -> {
                        assertTrue(el.id !in previous, "frame $index: ${el.id} added but already there")
                    }

                    "unchanged" -> {
                        assertEquals(previous[el.id], geometry, "frame $index: ${el.id} claimed unchanged")
                    }

                    "changed" -> {
                        assertTrue(
                            previous[el.id] != null && previous[el.id] != geometry,
                            "frame $index: ${el.id}",
                        )
                    }

                    else -> {
                        error("unknown change ${el.change}")
                    }
                }
            }
            val painted = frame.elements.map { it.id }.toSet()
            assertTrue(frame.removed.all { it in previous }, "frame $index removes a stranger")
            assertTrue(
                (previous.keys - painted).all { it in frame.removed },
                "frame $index drops a box without removing it",
            )
            previous = frame.elements.associate { it.id to listOf(it.x, it.y, it.w, it.h, it.border, it.radius) }
        }
    }

    private companion object {
        const val TRIALS = 200
        const val ROUNDS = 300
        const val TIMEOUT_S = 60L
        const val NANOS = 20_000
    }
}
