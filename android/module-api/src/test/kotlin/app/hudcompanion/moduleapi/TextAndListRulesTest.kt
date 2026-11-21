// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** Display keys are present and bounded (128 characters); a list names each entry once. */
class TextAndListRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `text and list rows break exactly the expected rules`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestRule>,
    ) {
        assertEquals(expected.sorted(), ruleSet(manifest), name)
    }

    @Test
    fun `a blank key is reported with the name of its field`() {
        val manifest = VALID.copy(nameKey = "", summaryKey = " ", iconKey = "\t", category = "\u00A0")
        val fields = validate(manifest).map { it.rule to it.field }
        val expected = listOf("nameKey", "summaryKey", "iconKey", "category").map { ManifestRule.FIELD_BLANK to it }
        assertEquals(expected, fields)
    }

    @Test
    fun `a repeated entry is reported once with its value, whatever the count`() {
        val errors = validate(VALID.copy(input = listOf("tap", "tap", "tap")))
        assertEquals(listOf(ManifestError(ManifestRule.LIST_DUPLICATE, "input", "tap")), errors)
    }

    @Test
    fun `an over-long value is cut in the error, so the error stays small`() {
        val errors = validate(VALID.copy(nameKey = "k".repeat(1_000_000)))
        assertEquals(listOf(ManifestRule.FIELD_TOO_LONG), errors.map { it.rule })
        assertEquals(128, errors.single().value.length)
    }

    companion object {
        private val BLANK = ManifestRule.FIELD_BLANK
        private val LONG = ManifestRule.FIELD_TOO_LONG
        private val DUPLICATE = ManifestRule.LIST_DUPLICATE
        private val max = "k".repeat(128)
        private val over = "k".repeat(129)

        @JvmStatic
        fun rows(): List<Arguments> = blankRows() + longRows() + duplicateRows()

        private fun blankRows(): List<Arguments> =
            listOf(
                row("empty nameKey", VALID.copy(nameKey = ""), BLANK),
                row("blank summaryKey", VALID.copy(summaryKey = "   "), BLANK),
                row("empty iconKey", VALID.copy(iconKey = ""), BLANK),
                row("empty category", VALID.copy(category = ""), BLANK),
                row("no optional keys", VALID.copy(privacyNoteKey = null, attributionKey = null)),
            )

        private fun longRows(): List<Arguments> =
            listOf(
                row("nameKey of 128", VALID.copy(nameKey = max)),
                row("nameKey of 129", VALID.copy(nameKey = over), LONG),
                row("summaryKey of 129", VALID.copy(summaryKey = over), LONG),
                row("iconKey of 129", VALID.copy(iconKey = over), LONG),
                row("category of 129", VALID.copy(category = over), LONG),
                row("privacyNoteKey of 129", VALID.copy(privacyNoteKey = over), LONG),
                row("attributionKey of 129", VALID.copy(attributionKey = over), LONG),
                row("reason key text of 129", VALID.copy(hostReasonKeys = mapOf("api.example.com" to over)), LONG),
                row("permission of 129", withPermission(over), LONG),
                row("input of 129", VALID.copy(input = listOf(over)), LONG),
            )

        private fun withPermission(name: String): ModuleManifest =
            VALID.copy(permissions = listOf(name), permissionReasonKeys = mapOf(name to "k"))

        private fun duplicateRows(): List<Arguments> {
            val twice = listOf("*.x.com", "*.x.com")
            val badHost = VALID.copy(networkHosts = twice, hostReasonKeys = mapOf("*.x.com" to "k"))
            val hosts = List(2) { "api.example.com" }
            return listOf(
                row("reads twice", withReads("clock", "clock"), DUPLICATE),
                row("hosts twice", VALID.copy(networkHosts = hosts), DUPLICATE),
                row("permissions twice", withPermission("p.q").copy(permissions = listOf("p.q", "p.q")), DUPLICATE),
                row("regions twice", VALID.copy(regions = listOf(Region.FACE, Region.FACE)), DUPLICATE),
                row("input twice", VALID.copy(input = listOf("tap", "tap")), DUPLICATE),
                row("two different inputs", VALID.copy(input = listOf("tap", "swipe"))),
                row("a bad host twice", badHost, ManifestRule.HOST_WILDCARD, ManifestRule.HOST_WILDCARD, DUPLICATE),
            )
        }
    }
}
