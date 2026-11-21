// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.CountingTimer
import app.hudcompanion.service.GlassesReconnect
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

class ProtoGlassesRestartTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val wish = MemoryWish()

    @AfterEach
    fun close() = scope.cancel()

    @Test
    fun `a restarted process connects at the session open with the stored wish and leaves the glasses without it`() {
        val first = GlassesProcess(wish, scope)
        first.glasses.connect()
        assertTrue(wish.wanted, "Connect stores the wish")
        first.live().setState(GlassesTextState.CONNECTED)
        val restarted = GlassesProcess(wish, scope) // the first process died: a new timer, no adapter
        assertEquals(0, restarted.adapters.size)
        val session = restarted.controller()
        session.open()
        assertEquals(1, restarted.connects(), "sticky restart: the open connects the wished glasses")
        session.close()
        wish.wanted = false
        val bare = GlassesProcess(wish, scope)
        val bareSession = bare.controller()
        bareSession.open()
        assertEquals(0, bare.adapters.size, "no wish: no adapter is built, nothing connects")
        assertEquals(0, bare.timer.created)
        bareSession.close()
    }

    @Test
    fun `forget during a pending attempt clears the wish and the attempt never comes`() {
        val proc = GlassesProcess(wish, scope)
        proc.glasses.connect()
        proc.live().setState(GlassesTextState.ERROR)
        assertEquals(1, proc.timer.live)
        proc.timer.advance(1_999)
        proc.glasses.forget()
        assertFalse(wish.wanted)
        assertEquals(0, proc.timer.live)
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects())
    }

    @Test
    fun `forget while an attempt runs leaves no timer when that attempt then fails`() {
        val proc = GlassesProcess(wish, scope)
        proc.glasses.connect()
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.glasses.forget()
        proc.live().setState(GlassesTextState.ERROR)
        assertEquals(0, proc.timer.live)
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects())
        assertFalse(wish.wanted)
    }

    @Test
    fun `cancel while an attempt runs clears the wish and the released adapter starts nothing`() {
        val proc = GlassesProcess(wish, scope)
        proc.glasses.connect()
        proc.live().setState(GlassesTextState.CONNECTING)
        val old = proc.live()
        proc.glasses.cancel()
        assertFalse(wish.wanted)
        old.setState(GlassesTextState.ERROR)
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects(), "only the user's own connect")
        assertEquals(0, proc.timer.live)
        proc.glasses.connect()
        assertEquals(2, proc.connects(), "a new Connect after Cancel works and watches again")
        assertTrue(wish.wanted)
    }

    @Test
    fun `stop during a pending attempt of the controller cancels it and the next open resumes`() {
        val proc = GlassesProcess(wish, scope)
        wish.wanted = true
        val session = proc.controller()
        session.open()
        proc.live().setState(GlassesTextState.ERROR)
        proc.timer.advance(1_999)
        session.close()
        assertEquals(0, proc.timer.live)
        proc.timer.advance(3_600_000)
        assertEquals(1, proc.connects())
        assertTrue(wish.wanted, "Stop keeps the wish")
        session.open()
        assertEquals(2, proc.connects())
        assertEquals(2, proc.adapters.size, "Stop released the adapter, the open built a new one")
        session.close()
    }

    @Test
    fun `a Connect while already connected or connecting is not followed by a second attempt`() {
        val proc = GlassesProcess(wish, scope)
        proc.glasses.connect()
        proc.live().setState(GlassesTextState.CONNECTED)
        proc.glasses.connect()
        proc.timer.advance(3_600_000)
        assertEquals(2, proc.connects(), "the two taps and no timer attempt")
        proc.live().setState(GlassesTextState.DISCONNECTED)
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.glasses.connect()
        proc.timer.advance(3_600_000)
        assertEquals(3, proc.connects())
        assertEquals(1, proc.timer.peak)
    }

    @Test
    fun `a drop and failed attempts run the 2 6 10 10 second chain through the glasses wrapper`() {
        val proc = GlassesProcess(wish, scope)
        proc.glasses.connect()
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.live().setState(GlassesTextState.CONNECTED)
        proc.live().setState(GlassesTextState.DISCONNECTED)
        listOf(2_000L, 6_000L, 10_000L, 10_000L).forEachIndexed { i, wait ->
            assertEquals(wait, proc.timer.nextIn(), "wait ${i + 1}")
            proc.timer.advance(wait)
            assertEquals(2 + i, proc.connects())
            proc.live().setState(GlassesTextState.CONNECTING)
            proc.live().setState(GlassesTextState.ERROR)
        }
        assertEquals(1, proc.adapters.size, "the retries reuse the adapter")
    }

    @Test
    fun `stop while connected then open builds a new adapter and connects`() {
        val proc = GlassesProcess(wish, scope)
        wish.wanted = true
        val session = proc.controller()
        session.open()
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.live().setState(GlassesTextState.CONNECTED)
        session.close()
        session.open()
        assertEquals(2, proc.adapters.size)
        assertEquals(2, proc.connects())
        session.close()
    }

    @Test
    fun `stop while connecting then open builds a new adapter and connects`() {
        val proc = GlassesProcess(wish, scope)
        wish.wanted = true
        val session = proc.controller()
        session.open()
        proc.live().setState(GlassesTextState.CONNECTING)
        session.close()
        session.open()
        assertEquals(2, proc.adapters.size)
        assertEquals(2, proc.connects())
        session.close()
    }

    @Test
    fun `an adapter that cannot be built is a failed attempt, shown as error, and the next timer is armed`() {
        val timer = CountingTimer()
        var built = 0
        lateinit var glasses: ProtoGlasses
        val policy = GlassesReconnect({ timer.now }, timer, wish) { glasses.attempt() }
        val factory = { if (built++ == 0) error("driver field missing") else FakeGlassesText { timer.now } }
        glasses = ProtoGlasses(factory, scope, policy)
        wish.wanted = true
        glasses.resume()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        assertEquals(1, timer.live, "the retry is armed")
        timer.advance(2_000)
        assertEquals(2, built, "the next attempt builds the adapter again")
    }
}
