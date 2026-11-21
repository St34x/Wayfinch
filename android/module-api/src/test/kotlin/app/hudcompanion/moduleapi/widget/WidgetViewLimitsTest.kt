// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** How many rows a card and a full page keep, for every height and length a module can hand over. */
class WidgetViewLimitsTest {
    private fun rows(count: Int) = List(count) { "row $it" }

    @ParameterizedTest(name = "a card of {0} lines shows {1} of 20 rows")
    @CsvSource(
        "-2147483648, 0",
        "-1, 0",
        "0, 0",
        "1, 1",
        "7, 7",
        "8, 8",
        "9, 8",
        "100, 8",
        "2147483647, 8",
    )
    fun `a card shows the lines it has and never more than eight`(
        lines: Int,
        expected: Int,
    ) {
        assertEquals(rows(expected), CardView(rows(20)).shown(lines))
    }

    @ParameterizedTest(name = "{0} rows on a card of 5 lines show {1}")
    @CsvSource("0, 0", "1, 1", "4, 4", "5, 5", "6, 5", "8, 5", "9, 5")
    fun `a card with fewer rows than lines shows them all, with more it is cut at the lines`(
        count: Int,
        expected: Int,
    ) {
        assertEquals(rows(expected), CardView(rows(count)).shown(5))
    }

    @ParameterizedTest(name = "a full view of {0} rows keeps {1}")
    @CsvSource("0, 0", "1, 1", "40, 40", "199, 199", "200, 200", "201, 200", "10000, 200", "1000000, 200")
    fun `a full view keeps its rows up to the cap and drops the rest`(
        count: Int,
        expected: Int,
    ) {
        assertEquals(rows(expected), FullView(rows(count)).shown())
    }

    @Test
    fun `the full view cap leaves room for the 40 row page of the acceptance text`() {
        assertTrue(MAX_FULL_ROWS >= 40)
        assertEquals(8, MAX_CARD_LINES)
    }

    @Test
    fun `the rows kept are the first ones in their order, empty and repeated rows included`() {
        val source = listOf("a", "", "a", " ", "b")
        assertEquals(source, CardView(source).shown(8))
        assertEquals(source.take(3), CardView(source).shown(3))
        assertEquals(source, FullView(source).shown())
    }

    @Test
    fun `what is shown is a copy, a later change of the module's list does not reach it`() {
        val source = mutableListOf("a", "b", "c")
        val card = CardView(source).shown(8)
        val page = FullView(source).shown()
        source[0] = "changed"
        source += "d"
        assertEquals(listOf("a", "b", "c"), card)
        assertEquals(listOf("a", "b", "c"), page)
    }

    @Test
    fun `a list that claims Int MAX_VALUE rows is read only up to the cap`() {
        val card = LazyRows(Int.MAX_VALUE)
        assertEquals(MAX_CARD_LINES, CardView(card).shown(Int.MAX_VALUE).size)
        assertEquals(MAX_CARD_LINES, card.reads)
        val page = LazyRows(Int.MAX_VALUE)
        assertEquals(MAX_FULL_ROWS, FullView(page).shown().size)
        assertEquals(MAX_FULL_ROWS, page.reads)
    }

    @Test
    fun `a row is plain text kept whole, its length and content are the compositor's to judge`() {
        val long = "w".repeat(1_000_000)
        val odd = "line one\nline two\u0000\u001b[31m"
        assertEquals(listOf(long, odd), CardView(listOf(long, odd)).shown(2))
        assertEquals(listOf(long, odd), FullView(listOf(long, odd)).shown())
    }

    @Test
    fun `asking twice gives the same rows`() {
        val view = FullView(rows(500))
        assertEquals(view.shown(), view.shown())
        val card = CardView(rows(500))
        assertEquals(card.shown(6), card.shown(6))
    }
}
