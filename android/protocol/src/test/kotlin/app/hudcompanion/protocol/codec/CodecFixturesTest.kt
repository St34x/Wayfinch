// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.fixtureNames
import app.hudcompanion.protocol.indexEntries
import app.hudcompanion.protocol.repairedText
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The golden frames of protocol/fixtures through `inspect`; the expected outcome comes from `index.json`. */
class CodecFixturesTest {
    private fun accepted(
        text: String,
        direction: Direction,
        name: String,
    ) {
        val result = inspect(text, direction)
        assertTrue(result is CodecResult.Ok, "$name ($direction) was refused: $result")
    }

    @Test
    fun `every valid and codec-valid fixture passes for the directions of its index entry`() {
        for (kind in listOf("valid", "codec-valid")) {
            val entries = indexEntries(kind)
            assertTrue(entries.isNotEmpty(), "no entries for $kind")
            for (entry in entries) {
                val text = fixtureText(kind, entry.string("file"))
                for (direction in directionsOf(entry.string("dir"))) accepted(text, direction, entry.string("file"))
            }
        }
    }

    @Test
    fun `a valid frame of a one-way type is refused the other way`() {
        for (kind in listOf("valid", "codec-valid")) {
            for (entry in indexEntries(kind).filter { it.string("dir") != "both" }) {
                val text = fixtureText(kind, entry.string("file"))
                val wrong = Direction.entries - directionsOf(entry.string("dir")).toSet()
                if (wrong.isEmpty() || directionsOfFrame(text).size > 1) continue
                assertInstanceOf(CodecResult.Refused::class.java, inspect(text, wrong.single()), entry.string("file"))
            }
        }
    }

    @Test
    fun `every invalid fixture is refused in each direction its type travels`() {
        val names = fixtureNames("invalid")
        assertEquals(indexEntries("invalid").map { it.string("file").removeSuffix(".json") }.sorted(), names)
        for (name in names) {
            val text = fixtureText("invalid", "$name.json")
            for (direction in directionsOfFrame(text)) {
                val result = inspect(text, direction)
                assertInstanceOf(CodecResult.Refused::class.java, result, "invalid/$name ($direction)")
            }
        }
    }

    private fun expectedCode(entry: JsonObject): RefusalCode =
        when {
            "bytes" in entry -> RefusalCode.FIELD_TOO_LONG
            "depth" in entry -> RefusalCode.FRAME_TOO_DEEP
            entry.string("field") == "seq" && entry.string("file").contains("error-with-seq") -> RefusalCode.INVALID_SEQ
            entry.string("rule").startsWith("lone surrogate") -> RefusalCode.INVALID_TEXT
            else -> RefusalCode.INVALID_FRAME
        }

    @Test
    fun `every codec-invalid fixture is refused with the code of its rule`() {
        val entries = indexEntries("codec-invalid")
        assertEquals(entries.map { it.string("file").removeSuffix(".json") }.sorted(), fixtureNames("codec-invalid"))
        for (entry in entries) {
            val text = fixtureText("codec-invalid", entry.string("file"))
            for (direction in directionsOf(entry.string("dir"))) {
                val refusal = refusalOf(inspect(text, direction))
                assertEquals(expectedCode(entry), refusal.code, "${entry.string("file")}: $refusal")
            }
        }
    }

    @Test
    fun `every raw-invalid fixture is refused and its repaired text is accepted`() {
        val entries = indexEntries("raw-invalid")
        assertEquals(entries.map { it.string("file").removeSuffix(".json") }.sorted(), fixtureNames("raw-invalid"))
        for (entry in entries) {
            val direction = directionsOf(entry.string("dir")).single()
            val refusal = refusalOf(inspect(fixtureText("raw-invalid", entry.string("file")), direction))
            val syntaxCodes = setOf(RefusalCode.INVALID_JSON, RefusalCode.INVALID_FRAME)
            assertTrue(refusal.code in syntaxCodes, "${entry.string("file")}: $refusal")
            if (entry.string("defect") == "not-json") accepted(repairedText(entry), direction, entry.string("file"))
        }
    }

    @Test
    fun `a text that is not JSON gets invalid_json and a repeated key invalid_frame`() {
        val repeated = fixtureText("raw-invalid", "d2s-ack-duplicate-body-key.json")
        assertRefused(RefusalCode.INVALID_FRAME, "frame", inspect(repeated, Direction.D2S))
        for (text in listOf("", "{", "tru", "{\"a\":1} x", "{\"a\":1}{\"a\":1}", "[1,", "'x'")) {
            assertRefused(RefusalCode.INVALID_JSON, "frame", inspect(text, Direction.D2S))
        }
        val nan = fixtureText("raw-invalid", "d2s-skill-result-output-nan.json")
        assertRefused(RefusalCode.INVALID_JSON, "frame", inspect(nan, Direction.D2S))
    }
}
