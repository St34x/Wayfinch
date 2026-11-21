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
 * The time limit of CONNECTING (setting `link.connecting_limit_s`, default 40 s): a direct attempt that is still
 * CONNECTING when it runs out is dropped with its adapter, and the retry ladder goes on as after a failed attempt; an
 * attempt that moves on in time, a background connect of the waiting mode and a limit of 0 (off) are left alone.
 */
class ConnectingLimitTest {
    private val rig = ReconnectRig(wished = true)
    private var stuck = 0

    init {
        rig.policy.connectingLimitMs = { LIMIT_MS }
        rig.policy.stuck = { stuck++ }
    }

    @Test
    fun `a direct attempt still CONNECTING at the limit is dropped once, with one log line`() {
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.timer.advance(LIMIT_MS - 1)
        assertEquals(0, stuck, "not a millisecond early")
        rig.timer.advance(1)
        assertEquals(1, stuck)
        assertTrue(GlassesLines.recent().last().startsWith(GlassesReconnect.CONNECTING_LIMIT_LINE))
        rig.timer.advance(24 * 3_600_000L)
        assertEquals(1, stuck, "one drop per CONNECTING")
    }

    @Test
    fun `an attempt that moves on before the limit is never dropped`() {
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.timer.advance(LIMIT_MS - 1)
        rig.state(GlassesTextState.CONNECTED)
        rig.timer.advance(3_600_000L)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.timer.advance(1)
        assertEquals(0, stuck)
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(LIMIT_MS)
        assertEquals(0, stuck, "a failed attempt is the ladder's, not the limit's")
    }

    @Test
    fun `a background connect of the waiting mode keeps no limit, and a limit of 0 or none is off`() {
        rig.policy.sessionOpened()
        while (!rig.policy.waitingForGlasses) {
            rig.failedAttempt()
            rig.timer.advance(checkNotNull(rig.policy.nextDelayMs.value))
        }
        rig.state(GlassesTextState.CONNECTING)
        assertTrue(rig.policy.inBackground)
        rig.timer.advance(24 * 3_600_000L)
        assertEquals(0, stuck, "spec B-34: no time limit on the background connect")
        for (off in listOf<Long?>(0L, null)) {
            val other = ReconnectRig(wished = true)
            other.policy.connectingLimitMs = { off }
            other.policy.stuck = { stuck++ }
            other.policy.sessionOpened()
            other.state(GlassesTextState.CONNECTING)
            other.timer.advance(24 * 3_600_000L)
            assertEquals(0, other.timer.armed, "limit $off: nothing armed")
        }
        assertEquals(0, stuck)
    }

    @Test
    fun `at the controller the stuck adapter is released and the ladder dials a new one after 2 s`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val timer = ManualTimer()
        val adapters = mutableListOf<FakeGlassesText>()
        lateinit var glasses: GlassesController
        val policy = GlassesReconnect({ timer.now }, timer, MemoryWish(true)) { glasses.attempt() }
        policy.connectingLimitMs = { LIMIT_MS }
        policy.stuck = { glasses.dropStuck() }
        glasses = GlassesController({ FakeGlassesText().also { adapters += it } }, scope, policy)
        try {
            glasses.resume()
            val old = adapters.single()
            old.setState(GlassesTextState.CONNECTING)
            assertEquals(1, timer.armed, "while CONNECTING only the limit is pending")
            timer.advance(LIMIT_MS)
            assertTrue(old.calls.any { it.kind == FakeGlassesText.Kind.RELEASE }, "the stuck attempt is dropped")
            assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
            assertEquals(2_000L, policy.nextDelayMs.value, "the ladder's next wait, as after a failed attempt")
            assertEquals(1, timer.armed, "one timer: the retry")
            timer.advance(2_000)
            val next = adapters.last()
            assertTrue(next !== old)
            assertEquals(1, next.calls.count { it.kind == FakeGlassesText.Kind.CONNECT }, "a direct attempt again")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a drop that finds the attempt moved on does nothing`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val adapters = mutableListOf<FakeGlassesText>()
        val glasses = GlassesController({ FakeGlassesText().also { adapters += it } }, scope, rig.policy)
        try {
            glasses.attempt()
            adapters.single().setState(GlassesTextState.CONNECTED)
            glasses.dropStuck()
            assertEquals(1, adapters.size, "a connected adapter stays")
            assertTrue(adapters.single().calls.none { it.kind == FakeGlassesText.Kind.RELEASE })
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        private const val LIMIT_MS = 40_000L
    }
}
