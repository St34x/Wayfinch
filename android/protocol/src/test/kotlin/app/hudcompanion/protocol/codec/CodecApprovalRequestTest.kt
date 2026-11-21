// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.354a, the phone's half of the `approval.request` wire contract (SAT-GS-354-01, -02, -04, -08 codec halves):
 * `choices` holds `deny`, `source` is `hermes`, `profile` keeps its pattern, no field outside the allowlist.
 */
class CodecApprovalRequestTest {
    private val full = Json.parseToJsonElement(fixtureText("valid", "approval.request-full.json")).jsonObject

    private fun withBody(
        key: String,
        value: JsonElement?,
    ): String {
        val body = full.getValue("body").jsonObject
        val changed = if (value == null) body - key else body + (key to value)
        return JsonObject(full + ("body" to JsonObject(changed))).toString()
    }

    private fun choices(vararg items: String) = withBody("choices", JsonArray(items.map { JsonPrimitive(it) }))

    private fun decoded(text: String) = inspect(text, Direction.S2D)

    private fun text(
        key: String,
        value: String,
    ) = decoded(withBody(key, JsonPrimitive(value)))

    private fun assertFieldRefused(
        key: String,
        value: String,
        code: RefusalCode = RefusalCode.INVALID_FRAME,
    ) = assertRefused(code, "body.$key", text(key, value))

    @Test
    fun `the full fixture with every allowlisted field is accepted`() {
        assertTrue(decoded(full.toString()) is CodecResult.Ok)
        for (offer in listOf(listOf("deny"), listOf("deny", "once"), listOf("once", "deny"))) {
            assertTrue(decoded(choices(*offer.toTypedArray())) is CodecResult.Ok, offer.toString())
        }
    }

    @Test
    fun `a request without deny is refused`() {
        assertRefused(RefusalCode.INVALID_FRAME, "body.choices", decoded(choices("once")))
        assertRefused(RefusalCode.INVALID_FRAME, "body.choices", decoded(choices()))
    }

    @Test
    fun `always and session are refused`() {
        for (offer in listOf(listOf("deny", "always"), listOf("deny", "session"), listOf("always"))) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(decoded(choices(*offer.toTypedArray()))).code, "$offer")
        }
    }

    @Test
    fun `a source other than hermes or no source is refused`() {
        for (source in listOf("phone_skill", "root_side", "rule_of_two", "notify", "", "Hermes")) {
            assertFieldRefused("source", source)
        }
        assertEquals(RefusalCode.INVALID_FRAME, refusalOf(decoded(withBody("source", null))).code)
    }

    @Test
    fun `a profile outside its pattern and a field outside the allowlist are refused`() {
        for (profile in listOf("RootSide", "1dev", "-dev", "dev\n", "d".repeat(33), "", "dev asks")) {
            assertFieldRefused("profile", profile)
        }
        for (extra in listOf("reason", "env", "argv_full", "preview")) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(text(extra, "x")).code, extra)
        }
    }

    @Test
    fun `the metadata fields hold their limits`() {
        assertFieldRefused("tool", "shell; rm")
        assertFieldRefused("forText", "a\u202eb")
        assertFieldRefused("cwd", "/\u2066x")
        assertFieldRefused("forText", "ж".repeat(101), RefusalCode.FIELD_TOO_LONG) // 101 chars, 202 UTF-8 bytes
        assertFieldRefused("requestedAt", "2027-02-29T10:00:00Z")
    }
}
