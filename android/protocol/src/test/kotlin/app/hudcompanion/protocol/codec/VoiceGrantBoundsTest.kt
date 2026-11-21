// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val DELAY = "\"maxEndpointDelayMs\": 1500"

private fun grantWithDelay(delay: String): String {
    val text = fixtureText("valid", "voice.token.json")
    check(DELAY in text) { "the fixture no longer carries the endpoint delay" }
    return text.replace(DELAY, "\"maxEndpointDelayMs\": $delay")
}

/** The provider's end-of-utterance delay in a grant is 500 to 3000 ms (the operator's cap of 2026-11-15). */
class VoiceGrantBoundsTest {
    @Test
    fun `an endpoint delay from 500 to 3000 is accepted`() {
        for (delay in listOf("500", "1500", "2000", "3000")) {
            assertTrue(decodeIncoming(grantWithDelay(delay)) is CodecResult.Ok, delay)
        }
    }

    @Test
    fun `an endpoint delay above 3000 or below 500 is refused as an invalid frame`() {
        for (delay in listOf("3001", "3500", "5000", "5001", "499", "0", "-1")) {
            val result = inspect(grantWithDelay(delay), Direction.S2D)
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(result).code, delay)
        }
    }
}
