// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.393 security negatives (acceptance S0-6, INV-1, INV-2, UX-LINK-27): no failure class is a revocation signal.
 * Every class, decided by the real [LinkStates] over the real revocation sequence, backs off with nothing run: no
 * revoked flag, no wipe hook, no stop. Planted negative: deciding [LinkHop.UNVERIFIED] as `REVOKED` turns this red.
 */
class FailureClassesNeverRevokeTest {
    private fun everyClass(): List<Pair<String, LinkEvent>> =
        listOf(
            "dns" to LinkEvent.Unreached(LinkHop.DNS),
            "unverified" to LinkEvent.Unreached(LinkHop.UNVERIFIED),
            "unreachable" to LinkEvent.Lost,
            "busy 429" to upgrade(HTTP_TOO_MANY),
            "busy 503" to upgrade(HTTP_UNAVAILABLE, retryAfter = "5"),
            "elsewhere" to LinkEvent.Closed(CLOSE_REPLACED),
            "close 1011" to LinkEvent.Closed(CLOSE_ERROR),
        ) + unmarked403()

    @Test
    fun `no failure class revokes, runs a hook or ends the backoff`() {
        everyClass().forEach { (name, event) ->
            val f = StateFixture()
            val decision = f.states.on(event)
            assertFalse(decision.revoked, name)
            assertNotEquals(LinkState.REVOKED, decision.state, name)
            assertTrue(decision.next is Next.Backoff, "$name: ${decision.next}")
            assertTrue(f.nothingRan(), "$name: the sequence or a wipe hook ran")
        }
    }

    @Test
    fun `thirty unmarked 403 in a row keep backing off with nothing run - the refused run is a label only`() {
        val f = StateFixture()
        repeat(RUNS) {
            unmarked403().forEach { (name, event) ->
                assertEquals(LinkDecision(LinkState.ACCESS_DENIED, Next.Backoff()), f.states.on(event), name)
            }
        }
        assertTrue(f.nothingRan(), "an unmarked 403 run reached the sequence")
        assertTrue(f.states.mayConnect(), "the run stopped the attempts")
    }

    private companion object {
        const val RUNS = 30
        const val CLOSE_REPLACED = 4409
        const val CLOSE_ERROR = 1011
        const val HTTP_TOO_MANY = 429
        const val HTTP_UNAVAILABLE = 503
    }
}
