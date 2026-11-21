// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Base F4 #1 (the operator's APK 5336 log of 2026-11-16: 10 min of failed retries with one arm kept, then 27 min of
 * waiting; the link came back 11 s after both arms were closed): the waiting for the glasses starts on a new adapter,
 * so the arm kept from the last link is closed and the background connect dials both arms.
 */
class GlassesWaitingFreshTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val timer = ManualTimer()
    private val adapters = mutableListOf<FakeGlassesText>()
    private var background = false
    private var fresh = 0
    private lateinit var glasses: GlassesController
    private val policy =
        GlassesReconnect({ timer.now }, timer, MemoryWish(true)) { glasses.attempt() }.also {
            it.background = { on -> background = on }
            it.fresh = {
                fresh++
                glasses.freshStart()
            }
        }

    init {
        glasses = GlassesController({ FakeGlassesText().also { adapters += it } }, scope, policy)
    }

    @AfterEach
    fun close() = scope.cancel()

    private fun released(adapter: FakeGlassesText) = adapter.calls.any { it.kind == FakeGlassesText.Kind.RELEASE }

    private fun connects(adapter: FakeGlassesText) = adapter.calls.count { it.kind == FakeGlassesText.Kind.CONNECT }

    @Test
    fun `the first background connect of a waiting stretch runs on a new adapter, once per stretch`() {
        glasses.resume()
        val direct = adapters.single()
        while (!background) {
            adapters.last().setState(GlassesTextState.CONNECTING)
            adapters.last().setState(GlassesTextState.ERROR)
            timer.advance(checkNotNull(policy.nextDelayMs.value))
        }
        assertEquals(1, fresh)
        assertTrue(released(direct), "the adapter of the direct attempts (and its kept arm) is closed")
        val waiting = adapters.last()
        assertTrue(waiting !== direct)
        assertEquals(1, connects(waiting), "the background connect runs on the new adapter")
        waiting.setState(GlassesTextState.CONNECTING)
        waiting.setState(GlassesTextState.ERROR) // the background connect itself failed
        timer.advance(checkNotNull(policy.nextDelayMs.value))
        assertEquals(1, fresh, "the same stretch: no second new adapter")
        assertEquals(2, connects(waiting))
        waiting.setState(GlassesTextState.CONNECTING)
        waiting.setState(GlassesTextState.CONNECTED)
        waiting.setState(GlassesTextState.DISCONNECTED)
        assertEquals(1, fresh, "a link ends the stretch; the next one starts after 10 min again")
    }

    @Test
    fun `a fresh start with no adapter yet builds nothing`() {
        glasses.freshStart()
        assertEquals(0, adapters.size)
    }
}
