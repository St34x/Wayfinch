// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val reasons = listOf("not_configured", "cap_reached", "rate_limited", "provider_error")

/** Every closed `refused.reason` of a token answer, `rate_limited` included, through the phone's codec. */
class CodecVoiceRefusalReasonTest {
    private val refusedText = fixtureText("valid", "voice.token-refused.json")

    private fun withReason(reason: String): String {
        check("\"not_configured\"" in refusedText) { "the fixture no longer refuses with not_configured" }
        return refusedText.replace("\"not_configured\"", "\"$reason\"")
    }

    @Test
    fun `each closed refusal reason is accepted from the server`() {
        for (reason in reasons) {
            assertTrue(inspect(withReason(reason), Direction.S2D) is CodecResult.Ok, reason)
        }
    }

    @Test
    fun `a reason outside the closed list or in another case is refused`() {
        for (reason in listOf("Rate_Limited", "rate-limited", "rate_limited ", "", "too_many_requests", "revoked")) {
            assertTrue(inspect(withReason(reason), Direction.S2D) is CodecResult.Refused, reason)
        }
    }
}
