// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.fixtureDir
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

private val validFixtures: List<JsonObject> by lazy {
    val files =
        fixtureDir
            .resolve("valid")
            .listFiles()
            .orEmpty()
            .sortedBy { it.name }
    files.map { Json.parseToJsonElement(it.readText()).jsonObject }.also { check(it.isNotEmpty()) { "no fixtures" } }
}

/** A copy with [value] at [path] (a part ending in `[]` holds a list of that one value); null if a parent is absent. */
private fun JsonObject.with(
    path: List<String>,
    value: JsonElement,
): JsonObject? {
    val key = path.first().removeSuffix("[]")
    val listed = path.first().endsWith("[]")
    val member: JsonElement? =
        when {
            path.size > 1 -> {
                val inner = child(key, listed)?.with(path.drop(1), value)
                if (listed) inner?.let { JsonArray(listOf(it)) } else inner
            }

            listed -> {
                JsonArray(listOf(value))
            }

            else -> {
                value
            }
        }
    return member?.let { JsonObject(this + (key to it)) }
}

/** The object at [key], or for a list there ([listed]) its first item; null when it is not an object. */
private fun JsonObject.child(
    key: String,
    listed: Boolean,
): JsonObject? = (if (listed) (this[key] as? JsonArray)?.firstOrNull() else this[key]) as? JsonObject

/**
 * The first valid fixture of the frame type of [field] (`type:path`, `*` = the frame itself, any type) with [value]
 * at that path, as a frame. Null when no fixture of the type has the parents of the path.
 */
internal fun frameWithField(
    field: String,
    value: JsonElement,
): JsonObject? {
    val (owner, path) = field.split(':', limit = 2)
    val parts = path.split('.')
    return validFixtures
        .filter { owner == "*" || it.string("type") == owner }
        .firstNotNullOfOrNull { root ->
            if (owner == "*") {
                root.with(parts, value)
            } else {
                root
                    .getValue("body")
                    .jsonObject
                    .with(parts, value)
                    ?.let { JsonObject(root + ("body" to it)) }
            }
        }
}
