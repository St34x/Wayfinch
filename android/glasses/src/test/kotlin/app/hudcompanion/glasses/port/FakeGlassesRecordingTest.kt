// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the task text promises of `FakeGlasses` beyond the shared contract: it records every operation with a
 * timestamp (so scheduler tests can assert budgets) and plays scripted events.
 */
class FakeGlassesRecordingTest {
    private var now = 0L
    private val fake = FakeGlasses(clock = { ++now })

    private fun tile(id: String): PageImage {
        val box = home.images.first { it.id == id }.rect
        return PageImage(box.width, box.height, BooleanArray(box.width * box.height) { it % 4 == 0 })
    }

    @Test
    fun `every operation is recorded in call order with its own timestamp, refused ones with their refusal`() {
        val down = PageOutcome.Refused(Refusal.LINK_DOWN)
        assertEquals(down, fake.declare(home))
        fake.linkUp()
        assertEquals(PageOutcome.Sent, fake.declare(home))
        assertEquals(PageOutcome.Sent, fake.setText("card", "milk"))
        assertEquals(PageOutcome.Sent, fake.setImage("hh", tile("hh")))
        assertEquals(PageOutcome.Sent, fake.relayout(home.copy(texts = home.texts.drop(1))))
        assertEquals(PageOutcome.Refused(Refusal.UNKNOWN_ID), fake.setText("nope", "x"))
        fake.release()
        assertEquals(
            listOf(
                FakeGlasses.Kind.DECLARE,
                FakeGlasses.Kind.DECLARE,
                FakeGlasses.Kind.SET_TEXT,
                FakeGlasses.Kind.SET_IMAGE,
                FakeGlasses.Kind.RELAYOUT,
                FakeGlasses.Kind.SET_TEXT,
                FakeGlasses.Kind.RELEASE,
            ),
            fake.ops.map { it.kind },
        )
        assertEquals(listOf(down, PageOutcome.Sent), fake.ops.take(2).map { it.outcome })
        assertEquals(PageOutcome.Refused(Refusal.UNKNOWN_ID), fake.ops[5].outcome)
        assertEquals("milk", fake.ops[2].text)
        assertEquals("card", fake.ops[2].id)
        assertEquals("hh", fake.ops[3].id)
        val stamps = fake.ops.map { it.atMillis }
        assertEquals(stamps.sorted(), stamps, "timestamps must not go backwards")
        assertEquals(stamps.size, stamps.toSet().size, "each operation reads the clock once")
    }

    @Test
    fun `refused calls hand no frame to the page and sent ones hand one each`() {
        fake.declare(home)
        assertEquals(0, fake.frames)
        fake.linkUp()
        fake.setText("card", "x")
        assertEquals(0, fake.frames)
        fake.declare(home)
        val afterDeclare = fake.frames
        assertTrue(afterDeclare > 0)
        fake.declare(home)
        fake.setText("nope", "x")
        fake.setText("card", "x".repeat(10_000))
        assertEquals(afterDeclare, fake.frames)
        fake.setText("card", "milk")
        fake.setText("card", "milk")
        assertEquals(afterDeclare + 1, fake.frames, "an unchanged text is not sent twice")
    }

    @Test
    fun `scripted events reach a subscriber in the order they were scripted`() {
        val seen = CopyOnWriteArrayList<GlassesEvent>()
        CoroutineScope(Dispatchers.Unconfined).launch { fake.events.collect { seen += it } }
        val battery = GlassesEvent.Battery(12, false, "g2")
        val ring = GlassesEvent.Gesture(GestureKind.SWIPE_DOWN, 2)
        fake.linkUp()
        fake.emit(battery)
        fake.emit(ring)
        fake.emit(GlassesEvent.PageLost)
        fake.linkDown()
        assertEquals(
            listOf(GlassesEvent.LinkUp, battery, ring, GlassesEvent.PageLost, GlassesEvent.LinkDown),
            seen.toList(),
        )
    }

    @Test
    fun `the page is up at once by default and stays pending when the fake is told not to settle`() {
        fake.linkUp()
        fake.declare(home)
        assertFalse(fake.rebuildPending)
        val slow = FakeGlasses(clock = { 1L }, settles = false)
        slow.linkUp()
        slow.declare(home)
        assertTrue(slow.rebuildPending)
        slow.linkDown()
        slow.linkUp()
        assertFalse(slow.rebuildPending, "a new link starts with no page change in flight")
    }

    @Test
    fun `the fake never streams the mic`() {
        fake.linkUp()
        fake.declare(home)
        assertFalse(fake.micStreaming)
    }
}
