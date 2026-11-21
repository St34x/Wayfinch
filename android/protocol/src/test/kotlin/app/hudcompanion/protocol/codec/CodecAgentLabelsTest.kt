// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.WelcomeAgentsItem
import app.hudcompanion.protocol.generated.WelcomeBody
import app.hudcompanion.protocol.generated.WelcomeLimits
import app.hudcompanion.protocol.generated.encodeEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val ROBOT = "\uD83E\uDD16" // one code point outside the BMP, two UTF-16 units

private fun welcomeItem(item: String): String =
    frameText(
        "welcome",
        """{"deviceId":"d1","serverTime":"$FRAME_TS","lanes":["work"],""" +
            """"limits":{"maxFrame":65536,"maxAudioSec":30},"resumeFrom":1,"agents":[$item]}""",
    )

private fun named(
    key: String,
    text: String,
): String = welcomeItem("""{"lane":"work","profile":"helper",${quoted(key)}:${quoted(text)}}""")

private fun agentsOf(text: String): List<WelcomeAgentsItem>? =
    ((decodeIncoming(text) as CodecResult.Ok<Envelope>).value.body as WelcomeBody).agents

/** The optional `name` and `about` of a `welcome.agents` item: typed, absent on older frames, held to the schema. */
class CodecAgentLabelsTest {
    @Test
    fun `a welcome with labels carries name and about and an item without them has none`() {
        val agents = agentsOf(fixtureText("valid", "welcome-agents-labels.json"))
        assertEquals(
            listOf(
                WelcomeAgentsItem("assistant", "default", "Front desk", "Answers first and hands work on"),
                WelcomeAgentsItem("work", "helper", "Разработчик"),
            ),
            agents,
        )
        assertNull(agentsOf(fixtureText("valid", "welcome-agents.json"))?.first()?.name)
    }

    @Test
    fun `a name of 64 and an about of 120 characters outside the BMP are accepted`() {
        assertEquals(ROBOT.repeat(64), agentsOf(named("name", ROBOT.repeat(64)))?.single()?.name)
        assertEquals(ROBOT.repeat(120), agentsOf(named("about", ROBOT.repeat(120)))?.single()?.about)
    }

    @Test
    fun `an empty, too long or control character name or about is an invalid frame at that field`() {
        val limits = mapOf("name" to 64, "about" to 120)
        for ((key, max) in limits) {
            val bad = listOf("", "x".repeat(max + 1), ROBOT.repeat(max + 1), "a\nb", "ab\n", "a\u0007", "\u202eab")
            for (text in bad) {
                assertRefused(RefusalCode.INVALID_FRAME, "body.agents[].$key", decodeIncoming(named(key, text)))
            }
        }
    }

    @Test
    fun `the positional constructor of an item still encodes without name and about`() {
        val agents = listOf(WelcomeAgentsItem("work", "helper"))
        val body = WelcomeBody("d1", FRAME_TS, listOf("work"), WelcomeLimits(65_536, 30), 1, agents)
        val text = encodeEnvelope(Envelope(v = 1, id = FRAME_ID, ts = FRAME_TS, body = body))
        val item =
            Json
                .parseToJsonElement(text)
                .jsonObject
                .getValue("body")
                .jsonObject
                .getValue("agents")
                .jsonArray
        assertEquals(setOf("lane", "profile"), item.single().jsonObject.keys)
        assertTrue(text.contains("\"helper\""))
    }
}
