// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.decodeEnvelope
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val GRANT = "voice.token.json"
private const val TOKEN_FIELD = "voice.token:grant.token"
private const val STT_MARKER = "TOKEN-MARKER-4f27-"

private fun tokenFrame(
    field: String,
    value: String,
): String = requireNotNull(frameWithField(field, JsonPrimitive(value))) { "no fixture carries $field" }.toString()

private fun fromServer(text: String): CodecResult<*> = inspect(text, Direction.S2D)

/** The voice-token frames (T1.164) through the phone's codec: directions, `seq`, the token as a secret, the bounds. */
class CodecVoiceFramesTest {
    @Test
    fun `the valid frames of the voice path pass in their own direction`() {
        val refusals = listOf("voice.token-refused-rate-limited.json", "voice.token-refused-session-used.json")
        for (file in listOf(GRANT, "voice.token-minimal.json", "voice.token-refused.json") + refusals) {
            assertTrue(decodeIncoming(fixtureText("valid", file)) is CodecResult.Ok, file)
        }
        for (file in listOf("voice.session.json", "voice.session-follow-up.json", "msg.in-stt.json")) {
            assertTrue(encodeOutgoing(decodeEnvelope(fixtureText("valid", file))) is CodecResult.Ok, file)
        }
    }

    @Test
    fun `the phone never sends a token answer and never accepts a session request`() {
        val token = fixtureText("valid", GRANT)
        assertRefused(RefusalCode.INVALID_SEQ, "type", inspect(token, Direction.D2S))
        assertRefused(RefusalCode.INVALID_SEQ, "type", encodeOutgoing(decodeEnvelope(token)))
        assertRefused(RefusalCode.INVALID_FRAME, "type", fromServer(fixtureText("valid", "voice.session.json")))
    }

    @Test
    fun `a token answer with a seq is refused`() {
        val text = fixtureText("valid", "voice.token-refused.json").replaceFirst("\"type\"", "\"seq\": 4, \"type\"")
        assertRefused(RefusalCode.INVALID_FRAME, "seq", fromServer(text))
    }

    @Test
    fun `exactly one of grant and refused`() {
        val both = fixtureText("invalid", "voice.token-grant-and-refused.json")
        val neither = fixtureText("invalid", "voice.token-neither.json")
        assertRefused(RefusalCode.INVALID_FRAME, "body", fromServer(both))
        assertRefused(RefusalCode.INVALID_FRAME, "body", fromServer(neither))
    }

    @Test
    fun `the token is accepted from 16 to 512 characters and refused outside`() {
        for (size in listOf(16, 512)) {
            assertTrue(fromServer(tokenFrame(TOKEN_FIELD, "a".repeat(size))) is CodecResult.Ok, "$size")
        }
        for (size in listOf(15, 513, 0)) {
            val result = fromServer(tokenFrame(TOKEN_FIELD, "a".repeat(size)))
            assertRefused(RefusalCode.INVALID_FRAME, "body.grant.token", result)
        }
        for (tail in listOf(" ", "\n", "\u2028", "é", "\"", "\\", "<")) {
            val result = fromServer(tokenFrame(TOKEN_FIELD, STT_MARKER + tail))
            assertRefused(RefusalCode.INVALID_FRAME, "body.grant.token", result)
            assertFalse(refusalOf(result).toString().contains(STT_MARKER), "a refusal names the field, never the value")
        }
    }

    @Test
    fun `the endpoint is wss with a plain lower-case host and nothing else`() {
        val field = "voice.token:grant.endpoint"
        assertTrue(fromServer(tokenFrame(field, "wss://stt.example.com/transcribe")) is CodecResult.Ok)
        val hostile =
            listOf(
                "ws://stt.example.com",
                "https://stt.example.com",
                "wss://stt.example.com:443",
                "wss://user@stt.example.com",
                "wss://stt.example.com@evil.example.net",
                "wss://STT.example.com",
                "wss://stt.example.com/a?x=1",
                "wss://stt.example.com/a#f",
                "wss://stt.example.com\n",
                "wss://ab",
                "wss://" + "a".repeat(100) + "/" + "b".repeat(101),
            )
        for (endpoint in hostile) {
            assertRefused(RefusalCode.INVALID_FRAME, "body.grant.endpoint", fromServer(tokenFrame(field, endpoint)))
        }
    }

    @Test
    fun `the provider is the one value of the schema, here and in the stt block`() {
        val fields = listOf("voice.token:grant.provider" to Direction.S2D, "msg.in:stt.provider" to Direction.D2S)
        for ((field, direction) in fields) {
            val path = "body." + field.substringAfter(':')
            assertTrue(inspect(tokenFrame(field, "soniox"), direction) is CodecResult.Ok, field)
            for (other in listOf("Soniox", "other", "")) {
                assertRefused(RefusalCode.INVALID_FRAME, path, inspect(tokenFrame(field, other), direction))
            }
        }
    }

    @Test
    fun `a Feb 29 of a common year in expiresAt is refused and a leap year is accepted`() {
        val field = "voice.token:grant.expiresAt"
        val common = fromServer(tokenFrame(field, "2027-02-29T00:00:00Z"))
        assertRefused(RefusalCode.INVALID_FRAME, "body.grant.expiresAt", common)
        assertTrue(fromServer(tokenFrame(field, "2028-02-29T00:00:00Z")) is CodecResult.Ok)
    }
}
