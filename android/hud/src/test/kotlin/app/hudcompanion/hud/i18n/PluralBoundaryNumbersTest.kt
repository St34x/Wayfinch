// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private val ONE = PluralCategory.ONE
private val FEW = PluralCategory.FEW
private val MANY = PluralCategory.MANY
private val OTHER = PluralCategory.OTHER

class PluralBoundaryNumbersTest {
    private fun assertRow(
        language: String,
        expected: Map<Int, PluralCategory>,
    ) {
        for ((n, category) in expected) {
            assertEquals(category, PluralRules.select(language, n), "$language $n")
        }
    }

    @Test
    fun `en gives one for exactly 1 and other for every other whole number`() {
        assertRow(
            "en",
            mapOf(0 to OTHER, 1 to ONE, 2 to OTHER, 11 to OTHER, 21 to OTHER, 101 to OTHER, 1000 to OTHER),
        )
    }

    @Test
    fun `fr gives one for 0 and 1 and other from 2 on`() {
        assertRow("fr", mapOf(0 to ONE, 1 to ONE, 2 to OTHER, 11 to OTHER, 21 to OTHER, 100 to OTHER))
    }

    @Test
    fun `ru and uk teens 11 to 14 are many never one or few`() {
        for (language in listOf("ru", "uk")) {
            assertRow(language, mapOf(11 to MANY, 12 to MANY, 13 to MANY, 14 to MANY, 15 to MANY))
            assertRow(language, mapOf(111 to MANY, 112 to MANY, 113 to MANY, 114 to MANY, 211 to MANY))
        }
    }

    @Test
    fun `ru and uk use the last digit outside the teens`() {
        for (language in listOf("ru", "uk")) {
            assertRow(language, mapOf(1 to ONE, 21 to ONE, 31 to ONE, 101 to ONE, 1001 to ONE, 121 to ONE))
            assertRow(language, mapOf(2 to FEW, 3 to FEW, 4 to FEW, 22 to FEW, 24 to FEW, 102 to FEW, 134 to FEW))
            assertRow(language, mapOf(0 to MANY, 5 to MANY, 9 to MANY, 10 to MANY, 20 to MANY, 25 to MANY, 100 to MANY))
        }
    }

    @Test
    fun `ru and uk never answer other for a whole number`() {
        for (n in -2_000..2_000) {
            for (language in listOf("ru", "uk")) {
                val category = PluralRules.select(language, n)
                assertEquals(true, category == ONE || category == FEW || category == MANY, "$language $n is $category")
            }
        }
    }

    @Test
    fun `ru table matches the CLDR formula for 0 to 1000 and for the int extremes`() {
        for (n in 0..1000) {
            val expected =
                when {
                    n % 10 == 1 && n % 100 != 11 -> ONE
                    n % 10 in 2..4 && n % 100 !in 12..14 -> FEW
                    else -> MANY
                }
            assertEquals(expected, PluralRules.select("ru", n), "ru $n")
        }
        assertEquals(MANY, PluralRules.select("ru", Int.MAX_VALUE)) // 2147483647 ends in 7
        assertEquals(FEW, PluralRules.select("ru", Int.MAX_VALUE - 5)) // 2147483642 ends in 42
        assertEquals(ONE, PluralRules.select("ru", Int.MAX_VALUE - 6)) // 2147483641 ends in 41
    }

    @Test
    fun `the int minimum does not overflow and a negative number follows its absolute value`() {
        assertEquals(PluralRules.select("ru", 2), PluralRules.select("ru", -2))
        assertEquals(PluralRules.select("ru", 21), PluralRules.select("ru", -21))
        assertEquals(PluralRules.select("fr", 1), PluralRules.select("fr", -1))
        // Int.MIN_VALUE = -2147483648: absolute value ends in 48 -> last digit 8 -> many in ru, other in en and fr
        assertEquals(MANY, PluralRules.select("ru", Int.MIN_VALUE))
        assertEquals(OTHER, PluralRules.select("en", Int.MIN_VALUE))
    }

    @Test
    fun `seconds read through the catalogs gives the form of the language`() {
        val loader = HudCatalog::class.java.classLoader
        val ru = HudCatalog.load("ru", loader)
        val expected =
            mapOf(
                0 to "0 секунд",
                1 to "1 секунда",
                2 to "2 секунды",
                4 to "4 секунды",
                5 to "5 секунд",
                11 to "11 секунд",
                12 to "12 секунд",
                14 to "14 секунд",
                21 to "21 секунда",
                22 to "22 секунды",
                111 to "111 секунд",
                101 to "101 секунда",
            )
        for ((n, text) in expected) assertEquals(text, ru.plural(HudMsg.SECONDS, n), "ru $n")
        val uk = HudCatalog.load("uk", loader)
        assertEquals("21 секунда", uk.plural("seconds", 21))
        assertEquals("13 секунд", uk.plural("seconds", 13))
        assertEquals("3 секунди", uk.plural("seconds", 3))
        val fr = HudCatalog.load("fr", loader)
        assertEquals("0 seconde", fr.plural("seconds", 0))
        assertEquals("1 seconde", fr.plural("seconds", 1))
        assertEquals("21 secondes", fr.plural("seconds", 21))
        val en = HudCatalog.load("en", loader)
        assertEquals("1 s", en.plural("seconds", 1))
        assertEquals("2 s", en.plural("seconds", 2))
        assertEquals("0 s", en.plural("seconds", 0))
        assertEquals("-1 s", en.plural("seconds", -1))
    }

    @Test
    fun `a locale tag with region script case or underscore picks the same row`() {
        for (tag in listOf("ru", "RU", "ru-RU", "ru_RU", "Ru-Cyrl-UA", "ru-u-nu-latn")) {
            assertEquals(MANY, PluralRules.select(tag, 12), tag)
            assertEquals(ONE, PluralRules.select(tag, 31), tag)
        }
        assertEquals(null, PluralRules.select("", 1))
        assertEquals(null, PluralRules.select("xx", 1))
        assertEquals(null, PluralRules.select("-", 1))
    }
}
