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

/** T1.372 QA, the user's view: what the operator sees and what the glasses do after a tap on "Forget glasses". */
class ForgetGlassesUserPathTest {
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

    private fun framesSent() =
        proc.adapters.sumOf { a -> a.calls.count { it.kind == Kind.SHOW_TEXT || it.kind == Kind.CLEAR } }

    private fun waitMinutes(seconds: Int) = repeat(seconds) { proc.timer.advance(1_000) }

    @Test
    fun `tap Forget while connected - disconnected within 2 s, no frame after it, screen line changed`() {
        connected()
        val old = proc.live()
        val before = old.calls.size
        session.forgetGlasses()
        proc.timer.advance(2_000)
        assertEquals(listOf(Kind.CONNECT, Kind.FORGET, Kind.RELEASE), kinds(old))
        assertEquals(GlassesTextState.DISCONNECTED, session.ui.value.glasses)
        assertTrue(session.ui.value.glassesForgotten, "the screen line changes to 'none saved'")
        proc.glasses.show("an answer after the forget")
        proc.glasses.clear()
        assertEquals(0, framesSent(), "a frame went to the glasses after the forget")
        assertEquals(before + 2, old.calls.size, "the old adapter is asked nothing but forget and release")
    }

    @Test
    fun `no reconnect for 130 s after Forget`() {
        connected()
        session.forgetGlasses()
        waitMinutes(130)
        assertEquals(1, proc.connects(), "connect attempts after the forget")
        assertEquals(0, proc.timer.live)
        assertFalse(wish.wanted)
    }

    @Test
    fun `restart after Forget - the new process does not connect and the wish is still off`() {
        connected()
        session.forgetGlasses()
        val restart = GlassesProcess(wish, scope) // a new process over the same stored wish
        val again = restart.controller()
        again.open()
        restart.timer.advance(130_000)
        assertEquals(0, restart.connects(), "the restarted process connected")
        assertEquals(GlassesTextState.DISCONNECTED, again.ui.value.glasses)
        assertFalse(wish.wanted)
        assertEquals(0, restart.timer.live)
    }

    @Test
    fun `Connect after Forget scans fresh on a new adapter, shows text there, and the old adapter stays silent`() {
        connected()
        val old = proc.live()
        session.forgetGlasses()
        session.connectGlasses()
        assertEquals(2, proc.adapters.size)
        assertEquals(1, proc.adapters[1].calls.count { it.kind == Kind.CONNECT })
        proc.live().setState(GlassesTextState.CONNECTING)
        proc.live().setState(GlassesTextState.CONNECTED)
        proc.glasses.show("hello")
        assertEquals(1, proc.adapters[1].calls.count { it.kind == Kind.SHOW_TEXT })
        assertEquals(0, old.calls.count { it.kind == Kind.SHOW_TEXT })
        assertFalse(session.ui.value.glassesForgotten)
        assertEquals(GlassesTextState.CONNECTED, session.ui.value.glasses)
    }

    @Test
    fun `late events of the forgotten adapter change nothing on the screen`() {
        session.open()
        session.connectGlasses()
        val old = proc.live()
        old.setState(GlassesTextState.CONNECTING)
        session.forgetGlasses()
        old.setState(GlassesTextState.CONNECTED) // a late connect result of the abandoned attempt
        assertEquals(GlassesTextState.DISCONNECTED, session.ui.value.glasses)
        proc.glasses.show("late")
        assertEquals(0, framesSent())
        waitMinutes(130)
        assertEquals(1, proc.connects())
    }

    @Test
    fun `double tap on Forget releases each adapter once, leaves one idle adapter and no timer`() {
        connected()
        session.forgetGlasses()
        session.forgetGlasses()
        proc.adapters.dropLast(1).forEachIndexed { i, a ->
            assertEquals(1, a.calls.count { it.kind == Kind.RELEASE }, "adapter $i released once: ${kinds(a)}")
        }
        assertEquals(GlassesTextState.DISCONNECTED, session.ui.value.glasses)
        assertTrue(session.ui.value.glassesForgotten)
        assertFalse(session.ui.value.forgetFailed)
        waitMinutes(130)
        assertEquals(1, proc.connects())
        assertEquals(0, proc.timer.live)
        assertTrue(proc.adapters.size <= 3, "adapters built: ${proc.adapters.size}")
    }

    @Test
    fun `Forget then Stop link then Start link - the glasses stay forgotten`() {
        connected()
        session.forgetGlasses()
        session.close() // Stop link
        session.open() // Start link
        waitMinutes(130)
        assertEquals(1, proc.connects(), "the link start reconnected forgotten glasses")
        assertEquals(GlassesTextState.DISCONNECTED, session.ui.value.glasses)
        assertTrue(session.ui.value.glassesForgotten)
        assertFalse(wish.wanted)
    }

    @Test
    fun `Stop link then Forget then Start link - the glasses stay forgotten`() {
        connected()
        session.close()
        session.forgetGlasses()
        session.open()
        waitMinutes(130)
        assertEquals(1, proc.connects())
        assertFalse(wish.wanted)
        assertTrue(session.ui.value.glassesForgotten)
    }

    @Test
    fun `Forget after an error with a retry pending, then 130 s - no attempt`() {
        session.open()
        session.connectGlasses()
        proc.live().setState(GlassesTextState.ERROR)
        session.forgetGlasses()
        waitMinutes(130)
        assertEquals(1, proc.connects())
    }
}
