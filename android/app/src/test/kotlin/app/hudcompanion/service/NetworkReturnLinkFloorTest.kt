// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.376b (review T1.411 I-4): the deferred network ask lands after the link's own `retryNow()` floor, also when the
 * earlier ask took longer to reach the session worker than the deferred one. The link is modelled by its rule (a call
 * within [LINK_RETRY_FLOOR_MS] of the last accepted one is dropped; the floor starts when the call reaches it), on the
 * same clock as the asks. Planted negative: the trigger's floor equal to the link's (T1.374's 5 s) -> the deferred ask
 * is dropped -> the control row shows it.
 */
class NetworkReturnLinkFloorTest {
    /** The link's floor rule over the times its calls arrive. */
    private class LinkFloor {
        private var last: Long? = null
        val taken = mutableListOf<Long>()

        fun call(at: Long) {
            val before = last
            if (before != null && at < before + LINK_RETRY_FLOOR_MS) return
            last = at
            taken += at
        }
    }

    /** One flap: a return at 0 (its hop to the worker [firstHopMs]), a loss, a return at 1 s (deferred, hop 0). */
    private fun flap(
        floorMs: Long,
        firstHopMs: Long,
    ): List<Long> {
        val gate = NetworkReturn(floorMs)
        val link = LinkFloor()
        gate.reset(null)
        assertEquals(0L, gate.available(WIFI, 0))
        gate.asked(0)
        link.call(firstHopMs)
        gate.lost(WIFI)
        val delay = checkNotNull(gate.available(WIFI, RETURN_MS)) { "the second return asked nothing" }
        val due = RETURN_MS + delay
        gate.asked(due)
        link.call(due)
        return link.taken
    }

    @Test
    fun `the trigger's floor is above the link's`() {
        assertTrue(NetworkReturn.FLOOR_MS > LINK_RETRY_FLOOR_MS, "${NetworkReturn.FLOOR_MS}")
    }

    @Test
    fun `a deferred ask after a slow first hop still reaches the link past its floor`() {
        for (hop in listOf(0L, SLOW_HOP_MS, NetworkReturn.FLOOR_MS - LINK_RETRY_FLOOR_MS)) {
            assertEquals(2, flap(NetworkReturn.FLOOR_MS, hop).size, "first hop $hop ms: the deferred ask was dropped")
        }
    }

    @Test
    fun `control - with the link's own floor the same flap loses the deferred ask`() {
        assertEquals(1, flap(LINK_RETRY_FLOOR_MS, SLOW_HOP_MS).size)
    }

    private companion object {
        const val WIFI = 100L
        const val RETURN_MS = 1_000L
        const val SLOW_HOP_MS = 800L
    }
}
