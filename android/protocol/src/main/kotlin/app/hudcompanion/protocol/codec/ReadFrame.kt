// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A frame the syntax pass and `decodeEnvelope` accepted: its JSON tree for the field rules, the typed [envelope]. */
internal class ReadFrame(
    val tree: JsonObject,
    val envelope: Envelope,
    val direction: Direction,
) {
    val type: String get() = envelope.body.frameType
}

/** Every value at [field] (`type:path`) of [frame]: `*` as the type is the frame itself, a type is its `body`. */
internal fun valuesAt(
    frame: ReadFrame,
    field: String,
): List<JsonElement> {
    val (owner, path) = field.split(':', limit = 2)
    if (owner != "*" && owner != frame.type) return emptyList()
    var values: List<JsonElement> = listOf(if (owner == "*") frame.tree else frame.tree.getValue("body"))
    for (part in path.split('.')) {
        values = values.mapNotNull { (it as? JsonObject)?.get(part.removeSuffix("[]")) }
        if (part.endsWith("[]")) values = values.flatMap { (it as? JsonArray).orEmpty() }
    }
    return values
}

internal fun pathOf(field: String): String =
    field.substringAfter(':').let { if (field.startsWith("*:")) it else "body.$it" }

/** The first field of [rows] that holds a string for which [bad] is true, as a path. */
internal fun <T> firstBad(
    frame: ReadFrame,
    rows: List<Pair<String, T>>,
    bad: (T, String) -> Boolean,
): String? =
    firstValue(frame, rows) { row, value -> value is JsonPrimitive && value.isString && bad(row, value.content) }

/** The first field of [rows] that holds a value for which [bad] is true, as a path. */
internal fun <T> firstValue(
    frame: ReadFrame,
    rows: List<Pair<String, T>>,
    bad: (T, JsonElement) -> Boolean,
): String? = rows.firstOrNull { (field, row) -> valuesAt(frame, field).any { bad(row, it) } }?.first?.let(::pathOf)

internal fun childrenOf(item: JsonElement): Collection<JsonElement> =
    (item as? JsonObject)?.values ?: (item as? JsonArray).orEmpty()

/** True when a string or a key of [root] holds a surrogate that has no partner. */
internal fun hasLoneSurrogate(root: JsonElement): Boolean = allStrings(root).any(::isBroken)

private fun allStrings(root: JsonElement): Sequence<String> =
    sequence {
        val pending = ArrayDeque(listOf(root))
        while (pending.isNotEmpty()) {
            val item = pending.removeLast()
            if (item is JsonPrimitive && item.isString) yield(item.content)
            if (item is JsonObject) yieldAll(item.keys)
            pending.addAll(childrenOf(item))
        }
    }

private fun isBroken(text: String): Boolean =
    text.indices.any { i ->
        val char = text[i]
        val pairedAfter = text.getOrElse(i + 1) { ' ' }.isLowSurrogate()
        val pairedBefore = i > 0 && text[i - 1].isHighSurrogate()
        (char.isHighSurrogate() && !pairedAfter) || (char.isLowSurrogate() && !pairedBefore)
    }
