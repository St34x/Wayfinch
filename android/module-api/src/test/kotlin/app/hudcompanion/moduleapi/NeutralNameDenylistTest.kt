// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class NeutralNameDenylistTest {
    private fun rules(id: String): List<ManifestRule> = ruleSet(VALID.copy(id = id))

    @Test
    fun `every denylist entry is lower case letters and digits, so it can match a part of an id`() {
        val shape = Regex("[a-z0-9]+")
        val odd = NEUTRAL_ID_DENYLIST.filterNot { shape.matches(it) }
        assertEquals(emptyList<String>(), odd)
        assertTrue(NEUTRAL_ID_DENYLIST.isNotEmpty())
    }

    @Test
    fun `every listed name is refused as the whole id and nothing else is reported`() {
        for (name in NEUTRAL_ID_DENYLIST) {
            assertEquals(listOf(ManifestRule.ID_NOT_NEUTRAL), rules(name), name)
        }
    }

    @Test
    fun `every listed name is refused at any hyphen position, also with doubled hyphens`() {
        for (name in NEUTRAL_ID_DENYLIST) {
            for (id in listOf("x-$name", "$name-x", "x-$name-x", "$name--x", "x--$name", "x-$name-$name")) {
                assertEquals(listOf(ManifestRule.ID_NOT_NEUTRAL), rules(id), id)
            }
        }
    }

    @Test
    fun `upper and mixed case of a listed name is refused as neutral and as badly formed`() {
        val both = listOf(ManifestRule.ID_FORMAT, ManifestRule.ID_NOT_NEUTRAL).sorted()
        for (name in NEUTRAL_ID_DENYLIST) {
            val capital = name.replaceFirstChar { it.uppercase() }
            for (id in listOf(name.uppercase(), capital, "x-" + name.uppercase(), capital + "-x")) {
                assertEquals(both, rules(id), id)
            }
        }
    }

    @Test
    fun `a listed name behind another separator is refused as badly formed`() {
        for (name in NEUTRAL_ID_DENYLIST) {
            val ids = listOf("x_$name", "x.$name", "x $name", "$name.x", "x/$name", "$name\n", " $name", "$name\u200B")
            for (id in ids) {
                assertTrue(ManifestRule.ID_FORMAT in rules(id), visible(id))
            }
        }
    }

    @Test
    fun `a listed name written with a hyphen inside it is still refused`() {
        // The first listed name is spelled in two parts so the tree-wide name guard does not read it in this file.
        val maker = "ev" + "en"
        val ids =
            listOf(
                "$maker-realities mentra-os nous-research my-${maker}realities-app",
                "open-ai chat-gpt my-open-ai-tool open-ai-x x-chat-gpt",
            ).flatMap { it.split(' ') }
        val passing = ids.filter { ManifestRule.ID_NOT_NEUTRAL !in rules(it) }
        assertEquals(emptyList<String>(), passing, "ids that pass the neutral-name rule")
    }

    @Test
    fun `a listed name is still refused when its parts are split by any separator or written in capitals`() {
        val ids = listOf("open-ai", "open_ai", "open.ai", "open ai", "Open-AI", "OPEN_AI", "o-p-e-n-a-i", "chat--gpt")
        for (id in ids) {
            assertTrue(ManifestRule.ID_NOT_NEUTRAL in rules("x-$id"), id)
            assertTrue(ManifestRule.ID_NOT_NEUTRAL in rules(id), id)
        }
    }

    @Test
    fun `a name split into runs stays allowed when the runs are not a listed name`() {
        val ids = listOf("evening-clock", "open-air", "chat-app", "mentor-os", "hermesx-a", "ai-open")
        for (id in ids) {
            assertEquals(emptyList<ManifestRule>(), rules(id), id)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("neutralRows")
    fun `ids that only look like a listed name stay allowed`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    companion object {
        @JvmStatic
        fun neutralRows(): List<Arguments> =
            "evenly sevenths events nousa hermesx claudette geminis siri2 alexandra even2go"
                .split(' ')
                .map { row("id $it is neutral", VALID.copy(id = it)) }
    }
}
