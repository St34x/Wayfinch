// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Spec B-36: the notification's waiting word is read again when the 10-min mark passes, by a timer of its own and not
 * only on a state event: in APK 5158 the state stayed CONNECTING with no event for 48 min and the mark never showed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WaitingMarkTest {
    private val mark = GlassesBackoff.WAITING_AFTER_MS

    /** The policy on the test clock and the flags its [GlassesReconnect.waiting] gave so far. */
    private fun TestScope.policy(seen: MutableList<Boolean>): GlassesReconnect {
        val policy = GlassesReconnect({ testScheduler.currentTime }, ManualTimer(), MemoryWish(true)) {}
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { policy.waiting.collect { seen += it } }
        return policy
    }

    @Test
    fun `a CONNECTING that never ends turns the waiting flag on at the 10-min mark of the drop, with no event`() =
        runTest {
            val seen = mutableListOf<Boolean>()
            val policy = policy(seen)
            policy.sessionOpened()
            policy.onState(GlassesTextState.CONNECTED)
            policy.onState(GlassesTextState.DISCONNECTED) // the arm drop: the 10 min start here
            advanceTimeBy(51_000)
            policy.onState(GlassesTextState.CONNECTING) // the stuck attempt: the last event
            advanceTimeBy(mark - 51_000 - 1)
            runCurrent()
            assertEquals(listOf(false), seen, "not before the mark")
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf(false, true), seen, "at the mark, by the timer alone")
        }

    @Test
    fun `a link back before the mark cancels it, and the next drop starts a new 10 min`() =
        runTest {
            val seen = mutableListOf<Boolean>()
            val policy = policy(seen)
            policy.sessionOpened()
            policy.onState(GlassesTextState.ERROR)
            advanceTimeBy(5 * 60_000L)
            policy.onState(GlassesTextState.CONNECTED)
            advanceTimeBy(60 * 60_000L)
            runCurrent()
            assertEquals(listOf(false), seen, "up again: no mark")
            policy.onState(GlassesTextState.DISCONNECTED)
            advanceTimeBy(mark)
            runCurrent()
            assertEquals(listOf(false, true), seen, "10 min after the new drop")
            policy.connectRequested()
            runCurrent()
            assertEquals(listOf(false, true, false), seen, "the user's Connect starts the 10 min again")
        }
}
