// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.decodeEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A fixture with one body field (a dotted path inside the body) replaced, as text. */
private fun edited(
    file: String,
    field: String,
    value: JsonElement,
): String {
    val root = Json.parseToJsonElement(fixtureText("valid", file)).jsonObject
    val body = root.getValue("body").jsonObject
    return JsonObject(root + ("body" to body.replacing(field.split('.'), value))).toString()
}

private fun JsonObject.replacing(
    path: List<String>,
    value: JsonElement,
): JsonObject {
    val member = if (path.size == 1) value else getValue(path.first()).jsonObject.replacing(path.drop(1), value)
    return JsonObject(this + (path.first() to member))
}

private fun listOfText(
    count: Int,
    item: (Int) -> String,
): JsonArray = JsonArray(List(count) { JsonPrimitive(item(it)) })

private fun members(count: Int): JsonObject = JsonObject((0 until count).associate { "k$it" to JsonPrimitive(it) })

private fun laneAgents(count: Int): JsonArray =
    JsonArray(List(count) { JsonObject(mapOf("lane" to JsonPrimitive("l$it"), "profile" to JsonPrimitive("p$it"))) })

private fun langTag(length: Int): String = "en${"-ab".repeat((length - 2) / 3)}${"b".repeat((length - 2) % 3)}"

private fun skillName(length: Int): String = "a${".b".repeat((length - 1) / 2)}${"b".repeat((length - 1) % 2)}"

/**
 * A body field of a fixture with its limit: [make] builds a value of size `n`, which fits at [limit] and not above. A
 * [member] that ends in `[]` is the one item of a list in that body field.
 */
private class Bound(
    val file: String,
    val member: String,
    val limit: Int,
    val make: (Int) -> JsonElement,
) {
    val key: String
        get() = "${file.removeSuffix(".json")}:$member"

    val path: String
        get() = "body.$member"

    fun text(n: Int): String {
        val value = make(n)
        return edited(file, member.removeSuffix("[]"), if (member.endsWith("[]")) JsonArray(listOf(value)) else value)
    }

    fun result(n: Int): CodecResult<*> = text(n).let { inspect(it, directionsOfFrame(it).first()) }
}

private val itemBounds =
    listOf(
        Bound("welcome.json", "lanes", 32) { n -> listOfText(n) { "l$it" } },
        Bound("welcome.json", "agents", 32) { n -> laneAgents(n) },
        Bound("reply.channel.json", "channels", 16) { n ->
            JsonArray(
                List(n) { JsonObject(mapOf("platform" to JsonPrimitive("p$it"), "label" to JsonPrimitive("P $it"))) },
            )
        },
        Bound("clarify.request.json", "choices", 4) { n -> listOfText(n) { "c$it" } },
        Bound("approval.request.json", "choices", 2) { n -> listOfText(n) { if (it % 2 == 0) "once" else "deny" } },
        Bound("skill.manifest.json", "skills", 256) { n -> JsonArray(List(n) { members(1) }) },
        Bound("meeting.start.json", "langHints", 8) { n -> listOfText(n) { "a${'a' + it}" } },
        Bound("meeting.start.json", "prepTerms", 50) { n -> listOfText(n) { "t$it" } },
        Bound("voice.token.json", "grant.config.languageHints", 8) { n -> listOfText(n) { "a${'a' + it}" } },
        Bound("msg.in.json", "attachments", 32) { n ->
            JsonArray(
                List(n) { JsonObject(mapOf("fileId" to JsonPrimitive("01JABCDEFGHJKMNPQRSTV${"%05d".format(it)}"))) },
            )
        },
    )
private val propertyBounds =
    listOf(
        Bound("skill.call.json", "args", 64) { n -> members(n) },
        Bound("skill.result.json", "output", 256) { n -> members(n) },
        Bound("skill.manifest.json", "skills[]", 64) { n -> members(n) },
    )
private val lengthBounds =
    listOf(
        Bound("welcome.json", "deviceId", 128) { n -> JsonPrimitive("a".repeat(n)) },
        Bound("msg.in.json", "langHint", 35) { n -> JsonPrimitive(langTag(n)) },
        Bound("meeting.start.json", "langHints[]", 35) { n -> JsonPrimitive(langTag(n)) },
        Bound("skill.call.json", "skill", 128) { n -> JsonPrimitive(skillName(n)) },
        Bound("hello.json", "manifestHash", 128) { n -> JsonPrimitive("a".repeat(n)) },
    )

private fun JsonObject.intOf(key: String): Int? = text(key)?.toInt()

