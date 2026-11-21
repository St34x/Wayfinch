// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The shade reads the policy's attempt count: a CONNECTING after a failed attempt says Waiting for glasses, not
 * Connecting (operator 2026-11-15), through the one status call the link notification uses.
 */
class PolicyStatusTest {
    @Test
    fun `the retry after a failed attempt reads Waiting for glasses, the user's own first connect reads Connecting`() {
        val rig = ReconnectRig(wished = true)
        val policy = rig.policy
        policy.connectRequested()
        rig.state(GlassesTextState.CONNECTING)
        val first = policyStatus(GlassesTextState.CONNECTING, null, null, policy)
        assertEquals(GlassesStatus(GlassesWord.CONNECTING), first, "the first connect")
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(2_000)
        rig.state(GlassesTextState.CONNECTING)
        assertTrue(policy.attemptNumber > 0, "the retry counts as an attempt")
        val retry = policyStatus(GlassesTextState.CONNECTING, null, null, policy)
        assertEquals(GlassesStatus(GlassesWord.WAITING), retry, "the retry")
    }

    @Test
    fun `the link notification's status collector goes through policyStatus with the policy itself`() {
        val owner = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/GlassesOwner.kt").readText()
        assertTrue("withCause(policyStatus(state, hint, delay, reconnect), after)" in owner, "reportStatus wiring")
        assertTrue("glassesStatus(" !in owner, "a direct glassesStatus call would drop the attempt count")
    }
}
