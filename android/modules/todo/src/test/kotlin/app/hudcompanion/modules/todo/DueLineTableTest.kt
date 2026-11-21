// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.Locale

/** The due-line table of the dashboard design (section 3.3), checked at its edges. Today is Wed 11 Nov 2026. */
class DueLineTableTest {
    private val now = LocalDateTime.of(2026, 11, 11, 12, 0)

    private fun at(
        month: Int,
        day: Int,
        hour: Int = 9,
        minute: Int = 30,
    ) = LocalDateTime.of(2026, month, day, hour, minute)

    @Test
    fun `today, tomorrow, the next six days and later each take their form`() {
        assertEquals("Today, 18:00", dueLine(at(11, 11, 18, 0), now))
        assertEquals("Tmr, 09:30", dueLine(at(11, 12), now))
        assertEquals("Fri, 10:00", dueLine(at(11, 13, 10, 0), now))
        assertEquals("Tue, 09:30", dueLine(at(11, 17), now), "day 6 still reads as a weekday")
        assertEquals("Nov 18, 09:30", dueLine(at(11, 18), now), "day 7 reads as a date")
        assertEquals("Dec 5, 08:05", dueLine(at(12, 5, 8, 5), now), "no zero padding of the day, padded time")
        assertEquals("Jan 2, 00:00", dueLine(LocalDateTime.of(2027, 1, 2, 0, 0), now))
    }

    @Test
    fun `the calendar day decides, not 24 hours, and a year or month change keeps the form`() {
        val lateNight = LocalDateTime.of(2026, 11, 11, 23, 59)
        assertEquals("Tmr, 00:00", dueLine(LocalDateTime.of(2026, 11, 12, 0, 0), lateNight))
        assertEquals("Today, 23:59", dueLine(lateNight, LocalDateTime.of(2026, 11, 11, 0, 0)))
        val newYear = LocalDateTime.of(2026, 12, 30, 12, 0)
        assertEquals("Tmr, 08:00", dueLine(LocalDateTime.of(2026, 12, 31, 8, 0), newYear))
        assertEquals("Fri, 08:00", dueLine(LocalDateTime.of(2027, 1, 1, 8, 0), newYear))
        assertEquals("Sat, 08:00", dueLine(LocalDateTime.of(2027, 1, 2, 8, 0), newYear))
        assertEquals("Mar 1, 08:00", dueLine(LocalDateTime.of(2028, 3, 1, 8, 0), LocalDateTime.of(2028, 2, 20, 8, 0)))
    }

    @Test
    fun `a past due time takes the exclamation mark in front of the same form and the exact now does not`() {
        assertEquals("! Today, 11:59", dueLine(at(11, 11, 11, 59), now))
        assertEquals("Today, 12:00", dueLine(at(11, 11, 12, 0), now))
        assertEquals("Today, 12:01", dueLine(at(11, 11, 12, 1), now))
        assertEquals("! Mon, 09:30", dueLine(at(11, 9), now))
        assertEquals("! Nov 3, 09:30", dueLine(at(11, 3), now))
    }

    @Test
    fun `the words are English whatever the device language`() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("Fri, 10:00", dueLine(at(11, 13, 10, 0), now))
            assertEquals("Dec 5, 08:05", dueLine(at(12, 5, 8, 5), now))
        } finally {
            Locale.setDefault(saved)
        }
    }
}
