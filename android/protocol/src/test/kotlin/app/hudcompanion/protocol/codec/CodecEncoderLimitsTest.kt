// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.decodeEnvelope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun members(count: Int): JsonObject = JsonObject((0 until count).associate { "k$it" to JsonPrimitive(it) })

private fun texts(
    count: Int,
    item: (Int) -> String,
): JsonArray = JsonArray(List(count) { JsonPrimitive(item(it)) })

private fun laneAgents(count: Int): JsonArray =
    JsonArray(List(count) { JsonObject(mapOf("lane" to JsonPrimitive("l$it"), "profile" to JsonPrimitive("p$it"))) })

/** A list or object field of a frame, with the size at which the schema stops accepting it. */
private class Sized(
    val field: String,
    val limit: Int,
    val direction: Direction,
    val make: (Int) -> JsonElement,
)

private val sizedFields =
    listOf(
        Sized("welcome:lanes", 32, Direction.S2D) { n -> texts(n) { "l$it" } },
        Sized("welcome:agents", 32, Direction.S2D) { n -> laneAgents(n) },
        Sized("clarify.request:choices", 4, Direction.S2D) { n -> texts(n) { "c$it" } },
        Sized("approval.request:choices", 2, Direction.S2D) { n -> texts(n) { if (it == 0) "once" else "deny" } },
        Sized("skill.call:args", 64, Direction.S2D) { n -> members(n) },
        Sized("skill.manifest:skills", 256, Direction.D2S) { n -> JsonArray(List(n) { members(1) }) },
        Sized("skill.manifest:skills[]", 64, Direction.D2S) { n -> members(n) },
        Sized("skill.result:output", 256, Direction.D2S) { n -> members(n) },
        Sized("meeting.start:langHints", 8, Direction.D2S) { n -> texts(n) { "a${'a' + it}" } },
        Sized("meeting.start:prepTerms", 50, Direction.D2S) { n -> texts(n) { "t$it" } },
    )

/** What the public entry point of the frame's direction says about the frame with [size] members at [row]. */
private fun publicVerdict(
    row: Sized,
    size: Int,
): CodecResult<*> {
    val frame = requireNotNull(frameWithField(row.field, row.make(size))) { "no fixture carries ${row.field}" }
    val text = frame.toString()
    return when (row.direction) {
        Direction.S2D -> decodeIncoming(text)
        Direction.D2S -> encodeOutgoing(decodeEnvelope(text))
    }
}

/** The public entry points hold lists and objects to the schema's limits like the server, per direction. */
class CodecEncoderLimitsTest {
    @Test
    fun `a list or object at its limit passes the public entry point and one more member is refused at that field`() {
        for (row in sizedFields) {
            assertTrue(publicVerdict(row, row.limit) is CodecResult.Ok, "${row.field} at ${row.limit}")
            assertRefused(RefusalCode.INVALID_FRAME, pathOf(row.field), publicVerdict(row, row.limit + 1))
        }
    }
}
