// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.MemoryWish
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.372: "Forget glasses" ends the link now, drops the pin and the wish, and the next Connect starts fresh. */
class ProtoGlassesForgetTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val wish = MemoryWish()
    private val proc = GlassesProcess(wish, scope)
    private val session = proc.controller()

    @AfterEach
    fun close() = scope.cancel()

    private fun kinds(adapter: FakeGlassesText) = adapter.calls.map { it.kind }

    private fun connected() {
        session.open()
        session.connectGlasses()
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.live().setState(GlassesTextState.CONNECTED)
    }

    private fun assertForgotten(old: FakeGlassesText) {
        assertTrue(Kind.FORGET in kinds(old), "the pin is dropped")
        assertTrue(Kind.RELEASE in kinds(old), "the link is closed: ${kinds(old)}")
        assertTrue(kinds(old).indexOf(Kind.FORGET) < kinds(old).indexOf(Kind.RELEASE), "pin first: ${kinds(old)}")
        assertFalse(wish.wanted, "the wish is cleared")
        assertEquals(0, proc.timer.live, "no retry timer")
        assertEquals(GlassesTextState.DISCONNECTED, session.ui.value.glasses)
        assertTrue(session.ui.value.glassesForgotten, "the screen says none is saved")
        assertFalse(session.ui.value.forgetFailed)
    }

    @Test
    fun `forget while connected disconnects, drops the pin and the wish, stops the timer and shows none`() {
        connected()
        val old = proc.live()
        session.forgetGlasses()
        assertForgotten(old)
        assertEquals(2, proc.adapters.size, "a new idle adapter replaced the connected one")
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects(), "nothing connects again by itself")
    }

    @Test
    fun `forget while connecting stops the attempt, and a late failure of it arms no timer`() {
        session.open()
        session.connectGlasses()
        proc.live().setState(GlassesTextState.CONNECTING)
        val old = proc.live()
        session.forgetGlasses()
        assertForgotten(old)
        old.setState(GlassesTextState.ERROR)
        assertEquals(0, proc.timer.live)
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects())
    }

    @Test
    fun `forget while disconnected with a retry pending cancels it`() {
        session.open()
        session.connectGlasses()
        proc.live().setState(GlassesTextState.ERROR)
        assertEquals(1, proc.timer.live, "a retry is pending")
        val old = proc.live()
        session.forgetGlasses()
        assertForgotten(old)
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects())
    }

    @Test
    fun `connect after forget scans fresh on a new adapter and the link stays quiet while up`() {
        connected()
        val old = proc.live()
        session.forgetGlasses()
        session.connectGlasses()
        assertTrue(wish.wanted, "Connect is the wish again")
        assertFalse(session.ui.value.glassesForgotten, "the none line is gone")
        assertEquals(2, proc.adapters.size)
        assertEquals(1, proc.adapters[1].calls.count { it.kind == Kind.CONNECT }, "the new adapter connects")
        assertEquals(1, old.calls.count { it.kind == Kind.CONNECT }, "the old one is not asked again")
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.live().setState(GlassesTextState.CONNECTED)
        assertEquals(0, proc.timer.live, "no timer while the link is up")
        proc.timer.advance(3_600_000)
        assertEquals(2, proc.connects(), "no idle attempts while the link is up")
        proc.live().setState(GlassesTextState.DISCONNECTED)
        proc.timer.advance(2_000)
        assertEquals(3, proc.connects(), "a later drop retries after 2 s, not after the capped 60 s")
    }

    @Test
    fun `forget with no adapter only drops the pin`() {
        session.open()
        session.forgetGlasses()
        assertEquals(1, proc.adapters.size)
        assertEquals(listOf(Kind.FORGET), kinds(proc.live()))
        assertTrue(session.ui.value.glassesForgotten)
        assertFalse(wish.wanted)
    }

    @Test
    fun `a pin the store did not drop is reported, the link still goes down`() {
        val rig = ProtoRig()
        try {
            rig.controller.open()
            rig.controller.connectGlasses()
            rig.await("adapter built") { rig.adapters.isNotEmpty() }
            rig.adapters[0].forgetResult = false
            rig.fake.setState(GlassesTextState.CONNECTED)
            rig.controller.forgetGlasses()
            rig.await("failure shown") { rig.controller.ui.value.forgetFailed }
            assertFalse(rig.controller.ui.value.glassesForgotten, "the pin may still be stored: not 'none saved'")
            rig.await("released") { rig.events.contains("g0:release") }
            assertEquals(listOf("build:g0", "g0:connect", "g0:forget", "g0:release"), rig.events.take(4))
        } finally {
            rig.close()
        }
    }
}
