// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.core.revoke.RevocationStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The real-classifier wiring test (2026-10-23 note under T1.24): the real `RevocationMarker` (through [LinkEvents]
 * and [LinkCodes]), the real `RevocationSequence` and a counting hook. The SAT-PL-73 non-signal table runs nothing;
 * then an unmarked `403` runs nothing and a marked `403` runs the sequence once (T1.24 line (k)).
 */
class RevocationWiringTest {
    private fun nonSignals(): List<Pair<String, LinkEvent>> =
        listOf(1000, 1001, 1008, 1009, 1011, 1013, 4400, 4401, 4409, 4410)
            .map { "close $it" to LinkEvent.Closed(it) } +
            listOf(401, 429, 503).map { "HTTP $it" to upgrade(it, MARKED) } +
            listOf("lost" to LinkEvent.Lost) +
            unmarked403()

    @Test
    fun `SAT-PL-73 non-signals run no hook, then unmarked then marked 403 runs the sequence once`() {
        val f = StateFixture()
        nonSignals().forEach { (name, event) ->
            f.states.onConnected()
            f.states.on(event)
            assertTrue(f.nothingRan(), name)
        }
        f.states.on(upgrade(403, """{"error":"forbidden"}"""))
        assertTrue(f.nothingRan(), "unmarked 403")
        assertEquals(LinkState.ACCESS_DENIED, f.states.state)
        f.states.on(upgrade(403, MARKED))
        assertEquals(1, f.sequence.runCount, "marked 403")
        assertEquals(1, f.hookRuns.get(), "marked 403")
        assertTrue(f.flag.isSet(), "flag persisted by step 0")
        assertEquals(LinkState.REVOKED, f.states.state)
    }

    @Test
    fun `the sequence has run when the state turns revoked`() {
        val f = StateFixture()
        var stateSeenByHook: LinkState? = null
        f.sequence.register(RevocationStep.STOP_SENDING) {
            stateSeenByHook = f.states.state
        }
        f.states.on(LinkEvent.Closed(4403))
        assertEquals(LinkState.NO_CONNECTION, stateSeenByHook, "the hook ran before the state change")
        assertEquals(LinkState.REVOKED, f.states.state)
    }
}
