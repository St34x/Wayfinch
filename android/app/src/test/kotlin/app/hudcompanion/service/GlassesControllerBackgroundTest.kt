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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Spec B-35 at the controller: the user's Connect and the app opened drop the adapter that holds a background connect
 * of the waiting mode (it has no time limit, so it would never end by itself) and dial direct on a new adapter.
 */
class GlassesControllerBackgroundTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val timer = ManualTimer()
    private val adapters = mutableListOf<FakeGlassesText>()
    private var background = false
    private lateinit var glasses: GlassesController
    private val policy =
        GlassesReconnect({ timer.now }, timer, MemoryWish(true)) { glasses.attempt() }.also {
            it.background = { on -> background = on }
        }

    init {
        glasses = GlassesController({ FakeGlassesText().also { adapters += it } }, scope, policy)
    }

    @AfterEach
    fun close() = scope.cancel()

    private fun connects(adapter: FakeGlassesText) = adapter.calls.count { it.kind == FakeGlassesText.Kind.CONNECT }

    /** Failed direct attempts until the policy waits, then its background connect in flight. */
    private fun backgroundInFlight(): FakeGlassesText {
        glasses.resume()
        while (!policy.waitingForGlasses) {
            adapters.last().setState(GlassesTextState.CONNECTING)
            adapters.last().setState(GlassesTextState.ERROR)
            timer.advance(checkNotNull(policy.nextDelayMs.value))
        }
        assertTrue(background, "the attempt after 10 min is a background connect")
        return adapters.last().also { it.setState(GlassesTextState.CONNECTING) }
    }

    @Test
    fun `the user's Connect drops the background connect and dials direct on a new adapter`() {
        val old = backgroundInFlight()
        glasses.connect()
        assertTrue(old.calls.any { it.kind == FakeGlassesText.Kind.RELEASE }, "the background connect is dropped")
        val next = adapters.last()
        assertTrue(next !== old)
        assertEquals(1, connects(next))
        assertFalse(background, "direct")
    }

    @Test
    fun `the app opened drops the background connect and dials direct on a new adapter`() {
        val old = backgroundInFlight()
        glasses.resume()
        assertTrue(old.calls.any { it.kind == FakeGlassesText.Kind.RELEASE })
        val next = adapters.last()
        assertTrue(next !== old)
        assertEquals(1, connects(next), "one direct attempt on the new adapter")
        assertFalse(background)
    }

    @Test
    fun `a Connect during a direct attempt keeps the adapter`() {
        glasses.resume()
        adapters.last().setState(GlassesTextState.CONNECTING)
        val count = adapters.size
        glasses.connect()
        assertEquals(count, adapters.size, "planted check: only a background connect is replaced")
    }
}
