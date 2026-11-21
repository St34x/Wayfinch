// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.AckBody
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.ErrorBody
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.decodeEnvelope
import app.hudcompanion.protocol.generated.encodeEnvelope
import app.hudcompanion.protocol.indexEntries
import app.hudcompanion.protocol.sameJson
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The caps, byte limits, line terminators and the other rules of the codec, on frames built for the case. */
class CodecLimitsTest {
    private val ping = frameText("ping", "{}")

    @Test
    fun `a frame of exactly 65536 bytes is accepted and one byte more is refused before any parse`() {
        assertTrue(CountingReaders().read(paddedTo(ping, 65_536), Direction.D2S) is CodecResult.Ok)
        val oversize = listOf(paddedTo(ping, 65_537), ping + "\u00e9".repeat(40_000), "x".repeat(65_537))
        for (text in oversize + "[".repeat(65_537)) {
            val readers = CountingReaders()
            assertRefused(RefusalCode.FRAME_TOO_LARGE, "frame", readers.read(text, Direction.D2S))
            assertEquals(0 to 0, readers.parsed to readers.decoded, "a reader ran on an oversize frame")
        }
    }

    @Test
    fun `an audio frame has the smaller cap, read from the raw text and again from the parsed type`() {
        for (name in listOf("audio.chunk.json", "meeting.audio.json")) {
            val audio = fixtureText("valid", name).trim()
            assertTrue(inspect(paddedTo(audio, 32_768), Direction.D2S) is CodecResult.Ok, name)
            val readers = CountingReaders()
            assertRefused(RefusalCode.FRAME_TOO_LARGE, "frame", readers.read(paddedTo(audio, 32_769), Direction.D2S))
            assertEquals(0 to 0, readers.parsed to readers.decoded, "$name: a reader ran before the cap")
            val escaped = CountingReaders()
            val spelled = paddedTo(audio.replace("\"type\"", "\"t\\u0079pe\""), 32_769)
            assertRefused(RefusalCode.FRAME_TOO_LARGE, "frame", escaped.read(spelled, Direction.D2S))
            assertEquals(1 to 0, escaped.parsed to escaped.decoded, "$name: the escaped type is checked after parsing")
        }
        val small = inspect(paddedTo(ping, 32_769), Direction.D2S)
        assertTrue(small is CodecResult.Ok, "the smaller cap is for audio only: $small")
    }

    @Test
    fun `a string is counted in UTF-8 bytes at its limit and one byte more is refused`() {
        for (unit in listOf("a", "\u00e9", "\u20ac", "\ud83d\ude00")) {
            val head = unit.repeat(2048 / unit.encodeToByteArray().size)
            val pad = 2048 - head.encodeToByteArray().size
            val fits = inspect(msgInText(head + "a".repeat(pad)), Direction.D2S)
            assertTrue(fits is CodecResult.Ok, "${unit.encodeToByteArray().size}-byte units to 2048 bytes: $fits")
            val over = inspect(msgInText(head + "a".repeat(pad + 1)), Direction.D2S)
            assertRefused(RefusalCode.FIELD_TOO_LONG, "body.text", over)
        }
    }

