// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

/** T1.345: the state table behind Home's status line, and the battery text of the notification. */
class LinkWordTest {
    private val up = LinkStatus(connected = true)

    @Test
    fun `a cleared wish is off whatever the link says`() {
        listOf(up, LinkStatus(), LinkStatus(LinkState.REVOKED)).forEach {
            assertEquals(LinkWord.OFF, linkWord(wanted = false, available = true, status = it))
        }
    }

    @Test
    fun `the link states map to up, reconnecting and down`() {
        val table =
            listOf(
                up to LinkWord.UP,
                LinkStatus(started = true) to LinkWord.RECONNECTING,
                LinkStatus(LinkState.ACCESS_DENIED, started = true) to LinkWord.RECONNECTING,
                LinkStatus(LinkState.REENROL, started = true) to LinkWord.DOWN,
                LinkStatus(LinkState.CONNECTED_ELSEWHERE, started = true) to LinkWord.DOWN,
                LinkStatus(LinkState.UPDATE_APP, started = true) to LinkWord.DOWN,
                LinkStatus(LinkState.REVOKED) to LinkWord.DOWN,
                LinkStatus(connected = true, fault = LinkFault.FLAG_UNREADABLE) to LinkWord.DOWN,
            )
        table.forEach { (status, word) -> assertEquals(word, linkWord(true, true, status), "$status") }
    }

    @Test
    fun `no link at all is down, not reconnecting`() {
        assertEquals(LinkWord.DOWN, linkWord(wanted = true, available = false, status = LinkStatus()))
    }
}

class BatteryTextTest {
    private val strings = File(androidRoot, "app/src/main/res/values/strings_link.xml").readText()

    private fun resource(name: String) =
        Regex("""<string name="$name">([^<]*)</string>""")
            .find(strings)
            .let { checkNotNull(it) { "no string $name" } }
            .groupValues[1]
            .replace("%%", "%")

    /** The formats exactly as the resource file has them (placeholders filled the way `getString` does). */
    private val formats =
        BatteryFormats(
            { resource("app_link_battery_g2").replace("%1\$d", it.toString()) },
            resource("app_link_battery_g2_unknown"),
            { resource("app_link_battery_r1").replace("%1\$d", it.toString()) },
            resource("app_link_battery_r1_unknown"),
        )

    private fun text(
        g2: Int?,
        r1: Int?,
        ring: Boolean = false,
    ) = batteryText(formats, g2, r1, ring)

    @Test
    fun `the glasses level alone`() = assertEquals("G2: 100%", text(100, null))

    @Test
    fun `a paired ring adds its level or a dash`() {
        assertEquals("G2: 100% R1: 58%", text(100, 58, ring = true))
        assertEquals("G2: 100% R1: —", text(100, null, ring = true))
    }

    @Test
    fun `an unknown or impossible level is a dash`() {
        assertEquals("G2: —", text(null, null))
        assertEquals("G2: —", text(101, null))
        assertEquals("G2: —", text(-1, null))
        assertEquals("G2: 0% R1: —", text(0, 101, ring = true))
    }

    @Test
    fun `a ring level without a paired ring is not shown`() = assertEquals("G2: 50%", text(50, 58))
}
