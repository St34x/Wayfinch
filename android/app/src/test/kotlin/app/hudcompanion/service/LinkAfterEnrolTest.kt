// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.enroll.EnrolRun
import app.hudcompanion.enroll.EnrolScreenState
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * T1.345 fix before merge (operator 2026-11-03): the link is ON by default after a successful phone enrolment. The
 * rule is the pure [linkOnAfterEnrol]; the attempts here are real [EnrolRun]s with a scripted starter, so the state the
 * service reads when the attempt ends is the one the screen shows.
 */
class LinkAfterEnrolTest {
    private class Wish(
        override var wanted: Boolean = false,
    ) : LinkWishStore

    private class Scripted(
        private val answer: () -> EnrolResult,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            keyShown("F1NG 0000 0000 0001")
            return answer()
        }
    }

    private fun parsed(): EnrolmentPayload.Parsed {
        val pin = "sha256/" + Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { 7 })
        val json = """{"version":1,"url":"https://hermes.example","code":"T1345CodeAbCdEfGhIjKlM","pins":["$pin"]}"""
        val link = "wayfinch://enroll#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        return checkNotNull(EnrolmentPayload.parse(link) as? EnrolmentPayload.Parsed) { "the test link did not parse" }
    }

    private fun ended(answer: () -> EnrolResult): EnrolScreenState {
        val run = EnrolRun()
        run.execute(Scripted(answer), parsed())
        return run.state
    }

    @Test
    fun `a stored enrolment sets the wish and asks to open the link`() {
        val wish = Wish()
        val state = ended { EnrolResult.Stored("dev-1") }
        assertTrue(state is EnrolScreenState.Success, "$state")
        assertTrue(linkOnAfterEnrol(state, wish))
        assertTrue(wish.wanted)
    }

    @Test
    fun `an enrolment that did not store leaves the wish as it was`() {
        val answers: List<() -> EnrolResult> =
            listOf(
                { EnrolResult.Failed },
                { EnrolResult.NotUsable },
                { EnrolResult.AskNewLink },
                { error("the starter threw") },
            )
        answers.forEach { answer ->
            val state = ended(answer)
            assertFalse(state is EnrolScreenState.Success, "$state")
            val off = Wish(wanted = false)
            assertFalse(linkOnAfterEnrol(state, off), "$state")
            assertFalse(off.wanted, "$state set the wish")
            val on = Wish(wanted = true)
            assertFalse(linkOnAfterEnrol(state, on), "$state")
            assertTrue(on.wanted, "$state cleared the wish")
        }
    }

    @Test
    fun `no other screen state turns the link on`() {
        val parsed = parsed()
        val states =
            listOf(
                EnrolScreenState.Waiting(null),
                EnrolScreenState.Waiting("F1NG"),
                EnrolScreenState.ConfirmHost(parsed, ready = true),
                EnrolScreenState.ReEnrolConfirm(parsed),
                EnrolScreenState.Input(ready = true),
                EnrolScreenState.Busy,
                EnrolScreenState.Failed,
                EnrolScreenState.StartupFailed,
            )
        states.forEach {
            val wish = Wish()
            assertFalse(linkOnAfterEnrol(it, wish), "$it")
            assertFalse(wish.wanted, "$it set the wish")
        }
    }

    @Test
    fun `a switch that was turned off is turned on again by a new enrolment only`() {
        val wish = Wish(wanted = false) // the user switched the link off in Settings
        assertFalse(linkOnAfterEnrol(EnrolScreenState.AttemptFailed, wish)) // a failed re-enrolment changes nothing
        assertFalse(wish.wanted)
        assertTrue(linkOnAfterEnrol(EnrolScreenState.Success("dev-2", "F1NG"), wish)) // a stored one is a new default
        assertEquals(true, wish.wanted)
    }

    private companion object {
        const val PIN_BYTES = 32
    }
}
