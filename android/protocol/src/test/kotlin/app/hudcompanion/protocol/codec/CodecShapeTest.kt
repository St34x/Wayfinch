// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The schema rules the generated decoder leaves to the codec: patterns, bidi controls, card and `longRef` keywords. */
class CodecShapeTest {
    private fun edited(
        name: String,
        from: String,
        to: String,
    ): String = fixtureText("valid", name).replace(from, to).also { assertNotEquals(fixtureText("valid", name), it) }

    private fun card(
        from: String,
        to: String,
    ): String = edited("card.state.json", from, to)

    @Test
    fun `a card state names exactly one card and a state that card can have`() {
        val approval = "\"approvalId\": \"appr-1\","
        assertRefused(RefusalCode.INVALID_FRAME, "body.state", inspect(card(approval, ""), Direction.S2D))
        val both = card(approval, "$approval \"clarifyId\": \"c-1\",")
        assertRefused(RefusalCode.INVALID_FRAME, "body.state", inspect(both, Direction.S2D))
        for (state in listOf("detached", "dismissed")) {
            val text = card("\"answered\"", "\"$state\"")
            assertRefused(RefusalCode.INVALID_FRAME, "body.state", inspect(text, Direction.S2D))
        }
        for (state in listOf("expired", "answered_elsewhere")) {
            assertTrue(inspect(card("\"answered\"", "\"$state\""), Direction.S2D) is CodecResult.Ok, state)
        }
        val clarify = fixtureText("valid", "card.state-clarify-detached.json")
        assertRefused(
            RefusalCode.INVALID_FRAME,
            "body.state",
            inspect(clarify.replace("\"detached\"", "\"expired\""), Direction.S2D),
        )
    }

    @Test
    fun `truncated needs the full text it truncates`() {
        val truncated = fixtureText("valid", "msg.out-long-ref-truncated.json")
        assertTrue(inspect(truncated, Direction.S2D) is CodecResult.Ok)
        val fullText = Regex(""",\s*"fullText":\s*"[^"]*"""")
        assertTrue(fullText.containsMatchIn(truncated), "the fixture changed")
        val bare = truncated.replace(fullText, "")
        assertRefused(RefusalCode.INVALID_FRAME, "body.longRef.truncated", inspect(bare, Direction.S2D))
    }

    @Test
    fun `a bidi control in a card text is refused and any other text field accepts it`() {
        val summary = "\"summary\": \"Run: ls -la\""
        for (control in listOf("\\u061c", "\\u200e", "\\u202a", "\\u202e", "\\u2066", "\\u2069")) {
            val text = edited("approval.request.json", summary, "\"summary\": \"Run$control\"")
            assertRefused(RefusalCode.INVALID_FRAME, "body.summary", inspect(text, Direction.S2D))
        }
        assertTrue(inspect(msgInText("a\u202eb"), Direction.D2S) is CodecResult.Ok)
    }

    @Test
    fun `ids, timestamps, base64 and names are held to their patterns`() {
        val ts = "2026-10-03T18:00:00Z"

        fun ping(stamp: String) = inspect(frameText("ping", "{}").replace(ts, stamp), Direction.D2S)
        val good = listOf("2026-10-03T18:00:00.123456789+14:00", "2026-12-31T23:59:59-13:59", "2026-10-03T00:00:00Z")
        for (stamp in good) assertTrue(ping(stamp) is CodecResult.Ok, stamp)
        val bad = listOf("2026-10-03T18:00:00", "2026-13-03T18:00:00Z", "2026-10-03T24:00:00Z", "2026-10-03T18:00:60Z")
        for (stamp in bad + listOf("2026-10-03T18:00:00.1234567890Z", "2026-10-03T18:00:00+14:01")) {
            assertRefused(RefusalCode.INVALID_FRAME, "ts", ping(stamp))
        }

        fun chunk(base64: String) =
            inspect(frameText("audio.chunk", """{"clipId":"c1","chunk":"$base64"}"""), Direction.D2S)
        val goodChunks = listOf("AAAA", "AAA=", "AA==", "T2dnUwACAAAAAAAAAAA=")
        for (text in goodChunks) assertTrue(chunk(text) is CodecResult.Ok, text)
        for (text in listOf("AAA", "A===", "AA=A", "AAA-", "AAAA\\n")) {
            assertRefused(RefusalCode.INVALID_FRAME, "body.chunk", chunk(text))
        }
        val badId = frameText("ping", "{}").replace(FRAME_ID, "01JABCDEFGHJKMNPQRSTVWXYZU")
        assertRefused(RefusalCode.INVALID_FRAME, "id", inspect(badId, Direction.D2S))
    }
}
