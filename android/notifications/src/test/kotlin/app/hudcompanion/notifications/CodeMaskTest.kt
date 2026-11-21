// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CodeMaskTest {
    private fun masked(text: String) = CodeMask.mask(text).first

    @Test
    fun `digit runs of 4 to 10 with at most one space or dash inside are masked`() {
        assertEquals("Your code ••••", masked("Your code 482913"))
        assertEquals("•••• and ••••", masked("4829 and 1234567890"))
        assertEquals("code ••••.", masked("code 482 913."))
        assertEquals("code ••••", masked("code 4829-13"))
        assertEquals("ID-••••", masked("ID-1234"))
        assertEquals("abc••••def", masked("abc1234def"))
        assertEquals(2 to 2, CodeMask.mask("1234 x 5678").let { it.second to it.first.count { c -> c == ' ' } })
    }

    @Test
    fun `short and long runs stay`() {
        assertEquals("pin 123", masked("pin 123"))
        assertEquals("+49123456789012", masked("+49123456789012"))
        assertEquals("12345678901", masked("12345678901"))
    }

    @Test
    fun `clock times, dates and amounts with a decimal or currency sign stay`() {
        val kept =
            listOf(
                "at 12:30",
                "at 12:30:45",
                "on 2026-11-15",
                "on 15.11.2026",
                "on 15/11/2026",
                "pay 1234.50",
                "pay 1,234.50",
                "pay 1 234,56",
                "pay \$1234",
                "pay 1234 €",
                "pay 1234€",
                "pay ₽ 5000",
            )
        for (text in kept) assertEquals(text, masked(text), text)
        assertEquals("at 12:30 ••••", masked("at 12:30 4829"))
    }

    @Test
    fun `the count is the number of runs masked`() {
        assertEquals(0, CodeMask.mask("no digits").second)
        assertEquals(3, CodeMask.mask("1111 2222-3 4444").second)
    }
}
