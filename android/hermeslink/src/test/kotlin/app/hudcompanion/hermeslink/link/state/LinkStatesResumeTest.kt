// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.core.revoke.RevocationStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Duration

/** T1.24h: the start re-run through [LinkStates] (SEC N-9) and `holdLeft()` (REV SF-12). */
class LinkStatesResumeTest {
    @Test
    fun `N-9 the start re-run holds revoking for its hooks and ends in REVOKED`() {
        val f = StateFixture()
        val seen = mutableListOf<Boolean>()
        f.sequence.register(RevocationStep.STOP_SENDING) { seen.add(f.states.mayConnect()) }
        assertNotNull(f.states.resumeAtStart { f.sequence.run() })
        assertEquals(listOf(false), seen)
        assertEquals(LinkState.REVOKED, f.states.state)
        assertNotNull(f.states.lastRevocation)
        assertFalse(f.states.mayConnect())
    }

    @Test
    fun `a start without a re-run keeps NO_CONNECTION`() {
        val f = StateFixture()
        assertNull(f.states.resumeAtStart { null })
        assertEquals(LinkState.NO_CONNECTION, f.states.state)
    }

    @Test
    fun `holdLeft is the rest of a 4409 hold and zero without one`() {
        val f = StateFixture()
        assertEquals(Duration.ZERO, f.states.holdLeft())
        f.states.on(LinkEvent.Closed(CLOSE_REPLACED))
        f.advance(STEP_S)
        assertEquals(Duration.ofSeconds(HOLD_S - STEP_S), f.states.holdLeft())
        f.advance(HOLD_S)
        assertEquals(Duration.ZERO, f.states.holdLeft())
    }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val HOLD_S = 60L
        const val STEP_S = 25L
    }
}
