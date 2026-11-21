// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.GlassesReconnect
import app.hudcompanion.service.ManualTimer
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

/** T1.344: the reconnect policy behind [ProtoGlasses] and [ProtoController], on [FakeGlassesText] and a fake clock. */
class ProtoGlassesReconnectTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val timer = ManualTimer()
    private val adapters = mutableListOf<FakeGlassesText>()
    private val wish = MemoryWish()
    private lateinit var glasses: ProtoGlasses

    init {
        val policy = GlassesReconnect({ timer.now }, timer, wish) { glasses.attempt() }
        glasses = ProtoGlasses({ FakeGlassesText { timer.now }.also { adapters += it } }, scope, policy)
    }

    @AfterEach
    fun close() = scope.cancel()

    private fun connects() = adapters.sumOf { a -> a.calls.count { it.kind == FakeGlassesText.Kind.CONNECT } }

    private fun live() = adapters.last()

    @Test
    fun `a drop shows reconnecting and then up again after 2 seconds`() {
        glasses.connect()
        live().setState(GlassesTextState.CONNECTING)
        live().setState(GlassesTextState.CONNECTED)
        live().setState(GlassesTextState.DISCONNECTED)
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        assertEquals(1, connects())
        timer.advance(2_000)
        assertEquals(2, connects(), "the policy's attempt is a connect of the same adapter")
        assertEquals(1, adapters.size)
        live().setState(GlassesTextState.CONNECTING)
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        live().setState(GlassesTextState.CONNECTED)
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        timer.advance(600_000)
        assertEquals(2, connects())
    }

    @Test
    fun `cancel and forget give up and nothing retries after them`() {
        glasses.connect()
        live().setState(GlassesTextState.ERROR)
        assertEquals(1, timer.armed)
        glasses.cancel()
        assertFalse(wish.wanted)
        timer.advance(600_000)
        assertEquals(1, connects(), "cancel: no retry")
        glasses.connect()
        live().setState(GlassesTextState.ERROR)
        glasses.forget()
        timer.advance(600_000)
        assertEquals(2, connects(), "forget: no retry")
        assertEquals(0, timer.armed)
    }

    @Test
    fun `release stops the retries, keeps the wish and the next resume connects a new adapter`() {
        glasses.connect()
        live().setState(GlassesTextState.ERROR)
        glasses.release()
        timer.advance(600_000)
        assertEquals(1, connects(), "stopped: no retry")
        assertTrue(wish.wanted)
        glasses.resume()
        assertEquals(2, adapters.size)
        assertEquals(2, connects())
    }

    @Test
    fun `after a restart of the process the resume of the session connects the wished glasses`() {
        wish.wanted = true
        assertEquals(0, adapters.size)
        glasses.resume()
        assertEquals(1, connects())
        live().setState(GlassesTextState.ERROR)
        timer.advance(2_000)
        assertEquals(2, connects())
    }

    @Test
    fun `the session of the controller resumes the glasses and its stop ends the retries`() {
        val link = FakeProtoLink()
        val dispatchers = ProtoDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined)
        val controller = ProtoController(link, glasses, dispatchers)
        wish.wanted = true
        controller.open()
        assertEquals(1, connects(), "the open of the session connects the glasses")
        live().setState(GlassesTextState.ERROR)
        controller.close()
        timer.advance(600_000)
        assertEquals(1, connects(), "Stop: no retry")
        controller.open()
        assertEquals(2, connects(), "the next open connects again")
        controller.close()
    }

    @Test
    fun `a session that is not wished leaves the glasses alone`() {
        val controller =
            ProtoController(FakeProtoLink(), glasses, ProtoDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined))
        controller.open()
        assertEquals(0, adapters.size)
        assertEquals(0, connects())
        controller.close()
    }
}