/** `maxItems`, `maxProperties`, `maxLength` of the pattern types and every `const`, held like the server. */
class CodecSchemaLimitsTest {
    @Test
    fun `the item and property tables are the maxItems and maxProperties of the schema`() {
        val lists = nodes.filter { it.node.intOf("maxItems") != null }
        assertEquals(lists.associate { it.field to it.node.intOf("maxItems") }.toSortedMap(), itemLimits.toSortedMap())
        val objects = nodes.filter { it.node.intOf("maxProperties") != null }
        val fromSchema = objects.associate { it.field to it.node.intOf("maxProperties") }
        assertEquals(fromSchema.toSortedMap(), propertyLimits.toSortedMap())
    }

    @Test
    fun `the bounds tried below are exactly the limit tables`() {
        assertEquals(itemLimits.toSortedMap(), itemBounds.associate { it.key to it.limit }.toSortedMap())
        assertEquals(propertyLimits.toSortedMap(), propertyBounds.associate { it.key to it.limit }.toSortedMap())
    }

    @Test
    fun `no message body can hold more properties than the schema allows a body`() {
        val body = schema.getValue("properties").jsonObject.getValue("body")
        val most = body.jsonObject.intOf("maxProperties") ?: 0
        for ((name, def) in defs.filter { it.key.startsWith("body.") }) {
            assertEquals("false", def.jsonObject.text("additionalProperties"), "$name allows unknown properties")
            val count = def.jsonObject["properties"]?.jsonObject?.size ?: 0
            assertTrue(count <= most, "$name has $count properties")
        }
    }

    @Test
    fun `the const table is every const and one-value enum of the schema, the boolean one included`() {
        val consts =
            leaves.mapNotNull { leaf ->
                (leaf.node["const"] ?: leaf.node["enum"]?.jsonArray?.singleOrNull())?.let { leaf.field to it }
            }
        assertEquals(consts.toMap().toSortedMap(), constValues.toSortedMap())
        assertTrue(constValues.values.any { !it.isString }, "a const that is not a string is in the table")
    }

    @Test
    fun `a list at its limit is accepted and one more item is refused`() {
        for (bound in itemBounds) {
            assertTrue(bound.result(bound.limit) is CodecResult.Ok, "${bound.key} at the limit")
            assertRefused(RefusalCode.INVALID_FRAME, bound.path, bound.result(bound.limit + 1))
        }
    }

    @Test
    fun `an object at its limit is accepted and one more member is refused`() {
        for (bound in propertyBounds) {
            assertTrue(bound.result(bound.limit) is CodecResult.Ok, "${bound.key} at the limit")
            assertRefused(RefusalCode.INVALID_FRAME, bound.path, bound.result(bound.limit + 1))
        }
    }

    @Test
    fun `an id, language tag, skill name or hash at its maxLength is accepted and one character more is refused`() {
        for (bound in lengthBounds) {
            assertTrue(bound.result(bound.limit) is CodecResult.Ok, "${bound.key} at the limit")
            assertRefused(RefusalCode.INVALID_FRAME, bound.path, bound.result(bound.limit + 1))
        }
    }

    @Test
    fun `a const field with another value is refused in both directions and by the encoder`() {
        val strings = listOf("audio/ogg", "AUDIO/OGG;CODECS=OPUS", "phone", "").map { JsonPrimitive(it) }
        val cases =
            listOf(
                Triple("audio.start.json", "mime", strings),
                Triple("meeting.audio.json", "mime", strings),
                Triple("meeting.start.json", "mic", strings),
                Triple("clarify.response-dismiss.json", "dismiss", listOf(JsonPrimitive(false))),
            )
        for ((file, field, others) in cases) {
            val fixture = Json.parseToJsonElement(fixtureText("valid", file)).jsonObject
            val original = fixture.getValue("body").jsonObject
            for (other in others) {
                val text = edited(file, field, other)
                for (direction in Direction.entries) {
                    assertRefused(RefusalCode.INVALID_FRAME, "body.$field", inspect(text, direction))
                }
                assertRefused(RefusalCode.INVALID_FRAME, "body.$field", encodeOutgoing(decodeEnvelope(text)))
            }
            val same = edited(file, field, original.getValue(field))
            assertTrue(encodeOutgoing(decodeEnvelope(same)) is CodecResult.Ok, "$file as it is")
        }
    }

    @Test
    fun `the encoder refuses a language tag or hash over its maxLength that the server would refuse`() {
        for (bound in lengthBounds.filter { Direction.D2S in directionsOfFrame(fixtureText("valid", it.file)) }) {
            val over = bound.text(bound.limit + 1)
            assertTrue(encodeOutgoing(decodeEnvelope(over)) is CodecResult.Refused, bound.key)
        }
    }
}
