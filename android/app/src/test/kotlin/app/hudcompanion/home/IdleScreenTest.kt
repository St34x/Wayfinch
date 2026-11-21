// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.home

import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.451 (operator 2026-11-14: the vendor dashboard is the only idle screen, our own dashboard nowhere): the idle
 * screen over a recording port. Ten minutes of connect, battery readings, gestures and page losses: no page call at
 * all (no declare, no text, no image, no release). An answer stays on the lens with no time limit (operator
 * 2026-11-14: no timeout ends an answer): only a double tap gives the screen back to the firmware, once; after the
 * end nothing more.
 */
class IdleScreenTest {
    private var now = 0L
    private val port = FakeGlasses({ now })
    private val lines = mutableListOf<String>()
    private val batteries = mutableListOf<Int?>()
    private val screen = IdleScreen(port, lines::add) { g2, _ -> batteries += g2 }

    private fun send(event: GlassesEvent) = screen.onEvent(event)

    private fun kinds() = port.ops.map { it.kind }

    /** [minutes] of glasses traffic other than a double tap: battery, every other gesture, long press, page loss. */
    private fun busyMinutes(minutes: Int) {
        val others = GestureKind.entries.filter { it != GestureKind.DOUBLE_TAP }
        repeat(minutes) { minute ->
            send(GlassesEvent.Battery(FULL - minute, charging = false, device = "g2"))
            others.forEach { send(GlassesEvent.Gesture(it, SOURCE)) }
            send(GlassesEvent.LongPress(Arm.TEMPLE_1))
            send(GlassesEvent.PageLost)
            now += MINUTE_MS
        }
    }

    @Test
    fun `ten idle minutes after connect make no page call and draw nothing`() {
        port.linkUp()
        send(GlassesEvent.LinkUp)
        busyMinutes(IDLE_MINUTES)
        send(GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, SOURCE)) // no answer up: the firmware's own gesture
        assertEquals(emptyList<FakeGlasses.Kind>(), kinds(), "a page call at idle")
        assertEquals(0, port.frames, "a scene frame at idle")
        assertEquals(null, port.picture.value)
        assertEquals(IDLE_MINUTES, batteries.size, "the battery still feeds the notification")
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `an answer stays on the lens with no time limit until a double tap gives the screen back, once`() {
        port.linkUp()
        send(GlassesEvent.LinkUp)
        screen.answerShown()
        busyMinutes(LONG_ANSWER_MINUTES)
        assertEquals(emptyList<FakeGlasses.Kind>(), kinds(), "an answer ended without a double tap")
        send(GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, SOURCE))
        assertEquals(listOf(FakeGlasses.Kind.RELEASE_SCREEN), kinds())
        busyMinutes(IDLE_MINUTES)
        send(GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, SOURCE))
        assertEquals(listOf(FakeGlasses.Kind.RELEASE_SCREEN), kinds(), "nothing after the hand-back")
        assertEquals(listOf("idle: release reason=answer"), lines)
    }

    @Test
    fun `a link drop or the end of the screen leaves the double tap nothing to give back`() {
        port.linkUp()
        screen.answerShown()
        send(GlassesEvent.LinkDown) // the page went with the link
        send(GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, SOURCE))
        screen.answerShown()
        screen.revoked()
        send(GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, SOURCE))
        screen.answerShown()
        assertEquals(emptyList<FakeGlasses.Kind>(), kinds())
    }

    @Test
    fun `a refused hand-back is one line and nothing else`() {
        screen.answerShown() // the fake's link is down: every page call is refused
        send(GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, SOURCE))
        assertEquals(listOf("idle: release refused"), lines)
    }

    @Test
    fun `the idle screen and its hook hold no timer that could end an answer`() {
        val home = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/home")
        listOf("IdleScreen.kt", "IdleHook.kt").forEach { name ->
            val code = File(home, name).readText()
            TIMER_WORDS.forEach { word -> assertTrue(word !in code, "$name names $word: a timeout ends the answer") }
        }
    }

    private companion object {
        const val IDLE_MINUTES = 10
        const val LONG_ANSWER_MINUTES = 30
        const val MINUTE_MS = 60_000L
        const val FULL = 100
        const val SOURCE = 1
        val TIMER_WORDS =
            listOf("postDelayed", "schedule(", "delay(", "Timer", "HOLD_", "withTimeout", "sendEmptyMessageDelayed")
    }
}
