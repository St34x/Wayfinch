// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Each change of the link notification's text is one line of the glasses log; an unchanged text writes none. */
class NotifyTextLogTest {
    private val formats =
        LinkFormats(
            BatteryFormats({ "G2: $it%" }, "G2: —", { "R1: $it%" }, "R1: —"),
            GlassesFormats(
                { it.name.lowercase() },
                { "reconnecting in $it s" },
                { state, battery -> "$state · $battery" },
            ),
        )
    private val lines = mutableListOf<String>()
    private val log = NotifyTextLog({ linkText(formats, it) }) { lines += it }

    private fun reading(
        word: GlassesWord?,
        g2: Int? = null,
    ) = LinkBattery.Reading(g2 = g2, glasses = word?.let { GlassesStatus(it) })

    @Test
    fun `the 5158 shade texts give one line per change and none for a repeat`() {
        log.seen(reading(GlassesWord.CLOSE_VENDOR_APP))
        log.seen(reading(GlassesWord.CONNECTING))
        log.seen(reading(GlassesWord.CONNECTING))
        log.seen(reading(GlassesWord.CONNECTING, g2 = 100)) // the battery is not part of this word
        log.seen(reading(GlassesWord.WAITING))
        log.seen(reading(GlassesWord.CONNECTED, g2 = 100))
        log.seen(reading(GlassesWord.CONNECTED, g2 = 99))
        val expected =
            listOf("close_vendor_app", "connecting", "waiting", "connected · G2: 100%", "connected · G2: 99%")
        assertEquals(expected.map { "notify: text=$it" }, lines)
    }

    @Test
    fun `every report of the notification reading reaches the log once it is wired`() {
        LinkBattery.textLog = null
        LinkBattery.report(reading(GlassesWord.CONNECTING))
        assertEquals(emptyList<String>(), lines, "not wired: nothing")
        LinkBattery.textLog = log
        try {
            LinkBattery.report(reading(GlassesWord.CONNECTING))
            LinkBattery.report(reading(GlassesWord.CONNECTING))
            LinkBattery.report(reading(null, g2 = 80)) // glasses not wanted: the battery text alone
        } finally {
            LinkBattery.textLog = null
        }
        assertEquals(listOf("notify: text=connecting", "notify: text=G2: 80%"), lines)
    }
}