    @Test
    fun `a lane that ends in a line terminator or breaks its pattern is refused`() {
        fun withLane(lane: String) = frameText("msg.in", """{"text":"hi","origin":"ptt"}""", ""","lane":"$lane"""")
        assertTrue(inspect(withLane("gamma"), Direction.D2S) is CodecResult.Ok)
        assertTrue(inspect(withLane("a" + "b".repeat(31)), Direction.D2S) is CodecResult.Ok)
        val ended = listOf("gamma\\r", "gamma\\n", "gamma\\u2028", "gamma\\u2029", "gamma\\u0085")
        for (lane in ended + listOf("Gamma", "1gamma", "a" + "b".repeat(32))) {
            assertRefused(RefusalCode.INVALID_FRAME, "lane", inspect(withLane(lane), Direction.D2S))
        }
    }

    @Test
    fun `encodeOutgoing returns text for a valid frame and refuses what the server would refuse`() {
        val hi = Envelope(v = 1, id = FRAME_ID, ts = FRAME_TS, body = MsgInBody("hi", MsgInOrigin.PTT))
        val ok = encodeOutgoing(hi)
        assertEquals(CodecResult.Ok(encodeEnvelope(hi)), ok)
        val atLimit = hi.copy(body = MsgInBody("a".repeat(2048), MsgInOrigin.PTT))
        assertTrue(encodeOutgoing(atLimit) is CodecResult.Ok)
        val tooLong = hi.copy(body = MsgInBody("a".repeat(2049), MsgInOrigin.PTT))
        assertRefused(RefusalCode.FIELD_TOO_LONG, "body.text", encodeOutgoing(tooLong))
        assertRefused(RefusalCode.INVALID_FRAME, "seq", encodeOutgoing(hi.copy(body = AckBody(1), seq = 3)))
        assertRefused(RefusalCode.INVALID_SEQ, "seq", encodeOutgoing(hi.copy(body = ErrorBody("code", "m"), seq = 3)))
        val welcome = decodeEnvelope(fixtureText("valid", "welcome.json"))
        assertRefused(RefusalCode.INVALID_SEQ, "type", encodeOutgoing(welcome))
    }

    @Test
    fun `every valid frame of the phone encodes to text that decodes to the same JSON`() {
        for (entry in indexEntries("valid").filter { it.string("dir") != "s2d" }) {
            val original = fixtureText("valid", entry.string("file"))
            val result = encodeOutgoing(decodeEnvelope(original))
            val text = (result as? CodecResult.Ok)?.value ?: error("${entry.string("file")}: $result")
            val sent = Json.parseToJsonElement(text)
            assertTrue(sameJson(Json.parseToJsonElement(original), sent), "${entry.string("file")}: $original vs $sent")
        }
    }

    @Test
    fun `nesting over 35 open brackets is refused before the syntax pass`() {
        val readers = CountingReaders()
        assertRefused(RefusalCode.FRAME_TOO_DEEP, "frame", readers.read("[".repeat(36), Direction.S2D))
        assertEquals(0 to 0, readers.parsed to readers.decoded)
        assertRefused(RefusalCode.INVALID_JSON, "frame", inspect("[".repeat(35), Direction.S2D))
        assertRefused(RefusalCode.FRAME_TOO_DEEP, "frame", inspect("{\"a\":".repeat(36), Direction.S2D))
        val inString = """{"a":"${"[".repeat(40)}","b":[]}"""
        assertFalse(scanRaw(inString).tooDeep, "brackets in a string do not count")
    }

    @Test
    fun `a lone surrogate in a value or a key is invalid text and a pair is not`() {
        fun withText(escaped: String) = frameText("msg.in", """{"text":"a${escaped}b","origin":"ptt"}""")
        for (lone in listOf("\\ud800", "\\udc00", "\\ud800\\ud800", "\\udc00\\ud800")) {
            assertRefused(RefusalCode.INVALID_TEXT, "frame", inspect(withText(lone), Direction.D2S))
        }
        assertTrue(inspect(withText("\\ud83d\\ude00"), Direction.D2S) is CodecResult.Ok)
        val inKey = frameText("msg.in", """{"te\ud800xt":"hi","origin":"ptt"}""")
        assertRefused(RefusalCode.INVALID_TEXT, "frame", inspect(inKey, Direction.D2S))
    }

    @Test
    fun `Feb 29 of a common year is refused in every timestamp and a leap year is not`() {
        fun swapped(
            name: String,
            from: String,
            to: String,
        ) = fixtureText("valid", name).replace(from, to).also { assertNotEquals(fixtureText("valid", name), it) }
        val stamp = "\"2026-10-03T18:00:00Z\""
        for (year in listOf("2027", "2100", "2026")) {
            val feb = "\"$year-02-29T00:00:00Z\""
            assertRefused(RefusalCode.INVALID_FRAME, "ts", inspect(swapped("ping.json", stamp, feb), Direction.D2S))
            val welcome = swapped("welcome.json", "\"serverTime\": $stamp", "\"serverTime\": $feb")
            assertRefused(RefusalCode.INVALID_FRAME, "body.serverTime", inspect(welcome, Direction.S2D))
            val approval = swapped("approval.request.json", "\"expiresAt\": $stamp", "\"expiresAt\": $feb")
            assertRefused(RefusalCode.INVALID_FRAME, "body.expiresAt", inspect(approval, Direction.S2D))
        }
        for (year in listOf("2028", "2000")) {
            val feb = "\"$year-02-29T00:00:00Z\""
            assertTrue(inspect(swapped("ping.json", stamp, feb), Direction.D2S) is CodecResult.Ok, year)
        }
    }

    @Test
    fun `seq follows the direction of the frame`() {
        fun numbered(type: String) = frameText(type, "{}", ""","seq":3""")
        assertTrue(inspect(fixtureText("valid", "msg.out.json"), Direction.S2D) is CodecResult.Ok)
        assertTrue(inspect(fixtureText("valid", "error-s2d-with-seq.json"), Direction.S2D) is CodecResult.Ok)
        val bare = fixtureText("valid", "msg.out.json").replace(Regex(",\\s*\"seq\": 7"), "")
        assertRefused(RefusalCode.INVALID_FRAME, "seq", inspect(bare, Direction.S2D))
        for (type in listOf("ping", "pong")) {
            assertRefused(RefusalCode.INVALID_FRAME, "seq", inspect(numbered(type), Direction.S2D))
            assertRefused(RefusalCode.INVALID_FRAME, "seq", inspect(numbered(type), Direction.D2S))
        }
        val welcome =
            fixtureText("valid", "welcome.json").replace("\"type\": \"welcome\",", "\"type\": \"welcome\", \"seq\": 1,")
        assertRefused(RefusalCode.INVALID_FRAME, "seq", inspect(welcome, Direction.S2D))
        // a welcome with a `seq` is an invalid frame (the schema), one without it a seq fault: the server's codes
        assertRefused(RefusalCode.INVALID_FRAME, "type", inspect(welcome, Direction.D2S))
        assertRefused(RefusalCode.INVALID_FRAME, "type", inspect(fixtureText("valid", "hello.json"), Direction.S2D))
        assertRefused(RefusalCode.INVALID_SEQ, "type", inspect(fixtureText("valid", "welcome.json"), Direction.D2S))
        val errorWithSeq = fixtureText("valid", "error-s2d-with-seq.json")
        assertRefused(RefusalCode.INVALID_SEQ, "seq", inspect(errorWithSeq, Direction.D2S))
    }

    @Test
    fun `no input makes the codec throw`() {
        val nasty =
            listOf("", " ", "{", "}", "[", "null", "true", "0", "\"", "\u0000", "{\"a\"", "\ud800", "{\"\\ud800\":1}") +
                listOf("{\"v\":1e999}", "\"" + "\\".repeat(70_000), "[".repeat(100_000), "\ud83d\ude00") +
                listOf("""{"v":1,"type":"ack","body":null}""")
        val prefixes =
            indexEntries("valid").flatMap { entry ->
                val text = fixtureText("valid", entry.string("file")).trim()
                (1 until text.length step 7).map { text.substring(0, it) }
            }
        for (text in nasty + prefixes) {
            for (direction in Direction.entries) {
                assertTrue(inspect(text, direction) is CodecResult.Refused, "accepted: ${text.take(40)}")
            }
        }
    }
}
