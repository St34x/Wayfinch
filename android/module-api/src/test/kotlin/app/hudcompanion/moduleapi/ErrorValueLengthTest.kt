// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An error carries the offending value, cut to 128 characters: a huge manifest field does not fill the result. */
class ErrorValueLengthTest {
    private val big = "a".repeat(1_000_000)
    private val blank = " ".repeat(1_000_000)

    private fun hugeEverywhere(): ModuleManifest =
        VALID.copy(
            id = big,
            version = big,
            permissions = listOf(big, big),
            networkHosts = listOf("$big.com"),
            reads = listOf(big),
            input = listOf("stop$blank"),
            requires = listOf(big, "b".repeat(1_000_000), "b".repeat(1_000_000)),
            permissionReasonKeys = mapOf("c".repeat(1_000_000) to "k"),
            hostReasonKeys = mapOf("$big.com" to "k"),
            readReasonKeys = mapOf(big to "k"),
            nameKey = blank,
            skills = listOf(big),
            serverCounterpart = "d".repeat(1_000_000),
            attributionUrl = "http://$big",
        )

    @Test
    fun `no error value is longer than 128 characters, however long the field`() {
        val errors = validate(hugeEverywhere())
        val long = errors.filter { it.value.length > MAX_TEXT }.map { "${it.rule} ${it.field} ${it.value.length}" }
        assertEquals(emptyList<String>(), long)
    }

    @Test
    fun `the huge manifest breaks every rule that carries a text value`() {
        val rules = validate(hugeEverywhere()).map { it.rule }.toSet()
        val expected =
            setOf(
                ManifestRule.ID_FORMAT,
                ManifestRule.VERSION_NOT_SEMVER,
                ManifestRule.HOST_FORMAT,
                ManifestRule.READ_UNKNOWN,
                ManifestRule.INPUT_RESERVED,
                ManifestRule.REQUIRES_SELF,
                ManifestRule.REQUIRES_DUPLICATE,
                ManifestRule.REASON_MISSING,
                ManifestRule.REASON_UNDECLARED,
                ManifestRule.ATTRIBUTION_URL_REFUSED,
                ManifestRule.FIELD_BLANK,
                ManifestRule.SKILL_FORMAT,
                ManifestRule.SERVER_COUNTERPART_MISMATCH,
                ManifestRule.LIST_DUPLICATE,
            )
        assertEquals(emptySet<ManifestRule>(), expected - rules)
    }

    @Test
    fun `a value of 128 characters is kept whole and a longer one is cut to its first 128`() {
        val exact = "e".repeat(128)
        val longer = "f".repeat(129)
        assertEquals(exact, validate(VALID.copy(version = exact)).single().value)
        assertEquals(longer.take(128), validate(VALID.copy(version = longer)).single().value)
        assertTrue(validate(VALID.copy(id = "g".repeat(200))).all { it.value.length <= MAX_TEXT })
    }
}
