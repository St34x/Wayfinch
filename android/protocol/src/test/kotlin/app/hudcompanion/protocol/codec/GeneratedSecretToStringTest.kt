// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.VoiceTokenBody
import app.hudcompanion.protocol.generated.VoiceTokenGrant
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val CANARY = "CANARY" + "-redact-" + "3b9d-0123456789"

private fun decodedGrant(): Pair<CodecResult.Ok<Envelope>, VoiceTokenGrant> {
    val text = requireNotNull(frameWithField("voice.token:grant.token", JsonPrimitive(CANARY))).toString()
    val result = decodeIncoming(text)
    check(result is CodecResult.Ok) { "premise: the canary grant decodes" }
    return result to requireNotNull((result.value.body as VoiceTokenBody).grant)
}

/** A field the schema marks `x-secret` (the voice token) prints as `<redacted>` in the generated model's text forms. */
class GeneratedSecretToStringTest {
    @Test
    fun `a decoded grant prints without its token at every level`() {
        val (result, grant) = decodedGrant()
        val renderings = listOf(result, result.value, result.value.body, grant).map { it.toString() }
        for (text in renderings) {
            assertFalse(text.contains(CANARY), "the token is printed")
            assertTrue(text.contains("token=<redacted>"), "no redaction marker")
        }
        assertEquals(CANARY, grant.token)
    }

    @Test
    fun `the redacted text keeps the other grant fields`() {
        val (_, grant) = decodedGrant()
        val text = grant.toString()
        assertTrue(text.startsWith("VoiceTokenGrant(provider=${grant.provider}, endpoint=${grant.endpoint}, "), text)
        assertTrue(text.endsWith("sessionCapS=${grant.sessionCapS}, config=${grant.config})"), text)
    }

    @Test
    fun `equality still compares the token`() {
        val (_, grant) = decodedGrant()
        assertFalse(grant == grant.copy(token = CANARY.reversed()))
        assertEquals(grant.toString(), grant.copy(token = CANARY.reversed()).toString())
    }
}
