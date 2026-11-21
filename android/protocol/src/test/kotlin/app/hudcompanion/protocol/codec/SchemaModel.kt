// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

internal fun property(name: String): File = File(requireNotNull(System.getProperty(name)) { "$name unset" })

/** A node of the schema below a message body or an envelope field, as `type:path` (`*` = the frame itself). */
internal class Leaf(
    val field: String,
    val node: JsonObject,
)

internal val schema: JsonObject = Json.parseToJsonElement(property("protocol.schema").readText()).jsonObject
internal val defs: JsonObject = schema.getValue("\$defs").jsonObject

private fun resolve(node: JsonObject): JsonObject =
    node["\$ref"]?.jsonPrimitive?.content?.let { defs.getValue(it.removePrefix("#/\$defs/")).jsonObject } ?: node

private fun collect(
    node: JsonObject,
    type: String,
    path: String,
    into: MutableList<Leaf>,
) {
    val spec = resolve(node)
    if (path.isNotEmpty()) into.add(Leaf("$type:$path", spec))
    when (spec["type"]?.jsonPrimitive?.content) {
        "object" -> {
            spec["properties"]?.jsonObject?.forEach { (key, child) ->
                collect(child.jsonObject, type, if (path.isEmpty()) key else "$path.$key", into)
            }
        }

        "array" -> {
            collect(spec.getValue("items").jsonObject, type, "$path[]", into)
        }
    }
}

/** Every node of every message body and of the envelope fields `id`, `corr`, `ts`, `lane`: leaves and containers. */
internal val nodes: List<Leaf> =
    buildList {
        val envelope = schema.getValue("properties").jsonObject
        for (key in listOf("id", "corr", "ts", "lane")) collect(envelope.getValue(key).jsonObject, "*", key, this)
        for ((name, def) in defs) {
            if (name.startsWith("body.")) collect(def.jsonObject, name.removePrefix("body."), "", this)
        }
    }

/** The nodes that are neither an object nor an array. */
internal val leaves: List<Leaf> =
    nodes.filter { it.node["type"]?.jsonPrimitive?.content !in setOf("object", "array") }

internal fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.content
