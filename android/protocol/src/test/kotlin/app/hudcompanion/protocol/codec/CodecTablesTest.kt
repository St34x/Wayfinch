// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.deviceToServerTypes
import app.hudcompanion.protocol.generated.serverToDeviceTypes
import app.hudcompanion.protocol.indexEntries
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val BIDI_CLASS = """[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]"""

/** The codec tables against the three places that state the same numbers: schema, `protocol/README.md`, fixtures. */
class CodecTablesTest {
    private val readme = property("protocol.readme").readLines()

    private fun tableRows(header: String): List<List<String>> =
        readme
            .dropWhile { !it.startsWith(header) }
            .drop(2)
            .takeWhile { it.startsWith("|") }
            .map { row -> row.trim('|').split('|').map { it.trim() } }

    private fun fieldOf(name: String): String {
        val type = typeDirections.keys.filter { name.startsWith("$it.") }.maxBy { it.length }
        return "$type:${name.removePrefix("$type.")}"
    }

    @Test
    fun `the limits table of the README is the byte limit table of the codec`() {
        val rows = tableRows("| field | max UTF-8 bytes |")
        val fromReadme = mutableMapOf<String, Int>()
        for ((cell, limit) in rows) {
            if (" with " in cell) continue
            Regex("`([^`]+)`").findAll(cell).forEach { fromReadme[fieldOf(it.groupValues[1])] = limit.toInt() }
        }
        assertEquals(byteLimits.toSortedMap(), fromReadme.toSortedMap())
        val withLongRef = rows.single { " with " in it[0] }
        assertEquals(LONG_REF_TEXT_BYTES, withLongRef[1].toInt())
        assertTrue(withLongRef[0].contains("msg.out.text") && withLongRef[0].contains("longRef"), withLongRef[0])
    }

    @Test
    fun `every maxLength of the schema is the limit row of its field or the maxLength of its pattern`() {
        val strings = leaves.filter { it.node.text("type") == "string" && it.node.text("maxLength") != null }
        assertTrue(strings.size > 50, "string leaves found: ${strings.size}")
        val patternOf =
            patternFields.flatMap { (name, fields) -> fields.split(' ').map { it to patterns.getValue(name) } }.toMap()
        for (leaf in strings) {
            val row = byteLimits[leaf.field]
            val maxLength = leaf.node.text("maxLength")?.toInt()
            if (row == null) {
                val pattern = patternOf[leaf.field]
                assertNotNull(pattern, "${leaf.field}: a maxLength, no limit row, no pattern")
                assertEquals(maxLength, pattern?.maxChars, "${leaf.field}: the pattern's own bound is not the schema's")
            } else {
                assertEquals(maxLength, row, leaf.field)
            }
        }
        val known = leaves.map { it.field }.toSet()
        assertEquals(emptySet<String>(), byteLimits.keys - known, "limit rows without a schema field")
    }

    @Test
    fun `the direction table is the direction column of the README and the type enum of the schema`() {
        val fromReadme =
            tableRows("| type | dir | body").associate { row ->
                val dirs =
                    when (row[1]) {
                        "D→S" -> setOf(Direction.D2S)
                        "S→D" -> setOf(Direction.S2D)
                        else -> Direction.entries.toSet()
                    }
                row[0].trim('`') to dirs
            }
        assertEquals(fromReadme.toSortedMap(), typeDirections.toSortedMap())
        val enum =
            schema
                .getValue("properties")
                .jsonObject
                .getValue("type")
                .jsonObject
                .getValue("enum")
                .jsonArray
        assertEquals(enum.map { it.jsonPrimitive.content }.sorted(), typeDirections.keys.sorted())
        assertEquals(deviceToServerTypes, typeDirections.filterValues { Direction.D2S in it }.keys)
        assertEquals(serverToDeviceTypes, typeDirections.filterValues { Direction.S2D in it }.keys)
        for (entry in indexEntries("valid")) {
            val row = typeDirections.getValue(entry.string("type"))
            val dirs = directionsOf(entry.string("dir")).toSet()
            assertTrue(row.containsAll(dirs), entry.string("file"))
            if (row.size == 1) assertEquals(row, dirs, entry.string("file"))
        }
    }

    @Test
    fun `the pattern table covers exactly the patterned fields of the schema with the schema's patterns`() {
        val byField = patternFields.flatMap { (name, fields) -> fields.split(' ').map { it to name } }.toMap()
        assertEquals(patternFields.values.sumOf { it.split(' ').size }, byField.size, "a field is in two patterns")
        val patterned = leaves.filter { it.node.containsKey("pattern") }
        assertEquals(patterned.map { it.field }.sorted(), byField.keys.sorted())
        for (leaf in patterned) {
            val pattern = patterns.getValue(byField.getValue(leaf.field))
            assertEquals(leaf.node.text("pattern"), "^${pattern.schema}$", leaf.field)
            assertEquals(leaf.node.text("maxLength")?.toInt(), pattern.maxChars, leaf.field)
        }
        assertEquals(patterns.keys, patternFields.keys)
    }

    @Test
    fun `the bidi fields are the schema fields that refuse the bidi controls`() {
        val refusing = leaves.filter { it.node["not"]?.jsonObject?.text("pattern") == BIDI_CLASS }
        assertEquals(refusing.map { it.field }.sorted(), BIDI_FIELDS.split(' ').sorted())
        assertEquals(BIDI_CLASS, bidiControls.pattern)
    }

    @Test
    fun `the number table is the minimum and maximum of every number field of the schema`() {
        val numbers = leaves.filter { it.node.text("type") == "number" }
        assertEquals(numbers.map { it.field }.sorted(), numberLimits.keys.sorted())
        for (leaf in numbers) {
            val limits = numberLimits.getValue(leaf.field)
            assertEquals(leaf.node.text("minimum")?.toDouble(), limits.start, leaf.field)
            assertEquals(leaf.node.text("maximum")?.toDouble(), limits.endInclusive, leaf.field)
        }
    }

    @Test
    fun `every message type of the schema has a body definition and a table row`() {
        val bodies = defs.keys.filter { it.startsWith("body.") }.map { it.removePrefix("body.") }
        assertEquals(bodies.sorted(), typeDirections.keys.sorted())
    }
}
