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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What every [GlassesPort] does, real or fake. A subclass supplies the port and the way its link and driver events
 * are scripted (`FakeGlasses` scripts them directly, `G2GlassesPort` through the driver hooks of a fake driver).
 */
abstract class GlassesPortContract {
    protected val seen = CopyOnWriteArrayList<GlassesEvent>()

    protected abstract val port: GlassesPort

    protected abstract fun linkUp()

    protected abstract fun linkDown()

    protected abstract fun driverBattery(
        level: Int,
        charging: Boolean,
    )

    protected abstract fun driverTouch(
        gesture: String,
        source: Int?,
    )

    /** Starts recording [GlassesPort.events] (call once, after the subclass built its port). */
    protected fun record() {
        CoroutineScope(Dispatchers.Unconfined).launch { port.events.collect { seen += it } }
    }

    private fun tile(id: String): PageImage {
        val box = home.images.first { it.id == id }.rect
        return PageImage(box.width, box.height, BooleanArray(box.width * box.height) { it % 3 == 0 })
    }

    @Test
    fun `without a link every call is refused with LINK_DOWN`() {
        val down = PageOutcome.Refused(Refusal.LINK_DOWN)
        assertEquals(down, port.declare(home))
        assertEquals(down, port.relayout(home))
        assertEquals(down, port.setText("card", "x"))
        assertEquals(down, port.setImage("hh", tile("hh")))
    }

    @Test
    fun `a live link takes the page operations with the page rules`() {
        linkUp()
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertEquals(PageOutcome.Refused(Refusal.ALREADY_DECLARED), port.declare(home))
        assertEquals(PageOutcome.Sent, port.setText("card", "milk"))
        assertEquals(PageOutcome.Unchanged, port.setText("card", "milk"))
        assertEquals(PageOutcome.Refused(Refusal.UNKNOWN_ID), port.setText("nope", "x"))
        assertEquals(PageOutcome.Refused(Refusal.WRONG_SIZE), port.setImage("hh", PageImage(2, 2, BooleanArray(4))))
        assertEquals(PageOutcome.Sent, port.setImage("hh", tile("hh")))
        assertEquals(PageOutcome.Unchanged, port.setImage("hh", tile("hh")))
    }

    @Test
    fun `a new link starts with an empty page, so the owner declares again`() {
        linkUp()
        port.declare(home)
        port.setText("card", "milk")
        linkDown()
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.setText("card", "milk"))
        linkUp()
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "milk"))
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertEquals(PageOutcome.Sent, port.setText("card", "milk"))
    }

    @Test
    fun `link and battery events reach the flow, a battery outside 0 to 100 is unknown`() {
        record()
        linkUp()
        driverBattery(57, true)
        driverBattery(101, false)
        driverBattery(-1, false)
        linkDown()
        assertEquals(
            listOf(
                GlassesEvent.LinkUp,
                GlassesEvent.Battery(57, true, "g2"),
                GlassesEvent.Battery(null, false, "g2"),
                GlassesEvent.Battery(null, false, "g2"),
                GlassesEvent.LinkDown,
            ),
            seen.toList(),
        )
    }

    @Test
    fun `a gesture keeps the driver's source, null stays null, an unknown name is dropped`() {
        record()
        driverTouch("single_tap", 2)
        driverTouch("double_tap", null)
        driverTouch("swipe_up", 1)
        driverTouch("swipe_down", null)
        driverTouch("foreground_enter", null)
        assertEquals(
            listOf(
                GlassesEvent.Gesture(GestureKind.TAP, 2),
                GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, null),
                GlassesEvent.Gesture(GestureKind.SWIPE_UP, 1),
                GlassesEvent.Gesture(GestureKind.SWIPE_DOWN, null),
            ),
            seen.toList(),
        )
    }

    @Test
    fun `T1_417-AC-1 the picture holds the layout, text and tile of the page, a refused call changes nothing`() {
        assertNull(port.picture.value)
        linkUp()
        assertNull(port.picture.value, "a new link starts with no picture until its first write")
        port.declare(home)
        port.setText("card", "milk")
        port.setImage("hh", tile("hh"))
        val picture = checkNotNull(port.picture.value)
        assertEquals(home, picture.layout)
        assertEquals(mapOf("card" to "milk"), picture.texts)
        assertEquals(setOf("hh"), picture.images.keys)
        port.setText("nope", "x")
        port.setImage("hh", PageImage(2, 2, BooleanArray(4)))
        port.declare(home)
        port.setText("card", "milk")
        assertSame(picture, port.picture.value)
    }

    @Test
    fun `T1_417-AC-3 a lost link or a release sets the picture to null, a new link starts null`() {
        linkUp()
        port.declare(home)
        port.setText("card", "milk")
        linkDown()
        assertNull(port.picture.value)
        linkUp()
        assertNull(port.picture.value, "no stale frame after a reconnect")
        port.declare(home)
        assertEquals(emptyMap<String, String>(), port.picture.value?.texts)
        port.release()
        assertNull(port.picture.value)
    }

    @Test
    fun `after release every call is refused and the mic is not streaming`() {
        linkUp()
        port.declare(home)
        port.release()
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.setText("card", "x"))
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.declare(home))
        assertEquals(false, port.micStreaming)
    }
}
