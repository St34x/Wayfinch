// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.VoiceTokenBody
import app.hudcompanion.protocol.generated.decodeEnvelope
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val FAKE_TOKEN = "fake-fake-fake-fake-fake-fake"
private const val CANARY = "QA" + "PROBE-" + "7c1e" + "-"
private const val TOKEN = CANARY + "abcde"

private fun grantText(): String {
    val text = fixtureText("valid", "voice.token.json")
    check(FAKE_TOKEN in text) { "the fixture no longer carries the fake token" }
    return text.replace(FAKE_TOKEN, TOKEN)
}

/** Everything an operator could see for [error]: messages and stack traces of the whole cause chain. */
private fun shown(error: Throwable): String =
    generateSequence(error) { it.cause }.joinToString("\n") { it.stackTraceToString() }

/** Hostile variants of a token frame that must be refused (or fail to decode) without naming the token. */
private fun brokenGrants(): List<String> {
    val good = grantText()
    val padded = good.replace(TOKEN, CANARY.repeat(6000))
    return listOf(
        good.trimEnd().dropLast(1),
        good + "x",
        good.replace("\"sessionCapS\": 35", "\"sessionCapS\": 35,"),
        good.replace("\"token\":", "\"token\": \"dupdupdupdupdupdup\", \"token\":"),
        good.replace("\"sessionCapS\": 35", "\"sessionCapS\": \"35\""),
        good.replace("\"sessionCapS\": 35", "\"sessionCapS\": 0"),
        good.replace("\"expiresAt\": \"2026-10-03T18:01:00Z\"", "\"expiresAt\": 5"),
        good.replace("\"provider\": \"soniox\"", "\"provider\": null"),
        good.replace("\"grant\": {", "\"grant\": {\"extra\": 1,"),
        good.replace("\"ts\"", "\"seq\": 9, \"ts\""),
        good.replace(TOKEN, TOKEN + "\u00e9"),
        good.replace(TOKEN, TOKEN + "\\ud800"),
        good.replace(TOKEN, TOKEN + "\\u0000"),
        good.replace(TOKEN, TOKEN.take(8)),
        padded,
        padded.dropLast(3),
        good.replace("\"body\": {", "\"body\": [").replace(TOKEN, TOKEN),
        good.replace("\"type\": \"voice.token\"", "\"type\": \"msg.in\""),
        good.replace("\"type\": \"voice.token\"", "\"type\": \"voice.session\""),
    )
}

/** The token as a secret in the phone's codec (SAT-DT-164-01): no rendering of a decoded or refused frame holds it. */
class CodecTokenSecretTest {
    @Test
    fun `a decoded token frame prints without its token`() {
        val result = decodeIncoming(grantText())
        assertTrue(result is CodecResult.Ok, "premise: the canary frame decodes")
        val frame = (result as CodecResult.Ok).value
        val body = frame.body as VoiceTokenBody
        val renderings =
            mapOf(
                "result" to result.toString(),
                "envelope" to frame.toString(),
                "body" to body.toString(),
                "grant" to body.grant.toString(),
            )
        for ((name, text) in renderings) {
            assertFalse(text.contains(TOKEN), "toString of the $name holds the token")
        }
    }

    @Test
    fun `a refused token frame names the field and never the value, from every entry point`() {
        for ((index, text) in brokenGrants().withIndex()) {
            for (direction in Direction.entries) {
                val result = inspect(text, direction)
                assertTrue(result is CodecResult.Refused, "variant $index $direction was accepted")
                assertFalse(result.toString().contains(CANARY), "refusal of variant $index shows the token")
            }
            val thrown = runCatching { decodeEnvelope(text) }.exceptionOrNull()
            if (thrown != null) {
                assertFalse(shown(thrown).contains(CANARY), "decodeEnvelope variant $index shows the token")
            }
        }
    }

    @Test
    fun `a token frame sent the wrong way is refused without the value`() {
        val text = grantText()
        assertFalse(inspect(text, Direction.D2S).toString().contains(CANARY))
        val frame = decodeEnvelope(text)
        val out = encodeOutgoing(frame)
        assertTrue(out is CodecResult.Refused, "the phone must not encode a voice.token")
        assertFalse(out.toString().contains(CANARY))
    }
}
