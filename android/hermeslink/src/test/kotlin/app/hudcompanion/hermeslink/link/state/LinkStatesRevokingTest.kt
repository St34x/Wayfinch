// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.core.revoke.RevocationStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** T1.24h "Step-1 hooks and pre-revoke answers": a hook on the revoking thread never gets the pre-revoke answer. */
class LinkStatesRevokingTest {
    @Test
    fun `a step-1 hook reads mayConnect false while revoking from NO_CONNECTION`() {
        val f = StateFixture()
        val seen = mutableListOf<Boolean>()
        f.sequence.register(RevocationStep.STOP_SENDING) { seen.add(f.states.mayConnect()) }
        f.states.on(LinkEvent.Closed(CLOSE_REVOKED))
        assertEquals(listOf(false), seen)
        assertEquals(LinkState.REVOKED, f.states.state)
        assertFalse(f.states.mayConnect())
    }

    @Test
    fun `a step-1 hook reads tryAgain false while revoking from REENROL`() {
        val f = StateFixture()
        assertEquals(Next.WaitForTap, f.states.on(LinkEvent.Closed(CLOSE_UNAUTHORIZED)).next)
        val seen = mutableListOf<Boolean>()
        f.sequence.register(RevocationStep.STOP_SENDING) { seen.add(f.states.tryAgain()) }
        f.states.on(LinkEvent.Closed(CLOSE_REVOKED))
        assertEquals(listOf(false), seen)
        assertFalse(f.states.tryAgain())
    }

    private companion object {
        const val CLOSE_REVOKED = 4403
        const val CLOSE_UNAUTHORIZED = 4401
    }
}
