// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.ReplyChannelBody
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import app.hudcompanion.protocol.generated.ReplyChannelSetBody
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun channelFrame(label: String): String =
    frameText(
        "reply.channel",
        """{"current":"glasses","channels":[{"platform":"telegram","label":${quoted(label)}}]}""",
    )

private fun setFrame(body: String): String = frameText("reply.channel.set", body)

/** The reply-channel frames of protocol level 3 on the phone's codec (protocol/README.md, "Reply channel"). */
class CodecReplyChannelTest {
    @Test
    fun `a reply channel frame decodes to the choice in effect and the offered channels`() {
        val body = (decodeIncoming(fixtureText("valid", "reply.channel.json")) as CodecResult.Ok<Envelope>).value.body
        assertEquals(ReplyChannelBody("glasses", listOf(ReplyChannelChannelsItem("telegram", "Telegram"))), body)
    }

    @Test
    fun `a label with a control, line or bidi character, empty or over 64 characters is an invalid frame`() {
        val bad =
            listOf(
                "",
                "T".repeat(65),
                "Tele\u202egram",
                "Tele\u2066gram",
                "Telegram\u200f",
                "Tele\u200egram",
                "\u061cTelegram",
                "Tele\u0000gram",
                "Tele\u001bgram",
                "Tele\u0085gram",
                "Tele\ngram",
                "Tele\u2028gram",
            )
        for (label in bad) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(decodeIncoming(channelFrame(label))).code, label)
        }
        assertTrue(decodeIncoming(channelFrame("\uD83D\uDCAC".repeat(64))) is CodecResult.Ok)
    }

    @Test
    fun `seventeen channels are an invalid frame`() {
        val items = (0 until 17).joinToString(",") { """{"platform":"p$it","label":"P $it"}""" }
        val text = frameText("reply.channel", """{"current":"glasses","channels":[$items]}""")
        assertEquals(RefusalCode.INVALID_FRAME, refusalOf(decodeIncoming(text)).code)
    }

    @Test
    fun `a reply channel frame with seq is refused`() {
        val text = frameText("reply.channel", """{"current":"glasses","channels":[]}""", extra = ""","seq":7""")
        refusalOf(decodeIncoming(text))
    }

    @Test
    fun `a set carries only platform and a set with any other field is refused`() {
        val sent = encodeOutgoing(Envelope(1, FRAME_ID, FRAME_TS, body = ReplyChannelSetBody("telegram")))
        val text = (sent as CodecResult.Ok<String>).value
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(setOf("platform"), root.getValue("body").jsonObject.keys)
        for (extra in listOf("chatId", "chat_id", "profile", "userId", "homeChannel", "channel")) {
            val body = """{"platform":"telegram",${quoted(extra)}:"990011223344"}"""
            refusalOf(inspect(setFrame(body), Direction.D2S))
        }
    }

    @Test
    fun `a set whose platform is off the platform pattern is not sent`() {
        for (platform in listOf("Telegram", "GLASSES", "glasses ", "", "t".repeat(33), "t\u0435legram", "1telegram")) {
            val sent = encodeOutgoing(Envelope(1, FRAME_ID, FRAME_TS, body = ReplyChannelSetBody(platform)))
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(sent).code, platform)
        }
    }

    @Test
    fun `each frame travels one way only`() {
        refusalOf(inspect(fixtureText("valid", "reply.channel.json"), Direction.D2S))
        refusalOf(decodeIncoming(fixtureText("valid", "reply.channel.set.json")))
    }
}
