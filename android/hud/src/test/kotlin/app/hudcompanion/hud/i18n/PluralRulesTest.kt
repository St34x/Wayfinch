// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluralRulesTest {
    private fun categories(
        language: String,
        vararg numbers: Int,
    ): List<PluralCategory?> = numbers.map { PluralRules.select(language, it) }

    @Test
    fun `en has one for 1 only`() {
        val expected = listOf(PluralCategory.OTHER, PluralCategory.ONE, PluralCategory.OTHER, PluralCategory.OTHER)
        assertEquals(expected, categories("en", 0, 1, 2, 11))
    }

    @Test
    fun `fr has one for 0 and 1`() {
        val expected = listOf(PluralCategory.ONE, PluralCategory.ONE, PluralCategory.OTHER, PluralCategory.OTHER)
        assertEquals(expected, categories("fr", 0, 1, 2, 100))
    }

    @Test
    fun `ru and uk follow one few many`() {
        val one = listOf(1, 21, 31, 101, 1001)
        val few = listOf(2, 3, 4, 22, 23, 24, 102, 104)
        val many = listOf(0, 5, 9, 10, 11, 12, 13, 14, 15, 19, 20, 25, 30, 100, 111, 112, 113, 114, 1000)
        for (language in listOf("ru", "uk")) {
            assertTrue(categories(language, *one.toIntArray()).all { it == PluralCategory.ONE }, "$language one")
            assertTrue(categories(language, *few.toIntArray()).all { it == PluralCategory.FEW }, "$language few")
            assertTrue(categories(language, *many.toIntArray()).all { it == PluralCategory.MANY }, "$language many")
        }
    }

    @Test
    fun `the sign does not matter`() {
        assertEquals(PluralCategory.ONE, PluralRules.select("en", -1))
        assertEquals(PluralCategory.FEW, PluralRules.select("ru", -22))
        assertEquals(PluralCategory.MANY, PluralRules.select("ru", Int.MIN_VALUE))
    }

    @Test
    fun `a region or case in the tag does not matter`() {
        assertEquals("ru", PluralRules.language("ru-RU"))
        assertEquals("uk", PluralRules.language("UK_ua"))
        assertEquals(PluralCategory.FEW, PluralRules.select("ru-RU", 3))
    }

    @Test
    fun `a language without a row has no rule`() {
        assertNull(PluralRules.select("de", 1))
        assertNull(PluralRules.categories("de"))
        assertTrue(!PluralRules.supports("de"))
        assertTrue(PluralRules.supports("fr-CA"))
    }

    @Test
    fun `categories of each row`() {
        assertEquals(setOf(PluralCategory.ONE, PluralCategory.OTHER), PluralRules.categories("en"))
        assertEquals(4, PluralRules.categories("ru")?.size)
        assertEquals(PluralRules.categories("ru"), PluralRules.categories("uk"))
    }

    @Test
    fun `quantity names round trip`() {
        for (category in PluralCategory.entries) {
            assertEquals(category, PluralCategory.ofQuantity(category.quantity))
        }
        assertNull(PluralCategory.ofQuantity("several"))
    }
}
