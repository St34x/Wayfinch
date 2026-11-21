// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Body
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import app.hudcompanion.protocol.generated.WelcomeAgentsItem
import app.hudcompanion.protocol.generated.WelcomeBody
import app.hudcompanion.protocol.generated.encodeEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

private fun accepted(
    dir: String,
    file: String,
): Body = (decodeIncoming(fixtureText(dir, file)) as CodecResult.Ok<Envelope>).value.body

private fun msgOut(agent: String): String =
    frameText(
        "msg.out",
        """{"kind":"answer","text":"ok","chatId":"glasses:work","final":true,"agent":${quoted(agent)}}""",
        ""","seq":7""",
    )

private fun welcome(agents: String): String =
    frameText(
        "welcome",
        """{"deviceId":"d1","serverTime":"$FRAME_TS","lanes":["work"],""" +
            """"limits":{"maxFrame":65536,"maxAudioSec":30},"resumeFrom":1,"agents":$agents}""",
    )

/** The optional agent names of `msg.out` and `welcome`: typed, absent on older frames, held to their patterns. */
class CodecAgentNamesTest {
    @Test
    fun `a msg out with an agent carries it and one without has none`() {
        assertEquals("helper", (accepted("valid", "msg.out-agent.json") as MsgOutBody).agent)
        assertNull((accepted("valid", "msg.out.json") as MsgOutBody).agent)
    }

    @Test
    fun `a welcome with agents lists lane and profile and one without has none`() {
        val agents = (accepted("valid", "welcome-agents.json") as WelcomeBody).agents
        assertEquals(listOf(WelcomeAgentsItem("assistant", "default"), WelcomeAgentsItem("work", "helper")), agents)
        assertNull((accepted("valid", "welcome.json") as WelcomeBody).agents)
    }

    @Test
    fun `the positional constructors of older callers still build a body without the new field`() {
        val body = MsgOutBody(MsgOutKind.ANSWER, "ok", "glasses:work", true)
        assertNull(body.agent)
        val text = encodeEnvelope(Envelope(v = 1, id = FRAME_ID, ts = FRAME_TS, seq = 7, body = body))
        val frame = Json.parseToJsonElement(text).jsonObject
        val sent = frame.getValue("body").jsonObject
        assertFalse("agent" in sent.keys, "an absent agent is left out of the frame")
    }

    @Test
    fun `an agent outside the profile pattern is an invalid frame`() {
        for (bad in listOf("Helper", "-helper", "a".repeat(65), "helper\n", "a.b")) {
            assertRefused(RefusalCode.INVALID_FRAME, "body.agent", decodeIncoming(msgOut(bad)))
        }
    }

    @Test
    fun `a welcome agent with a bad lane or profile is an invalid frame at that field`() {
        val badLane = welcome("""[{"lane":"Work","profile":"helper"}]""")
        assertRefused(RefusalCode.INVALID_FRAME, "body.agents[].lane", decodeIncoming(badLane))
        val badProfile = welcome("""[{"lane":"work","profile":"Helper"}]""")
        assertRefused(RefusalCode.INVALID_FRAME, "body.agents[].profile", decodeIncoming(badProfile))
    }
}
