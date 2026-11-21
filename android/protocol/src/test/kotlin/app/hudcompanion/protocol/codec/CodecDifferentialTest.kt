// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A refusal or acceptance the Kotlin codec gives that differs from the Python reference, pinned with its finding. */
private class Divergence(
    val kotlin: String,
    val finding: String,
)

private val directions = listOf(Direction.D2S to "d", Direction.S2D to "s")

/** `divergences.tsv`: `case name<TAB>d|s<TAB>Kotlin verdict<TAB>id`, one per line. */
private val pinned: Map<String, Divergence> by lazy {
    val stream = DifferentialCase::class.java.getResourceAsStream("/codec-differential/divergences.tsv")
    val text = stream?.readBytes()?.decodeToString().orEmpty()
    val lines = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
    lines.associate { line ->
        val cells = line.split('\t')
        "${cells[0]}|${cells[1]}" to Divergence(cells[2], cells[3])
    }
}

/** The only differences left: codes of frames both stacks refuse, and the keywords the README lists as not checked. */
private val documentedKinds =
    setOf(
        "ORD-seq-vs-schema",
        "ORD-schema-maxLength-first",
        "DOC-dup-code",
        "CNT-lone-surrogate-size",
        "DOC-minLength",
        "DOC-minItems",
        "DOC-uniqueItems",
        "DOC-tie-keywords",
    )

/**
 * The Kotlin codec against the Python reference (`hermes-plugin/glasses/envelope.py`), frame by frame. `d` is the
 * device-to-server verdict (`inspect(text, D2S)` against `decode`), `s` the server-to-device one (`inspect(text, S2D)`
 * against the decode pipeline with the sender's rules). A difference must be pinned in `divergences.tsv` with the
 * Kotlin verdict it has today, so a fix shows up as a failing "still diverges" test.
 */
class CodecDifferentialTest {
    @Test
    fun `the corpus is read whole and holds the tricky inputs`() {
        val groups = differentialCorpus.map { it.name.substringBefore('/') }.toSet()
        val expected = setOf("fixture", "depth", "cap", "bytes", "surrogate", "dup", "number", "seq", "ts", "bidi")
        assertTrue(groups.containsAll(expected), "missing groups: ${expected - groups}")
        assertTrue(differentialCorpus.size > 1500, "only ${differentialCorpus.size} cases")
        val lone = differentialCorpus.first { it.name == "surrogate/msg.in.text-raw-lone-high" }
        assertTrue(lone.text.contains('\ud800'), "the lone surrogate of the corpus did not survive the reader")
        val full = differentialCorpus.first { it.name == "cap/msg.in-pad-65536" }
        assertEquals(65_536, full.text.encodeToByteArray().size)
    }

    private fun compareAll(): List<String> {
        val mismatches = mutableListOf<String>()
        for (case in differentialCorpus) {
            for ((direction, side) in directions) {
                val reference = if (side == "d") case.device else case.server
                val actual = verdictOf(case.text, direction)
                val expected = pinned["${case.name}|$side"]?.kotlin ?: reference
                if (actual != expected) {
                    mismatches += "${case.name}\t$side\tpython=$reference\tkotlin=$actual\tsize=${case.text.length}"
                }
            }
        }
        return mismatches
    }

    @Test
    fun `the Kotlin codec gives the Python verdict on every frame of the corpus`() {
        // one 1 MiB thread (an Android worker thread): a stack overflow is then the same everywhere
        val mismatches = onStack(THREAD_STACK_KB) { compareAll() }
        println("DIFFERENTIAL cases=${differentialCorpus.size} mismatches=${mismatches.size} pinned=${pinned.size}")
        mismatches.forEach { println("MISMATCH\t$it") }
        val message = "${mismatches.size} disagreements with the Python reference:\n" + mismatches.joinToString("\n")
        assertTrue(mismatches.isEmpty(), message)
    }

    @Test
    fun `every pinned divergence still diverges from the Python verdict`() {
        val byName = differentialCorpus.associateBy { it.name }
        for ((key, divergence) in pinned) {
            val (name, side) = key.split('|')
            val case = byName.getValue(name)
            val reference = if (side == "d") case.device else case.server
            assertTrue(reference != divergence.kotlin, "$key (${divergence.finding}) now agrees with Python: unpin it")
        }
    }

    @Test
    fun `only code-order differences and the documented keywords are pinned, and no pinned verdict is a throw`() {
        val unknown = pinned.values.map { it.finding }.toSet() - documentedKinds
        assertTrue(unknown.isEmpty(), "pinned kinds that are not documented: $unknown")
        val thrown = pinned.filterValues { it.kotlin.startsWith("THROWN") }.keys
        assertTrue(thrown.isEmpty(), "pinned throws: $thrown")
    }
}
